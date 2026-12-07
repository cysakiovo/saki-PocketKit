// 补帧 / 超分核心逻辑（与 JNI 无关）。
// - 全局 std::mutex 保护 loadModel / interpolate / upscale / release
// - RIFE: 输入 pad 到 32 的倍数（规避上游 process_v4_cpu 线性裁剪的 bug），推理后裁回原尺寸
// - Real-ESRGAN: 模型固定 4x，tile 分块 + 重叠 16，再双线性缩放到目标尺寸
#include "enhance_core.h"

#include <sys/stat.h>

#include <cmath>
#include <cstring>
#include <exception>
#include <memory>
#include <new>
#include <mutex>
#include <string>
#include <vector>

#include "cpu.h"
#include "gpu.h"
#include "mat.h"

#include "enhance_log.h"
#include "realesrgan.h"
#include "rife.h"

#if defined(__ANDROID__)
#include <jni.h>
#endif

namespace enhance {

const char* const RIFE_SUBDIR = "rife-v4.6";
const char* const UPSCALE_SUBDIR = "realesr-general-x4v3";

// ---- C3：线程规划 / 大小核异构判定 / fp16 误差阈值 ----
// 数值与 app/src/main/java/com/saki/videocut/enhance/EnhanceTuning.kt 保持一致（两侧各有单测）。

// 线程数下限 1；上限 8（ncnn 按输出通道 / 空间维切分，超过 8 线程后调度与 cache 争用收益递减）。
const int kMinThreads = 1;
const int kMaxThreads = 8;
// get_physical_big_cpu_count() 不可用（<=0）时的回落值 = C3 之前的固定 4 线程。
const int kFallbackThreads = 4;

// fp16 与 fp32 输出误差阈值（单位：8bit 灰阶，0..255），依据见 enhance_core.h 注释。
const double kFp16MeanAbsTol = 2.0;
const double kFp16MaxAbsTol = 16.0;

int planThreads(int physicalBigCores, int logicalCores)
{
    // 大核数不可用 -> 回落 4；否则按物理大核数开满（超线程 / 小核不参与）。
    int base = physicalBigCores > 0 ? physicalBigCores : kFallbackThreads;
    if (logicalCores > 0 && base > logicalCores)
        base = logicalCores;
    if (base < kMinThreads)
        base = kMinThreads;
    if (base > kMaxThreads)
        base = kMaxThreads;
    return base;
}

bool isHeterogeneous(int physicalBigCores, int physicalLittleCores)
{
    // 物理大核数与物理小核数都 > 0 才算异构；同构 SoC / 接口返回 0 时不动 powersave。
    return physicalBigCores > 0 && physicalLittleCores > 0;
}

bool fp16WithinTolerance(double meanAbsDiff, double maxAbsDiff)
{
    // NaN / 负数（计算异常）一律判为超阈值 -> 回退 fp32
    if (!(meanAbsDiff >= 0.0) || !(maxAbsDiff >= 0.0))
        return false;
    return meanAbsDiff <= kFp16MeanAbsTol && maxAbsDiff <= kFp16MaxAbsTol;
}

namespace {

std::mutex g_mutex;

bool g_inited = false;
bool g_gpu_ok = false;
// 线程数：g_threads_manual > 0 为补帧页「高级」里手动指定；<= 0 为「自动」（按物理大核数规划）。
// C3 之前这里是固定 4；现在默认自动，接口不可用时 planThreads() 仍回落到 kFallbackThreads = 4。
int g_threads_manual = 0;
int g_tile = 256;
// C3：CPU fp16（实验性），默认 false；只在超分（RealESRGAN）CPU 路径生效。
bool g_fp16 = false;
// 主机黄金帧测试用：是否允许 ncnn winograd 卷积（默认 true，App 行为不变）。
bool g_winograd = true;
// 最近一次 loadModel 是否因 fp16 与 fp32 误差超阈值而自动回退（UI 据此提示）。
bool g_fp16_fallback = false;

// ncnn 的 CPU 信息接口只在 Android 上调用：主机侧单文件编译没有 libncnn，
// 直接引用会跳到未解析符号导致 enhance_host_test 崩溃；主机侧返回 0 / false，
// planThreads() 由此回落到 kFallbackThreads，与 C3 之前的固定 4 线程一致。
int cpuPhysicalBigCores()
{
#if defined(__ANDROID__)
    return ncnn::get_physical_big_cpu_count();
#else
    return 0;
#endif
}

int cpuPhysicalLittleCores()
{
#if defined(__ANDROID__)
    return ncnn::get_physical_little_cpu_count();
#else
    return 0;
#endif
}

int cpuLogicalCores()
{
#if defined(__ANDROID__)
    return ncnn::get_cpu_count();
#else
    return 0;
#endif
}

bool fp16SupportedImpl()
{
#if defined(__ANDROID__)
    return ncnn::cpu_support_arm_asimdhp() != 0;
#else
    return false;
#endif
}

// 调用方必须已持锁
int resolveThreadsLocked()
{
    if (g_threads_manual > 0)
        return g_threads_manual;
    return planThreads(cpuPhysicalBigCores(), cpuLogicalCores());
}

// C3：异构大小核设备上把推理线程绑到大核。
// ncnn 的 set_cpu_powersave 是进程级全局状态，且 cpu.h 注释写明「切换昂贵、非线程安全」，
// 所以只在已持 g_mutex 的 loadModelLocked 内调用，并且已经是「只大核」时不再重复切换。
// 调用方必须已持锁。
void applyBigCorePowersaveLocked()
{
#if defined(__ANDROID__)
    const int big = cpuPhysicalBigCores();
    const int little = cpuPhysicalLittleCores();
    if (!isHeterogeneous(big, little))
        return;
    if (ncnn::get_cpu_powersave() == 2)
        return;
    ncnn::set_cpu_powersave(2);
    ENHANCE_LOGI("loadModel: set_cpu_powersave(2) big=%d little=%d", big, little);
#endif
}

const int kTileOverlap = 16;
// rife-v4 系列内部把宽高 pad 到 32 的倍数
const int kRifePad = 32;
const int kUpscaleFactor = 4;

// 原生侧尺寸硬上限（防止 JNI 传入超大尺寸导致 int 溢出 / 中间缓冲 OOM 直接崩进程）：
// - 超分 4x 中间缓冲边长上限 8192，即输入边长 <= 2048（1080p 输入 -> 7680x4320x3 ≈ 99.5MB 放行）
// - 补帧输入边长上限 4096
const int kMaxUpscaleSide = 8192;
const int kMaxInterpolateSide = 4096;

std::unique_ptr<RIFE> g_rife;
int g_rife_backend = BACKEND_NONE;
std::unique_ptr<RealESRGAN> g_esr;
int g_esr_backend = BACKEND_NONE;

bool fileNonEmpty(const std::string& path)
{
    struct stat st;
    if (stat(path.c_str(), &st) != 0)
        return false;
    return st.st_size > 0;
}

// 确定性合成帧（渐变），自检用，不依赖外部素材
void makeSyntheticFrame(std::vector<uint8_t>& buf, int w, int h, int seed)
{
    buf.assign((size_t)w * h * 3, 0);
    for (int y = 0; y < h; y++)
    {
        for (int x = 0; x < w; x++)
        {
            uint8_t* p = &buf[((size_t)y * w + x) * 3];
            p[0] = (uint8_t)((x * 3 + seed * 17) & 255);
            p[1] = (uint8_t)((y * 5 + seed * 29) & 255);
            p[2] = (uint8_t)(((x + y) * 2 + seed * 7) & 255);
        }
    }
}

double meanAbsDiff(const uint8_t* a, const uint8_t* b, size_t n)
{
    double sum = 0;
    for (size_t i = 0; i < n; i++)
        sum += std::fabs((double)a[i] - (double)b[i]);
    return n ? sum / (double)n : 0;
}

// C3：fp16 与 fp32 输出比较用的平均 / 最大绝对误差（8bit 灰阶）
void diffStats(const uint8_t* a, const uint8_t* b, size_t n, double& meanOut, double& maxOut)
{
    double sum = 0;
    double mx = 0;
    for (size_t i = 0; i < n; i++)
    {
        const int d = (int)a[i] - (int)b[i];
        const int ad = d < 0 ? -d : d;
        sum += ad;
        if ((double)ad > mx)
            mx = ad;
    }
    meanOut = n ? sum / (double)n : 0;
    maxOut = mx;
}

double meanOf(const uint8_t* a, size_t n)
{
    double sum = 0;
    for (size_t i = 0; i < n; i++)
        sum += a[i];
    return n ? sum / (double)n : 0;
}

// 调用方必须已持锁
bool initLocked()
{
    if (g_inited)
        return true;

#if ENHANCE_ENABLE_VULKAN
    const int ret = ncnn::create_gpu_instance();
    const int count = (ret == 0) ? ncnn::get_gpu_count() : 0;
    g_gpu_ok = (ret == 0 && count > 0);
    ENHANCE_LOGI("init: create_gpu_instance=%d gpu_count=%d vulkan=%s", ret, count, g_gpu_ok ? "yes" : "no");
#else
    // 不在未验证的驱动上创建 Vulkan 实例；loadModel 会因 g_gpu_ok=false 直接走 CPU。
    g_gpu_ok = false;
    ENHANCE_LOGI("init: Vulkan disabled at build time, using CPU backend");
#endif

    g_inited = true;
    return true;
}

// RIFE 单帧推理：a/b pad 到 32 倍数 -> process_v4(_cpu) -> 裁回 w x h
// 调用方必须已持锁且 g_rife 非空
bool rifeRun(RIFE* rife, bool useVulkan, const uint8_t* a, const uint8_t* b, float t, uint8_t* out, int w, int h)
{
    const int wp = (w + kRifePad - 1) / kRifePad * kRifePad;
    const int hp = (h + kRifePad - 1) / kRifePad * kRifePad;

    // u8 packed Mat 需要 alignSize(wp*hp*3, 16) 字节，多留 16 字节余量
    const size_t paddedBytes = (size_t)wp * hp * 3 + 16;
    std::vector<uint8_t> pa(paddedBytes, 0);
    std::vector<uint8_t> pb(paddedBytes, 0);
    for (int y = 0; y < h; y++)
    {
        std::memcpy(&pa[(size_t)y * wp * 3], a + (size_t)y * w * 3, (size_t)w * 3);
        std::memcpy(&pb[(size_t)y * wp * 3], b + (size_t)y * w * 3, (size_t)w * 3);
    }

    // 上游 process_v4 / process_v4_cpu 内部会自己把 inXimage.data 当裸 u8 RGB888
    // 再调 Mat::from_pixels(...)，所以这里必须传 u8 packed 视图：
    // ncnn 20261020 的 from_pixels 会拷贝并转成 float planar，不能在这里先转。
    const ncnn::Mat in0(wp, hp, (void*)pa.data(), (size_t)3, 3);
    const ncnn::Mat in1(wp, hp, (void*)pb.data(), (size_t)3, 3);

    // 上游 process_v4(_cpu) 要求调用方预分配 outimage（u8 RGB888）
    ncnn::Mat outm(wp, hp, (size_t)3, 3);

    const int ret = useVulkan ? rife->process_v4(in0, in1, t, outm) : rife->process_v4_cpu(in0, in1, t, outm);
    if (ret != 0)
    {
        ENHANCE_LOGE("rife: process failed ret=%d vulkan=%d t=%.4f %dx%d", ret, useVulkan ? 1 : 0, (double)t, w, h);
        return false;
    }

    const uint8_t* src = (const uint8_t*)outm.data;
    for (int y = 0; y < h; y++)
        std::memcpy(out + (size_t)y * w * 3, src + (size_t)y * wp * 3, (size_t)w * 3);

    return true;
}

bool selfCheckRife(RIFE* rife, bool useVulkan)
{
    const int w = 64;
    const int h = 64;
    const size_t n = (size_t)w * h * 3;

    std::vector<uint8_t> a;
    std::vector<uint8_t> b;
    std::vector<uint8_t> out(n, 0);
    makeSyntheticFrame(a, w, h, 1);
    makeSyntheticFrame(b, w, h, 2);

    if (!rifeRun(rife, useVulkan, a.data(), b.data(), 0.5f, out.data(), w, h))
        return false;

    const double mean = meanOf(out.data(), n);
    const double da = meanAbsDiff(out.data(), a.data(), n);
    const double db = meanAbsDiff(out.data(), b.data(), n);
    if (!(mean > 1.0 && mean < 254.0))
    {
        ENHANCE_LOGE("rife selfcheck: bad mean=%.3f", mean);
        return false;
    }
    if (!(da > 0.5 && db > 0.5))
    {
        ENHANCE_LOGE("rife selfcheck: output equals input (da=%.3f db=%.3f)", da, db);
        return false;
    }

    ENHANCE_LOGI("rife selfcheck ok: mean=%.2f da=%.2f db=%.2f vulkan=%d", mean, da, db, useVulkan ? 1 : 0);
    return true;
}

bool selfCheckEsr(RealESRGAN* esr)
{
    const int w = 32;
    const int h = 32;
    const int ow = w * kUpscaleFactor;
    const int oh = h * kUpscaleFactor;

    std::vector<uint8_t> in;
    std::vector<uint8_t> out((size_t)ow * oh * 3, 0);
    makeSyntheticFrame(in, w, h, 3);

    const int ret = esr->process(in.data(), w, h, out.data(), 0, 0);
    if (ret != 0)
    {
        ENHANCE_LOGE("esr selfcheck: process failed ret=%d", ret);
        return false;
    }

    const double mean = meanOf(out.data(), out.size());
    if (!(mean > 1.0 && mean < 254.0))
    {
        ENHANCE_LOGE("esr selfcheck: bad mean=%.3f", mean);
        return false;
    }

    ENHANCE_LOGI("esr selfcheck ok: mean=%.2f", mean);
    return true;
}

// C3：fp16 输出与 fp32 输出的误差检查。
// 同一份 32x32 合成输入（与 selfCheckEsr 完全相同，seed=3）分别过 fp16 / fp32 模型，
// 比较 128x128 输出的平均 / 最大绝对误差；阈值判定是纯函数 fp16WithinTolerance()。
// 任一模型 process 失败都判为不通过（回退 fp32）。
bool verifyFp16AgainstFp32(RealESRGAN* esr16, RealESRGAN* esr32)
{
    const int w = 32;
    const int h = 32;
    const int ow = w * kUpscaleFactor;
    const int oh = h * kUpscaleFactor;

    std::vector<uint8_t> in;
    makeSyntheticFrame(in, w, h, 3);

    std::vector<uint8_t> out16((size_t)ow * oh * 3, 0);
    std::vector<uint8_t> out32((size_t)ow * oh * 3, 0);

    const int r16 = esr16->process(in.data(), w, h, out16.data(), 0, 0);
    const int r32 = esr32->process(in.data(), w, h, out32.data(), 0, 0);
    if (r16 != 0 || r32 != 0)
    {
        ENHANCE_LOGE("fp16 check: process failed fp16=%d fp32=%d", r16, r32);
        return false;
    }

    double meanDiff = 0;
    double maxDiff = 0;
    diffStats(out16.data(), out32.data(), out16.size(), meanDiff, maxDiff);
    const bool ok = fp16WithinTolerance(meanDiff, maxDiff);
    ENHANCE_LOGI("fp16 check: meanAbsDiff=%.3f maxAbsDiff=%.1f tol(mean=%.1f max=%.1f) -> %s",
                 meanDiff, maxDiff, kFp16MeanAbsTol, kFp16MaxAbsTol, ok ? "keep fp16" : "fallback fp32");
    return ok;
}

} // namespace

bool init()
{
    std::lock_guard<std::mutex> lock(g_mutex);
    return initLocked();
}

// 真正的加载流程（调用方已持有 g_mutex）。
// new RIFE / RealESRGAN、->load()、selfCheck* 都可能抛 std::bad_alloc 等 C++ 异常，
// 异常一旦穿过 JNI 就是 std::terminate 直接崩进程，所以统一由下面的 loadModel() 捕获。
static bool loadModelLocked(int kind, const std::string& modelDir, bool useVulkan)
{
    initLocked();

    if (kind != KIND_RIFE && kind != KIND_UPSCALE)
    {
        ENHANCE_LOGE("loadModel: unknown kind=%d", kind);
        return false;
    }

    const bool isRife = (kind == KIND_RIFE);
    const std::string dir = modelDir + "/" + (isRife ? RIFE_SUBDIR : UPSCALE_SUBDIR);
    const std::string parampath = dir + (isRife ? "/flownet.param" : "/model.param");
    const std::string binpath = dir + (isRife ? "/flownet.bin" : "/model.bin");

    // RIFE::load 忽略 load_param / load_model 的返回值，必须自己先校验文件
    if (!fileNonEmpty(parampath) || !fileNonEmpty(binpath))
    {
        ENHANCE_LOGE("loadModel: model file missing kind=%d param=%s bin=%s", kind, parampath.c_str(), binpath.c_str());
        return false;
    }

    // C3：线程规划 + 大核绑定，必须在创建模型之前完成（线程数在模型构造时固化）。
    // set_cpu_powersave 非线程安全，全仓库只有这一处调用（已在 g_mutex 内）。
    g_fp16_fallback = false; // 每次 loadModel 重新给出 fp16 结论
    applyBigCorePowersaveLocked();
    const int threads = resolveThreadsLocked();

    const bool wantVulkan = useVulkan && g_gpu_ok;
    if (useVulkan && !g_gpu_ok)
        ENHANCE_LOGW("loadModel: vulkan requested but gpu instance unavailable, fallback CPU");

    for (int attempt = 0; attempt < 2; attempt++)
    {
        const bool tryVulkan = wantVulkan && attempt == 0;
        if (attempt == 1 && !wantVulkan)
            break;

        if (isRife)
        {
            const int gpuid = tryVulkan ? ncnn::get_default_gpu_index() : -1;
            // C3：RIFE 始终 fp32。vendored 的 rife.Warp 自定义层（warp.cpp）CPU 分支只按 float32
            // 读写 blob，没有 elemsize / fp16 分支，开 use_fp16_storage 会把 fp16 blob 喂给它，
            // 结果是静默乱码或崩溃，所以这里不给 RIFE 开 CPU fp16。
            std::unique_ptr<RIFE> rife(new RIFE(gpuid, false, false, false, threads, false, true));
            rife->load(dir);
            if (selfCheckRife(rife.get(), tryVulkan))
            {
                g_rife = std::move(rife);
                g_rife_backend = tryVulkan ? BACKEND_VULKAN : BACKEND_CPU;
                ENHANCE_LOGI("loadModel: rife ok dir=%s backend=%d threads=%d", dir.c_str(), g_rife_backend, threads);
                return true;
            }
            ENHANCE_LOGW("loadModel: rife attempt failed (vulkan=%d)", tryVulkan ? 1 : 0);
        }
        else
        {
            const int gpuid = tryVulkan ? ncnn::get_default_gpu_index() : -1;
            // C3：CPU fp16（实验性，默认关闭）。Vulkan 路径的 fp16 由 ncnn 按设备能力决定，不走这里。
            const bool wantFp16 = g_fp16 && !tryVulkan && fp16SupportedImpl();

            // fp16 开启时先建一份 fp32 参考模型：既用于误差比对，回退时也直接顶上（不多做一次 load）。
            std::unique_ptr<RealESRGAN> ref;
            if (wantFp16)
            {
                ref.reset(new RealESRGAN(gpuid, threads, false, g_winograd));
                if (ref->load(dir) != 0 || !selfCheckEsr(ref.get()))
                {
                    // fp32 都起不来，说明模型文件本身有问题：本次按失败处理，不置「回退」标记。
                    ENHANCE_LOGW("loadModel: fp32 reference failed, fp16 not attempted");
                    ref.reset();
                }
            }

            std::unique_ptr<RealESRGAN> esr;
            bool ok = false;
            if (wantFp16 && ref)
            {
                esr.reset(new RealESRGAN(gpuid, threads, true, g_winograd));
                ok = esr->load(dir) == 0 && selfCheckEsr(esr.get());
                if (!ok)
                {
                    // fp16 模型自身加载 / 自检失败：直接用 fp32 参考模型，不算误差回退。
                    ENHANCE_LOGW("loadModel: fp16 model failed, fallback fp32");
                    g_fp16 = false;
                    esr = std::move(ref);
                    ok = true;
                }
                else if (!verifyFp16AgainstFp32(esr.get(), ref.get()))
                {
                    // 误差超阈值：自动回退 fp32，关闭 fp16 并置回退标记（补帧页出现提示）。
                    ENHANCE_LOGW("loadModel: fp16 out of tolerance, fallback fp32");
                    g_fp16 = false;
                    g_fp16_fallback = true;
                    esr = std::move(ref);
                }
            }
            else if (!wantFp16)
            {
                esr.reset(new RealESRGAN(gpuid, threads, false, g_winograd));
                ok = esr->load(dir) == 0 && selfCheckEsr(esr.get());
            }
            // else：wantFp16 但 fp32 参考模型不可用 -> 保持 ok=false，走下面的失败收尾

            if (ok)
            {
                g_esr = std::move(esr);
                g_esr_backend = tryVulkan ? BACKEND_VULKAN : BACKEND_CPU;
                ENHANCE_LOGI("loadModel: realesrgan ok dir=%s backend=%d threads=%d fp16=%d", dir.c_str(), g_esr_backend, threads, g_fp16 ? 1 : 0);
                return true;
            }
            ENHANCE_LOGW("loadModel: realesrgan attempt failed (vulkan=%d)", tryVulkan ? 1 : 0);
        }
    }

    if (isRife)
    {
        g_rife.reset();
        g_rife_backend = BACKEND_NONE;
    }
    else
    {
        g_esr.reset();
        g_esr_backend = BACKEND_NONE;
    }

    ENHANCE_LOGE("loadModel: failed kind=%d dir=%s", kind, dir.c_str());
    return false;
}

bool loadModel(int kind, const std::string& modelDir, bool useVulkan)
{
    std::lock_guard<std::mutex> lock(g_mutex);

    try
    {
        return loadModelLocked(kind, modelDir, useVulkan);
    }
    catch (const std::bad_alloc&)
    {
        ENHANCE_LOGE("loadModel: out of memory kind=%d dir=%s", kind, modelDir.c_str());
    }
    catch (const std::exception& e)
    {
        ENHANCE_LOGE("loadModel: exception kind=%d dir=%s: %s", kind, modelDir.c_str(), e.what());
    }

    // 异常路径同样要把半成品状态清掉，避免后续 interpolate / upscale 看到不一致的后端标记
    if (kind == KIND_RIFE)
    {
        g_rife.reset();
        g_rife_backend = BACKEND_NONE;
    }
    else
    {
        g_esr.reset();
        g_esr_backend = BACKEND_NONE;
    }

    return false;
}

int backend(int kind)
{
    std::lock_guard<std::mutex> lock(g_mutex);
    if (kind == KIND_RIFE)
        return g_rife_backend;
    if (kind == KIND_UPSCALE)
        return g_esr_backend;
    return BACKEND_NONE;
}

// 注意：线程数在 loadModel 时写入模型（RIFE / RealESRGAN 构造时固化），需在 loadModel 之前调用
// n > 0 手动指定（补帧页「高级」）；n <= 0 回到「自动」（按物理大核数规划）。
void setThreads(int n)
{
    std::lock_guard<std::mutex> lock(g_mutex);
    g_threads_manual = n > 0 ? n : 0;
    if (n > 0)
        ENHANCE_LOGI("setThreads: manual %d (applies on next loadModel)", n);
    else
        ENHANCE_LOGI("setThreads: auto -> %d (applies on next loadModel)", resolveThreadsLocked());
}

int effectiveThreads()
{
    std::lock_guard<std::mutex> lock(g_mutex);
    return resolveThreadsLocked();
}

int detectedCores()
{
    // 只读 CPU 信息，不碰 g_* 状态，无需持锁
    return cpuLogicalCores();
}

bool fp16Supported()
{
    // 只读 CPU 能力，不碰 g_* 状态，无需持锁
    return fp16SupportedImpl();
}

void setFp16(bool on)
{
    std::lock_guard<std::mutex> lock(g_mutex);
    const bool want = on && fp16SupportedImpl();
    if (on && !want)
        ENHANCE_LOGW("setFp16: requested but CPU lacks ARMv8.2 FP16, ignored");
    g_fp16 = want;
    ENHANCE_LOGI("setFp16: %d (applies on next loadModel)", g_fp16 ? 1 : 0);
}

bool fp16Enabled()
{
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_fp16 && fp16SupportedImpl();
}

bool fp16FallbackTriggered()
{
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_fp16_fallback;
}

void clearFp16Fallback()
{
    std::lock_guard<std::mutex> lock(g_mutex);
    g_fp16_fallback = false;
}

void setWinograd(bool on)
{
    g_winograd = on;
}

void setTileSize(int px)
{
    std::lock_guard<std::mutex> lock(g_mutex);
    g_tile = px > 0 ? px : 0;
    ENHANCE_LOGI("setTileSize: %d (0 = no tiling, overlap %d)", g_tile, kTileOverlap);
}

bool interpolate(const uint8_t* a, const uint8_t* b, float t, uint8_t* out, int w, int h)
{
    if (!a || !b || !out || w <= 0 || h <= 0)
    {
        ENHANCE_LOGE("interpolate: invalid args w=%d h=%d", w, h);
        return false;
    }

    if (!(t == t))
    {
        ENHANCE_LOGE("interpolate: t is NaN");
        return false;
    }

    if (w > kMaxInterpolateSide || h > kMaxInterpolateSide)
    {
        ENHANCE_LOGE("interpolate: input too large %dx%d (limit %d)", w, h, kMaxInterpolateSide);
        return false;
    }

    const size_t bytes = (size_t)w * h * 3;

    // 与上游一致：t<=0 输出 a，t>=1 输出 b（不需要模型）
    if (t <= 0.f)
    {
        std::memcpy(out, a, bytes);
        return true;
    }
    if (t >= 1.f)
    {
        std::memcpy(out, b, bytes);
        return true;
    }

    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_rife)
    {
        ENHANCE_LOGE("interpolate: rife model not loaded");
        return false;
    }

    // std::bad_alloc 等 C++ 异常不能穿过 JNI（会直接 terminate 崩进程），这里全部吃掉并返回 false
    try
    {
        return rifeRun(g_rife.get(), g_rife_backend == BACKEND_VULKAN, a, b, t, out, w, h);
    }
    catch (const std::bad_alloc&)
    {
        ENHANCE_LOGE("interpolate: out of memory %dx%d", w, h);
        return false;
    }
    catch (const std::exception& e)
    {
        ENHANCE_LOGE("interpolate: exception %s", e.what());
        return false;
    }
}

bool upscale(const uint8_t* src, int w, int h, float scale, uint8_t* out)
{
    if (!src || !out || w <= 0 || h <= 0)
    {
        ENHANCE_LOGE("upscale: invalid args w=%d h=%d", w, h);
        return false;
    }
    if (!(scale > 0.f))
    {
        ENHANCE_LOGE("upscale: invalid scale=%.4f", (double)scale);
        return false;
    }

    const int ow = (int)std::lround((double)w * (double)scale);
    const int oh = (int)std::lround((double)h * (double)scale);
    if (ow <= 0 || oh <= 0)
    {
        ENHANCE_LOGE("upscale: bad output size %dx%d", ow, oh);
        return false;
    }

    const int maxInSide = kMaxUpscaleSide / kUpscaleFactor;
    if (w > maxInSide || h > maxInSide)
    {
        ENHANCE_LOGE("upscale: input too large %dx%d (limit %d)", w, h, maxInSide);
        return false;
    }

    const int w4 = w * kUpscaleFactor;
    const int h4 = h * kUpscaleFactor;

    std::lock_guard<std::mutex> lock(g_mutex);
    if (!g_esr)
    {
        ENHANCE_LOGE("upscale: realesrgan model not loaded");
        return false;
    }

    // 4x 中间缓冲 big 在本函数作用域内分配、每帧结束即释放（不跨帧常驻）；
    // std::bad_alloc 等 C++ 异常不能穿过 JNI（会直接 terminate 崩进程），这里全部吃掉并返回 false
    try
    {
        std::vector<uint8_t> big((size_t)w4 * h4 * 3, 0);
        const int ret = g_esr->process(src, w, h, big.data(), g_tile, kTileOverlap);
        if (ret != 0)
        {
            ENHANCE_LOGE("upscale: realesrgan failed ret=%d", ret);
            return false;
        }

        if (ow == w4 && oh == h4)
        {
            std::memcpy(out, big.data(), big.size());
            return true;
        }

        resizeArea(big.data(), w4, h4, out, ow, oh);
        return true;
    }
    catch (const std::bad_alloc&)
    {
        ENHANCE_LOGE("upscale: out of memory for %dx%d (4x buffer %dx%d)", w, h, w4, h4);
        return false;
    }
    catch (const std::exception& e)
    {
        ENHANCE_LOGE("upscale: exception %s", e.what());
        return false;
    }
}

void release(int kind)
{
    std::lock_guard<std::mutex> lock(g_mutex);

    if (kind == 0 || kind == KIND_RIFE)
    {
        g_rife.reset();
        g_rife_backend = BACKEND_NONE;
    }
    if (kind == 0 || kind == KIND_UPSCALE)
    {
        g_esr.reset();
        g_esr_backend = BACKEND_NONE;
    }

    ENHANCE_LOGI("release: kind=%d", kind);
}

void resizeBilinear(const uint8_t* src, int sw, int sh, uint8_t* dst, int dw, int dh)
{
    if (!src || !dst || sw <= 0 || sh <= 0 || dw <= 0 || dh <= 0)
        return;

    const float fx = (float)sw / (float)dw;
    const float fy = (float)sh / (float)dh;

    for (int y = 0; y < dh; y++)
    {
        float sy = ((float)y + 0.5f) * fy - 0.5f;
        if (sy < 0.f)
            sy = 0.f;
        if (sy > (float)(sh - 1))
            sy = (float)(sh - 1);
        const int y0 = (int)sy;
        const float wy = sy - (float)y0;
        int y1 = y0 + 1;
        if (y1 > sh - 1)
            y1 = sh - 1;

        for (int x = 0; x < dw; x++)
        {
            float sx = ((float)x + 0.5f) * fx - 0.5f;
            if (sx < 0.f)
                sx = 0.f;
            if (sx > (float)(sw - 1))
                sx = (float)(sw - 1);
            const int x0 = (int)sx;
            const float wx = sx - (float)x0;
            int x1 = x0 + 1;
            if (x1 > sw - 1)
                x1 = sw - 1;

            const uint8_t* p00 = src + ((size_t)y0 * sw + x0) * 3;
            const uint8_t* p01 = src + ((size_t)y0 * sw + x1) * 3;
            const uint8_t* p10 = src + ((size_t)y1 * sw + x0) * 3;
            const uint8_t* p11 = src + ((size_t)y1 * sw + x1) * 3;
            uint8_t* d = dst + ((size_t)y * dw + x) * 3;

            for (int c = 0; c < 3; c++)
            {
                const float top = (float)p00[c] + ((float)p01[c] - (float)p00[c]) * wx;
                const float bot = (float)p10[c] + ((float)p11[c] - (float)p10[c]) * wx;
                const float v = top + (bot - top) * wy;
                int iv = (int)(v + 0.5f);
                if (iv < 0)
                    iv = 0;
                else if (iv > 255)
                    iv = 255;
                d[c] = (uint8_t)iv;
            }
        }
    }
}


static inline uint8_t clampByte(int v)
{
    if (v < 0) return 0;
    if (v > 255) return 255;
    return (uint8_t)v;
}

// 面积平均（box）缩小：目标像素 = 它覆盖的源矩形按面积加权平均。
// 比例恰为 2 时每个权重都是 1、total = 4，取整后等价 2x2 均值，2.0x 输出逐像素不变。
// 只用于缩小；任一轴放大时退回双线性，放大分支行为不变。
void resizeArea(const uint8_t* src, int sw, int sh, uint8_t* dst, int dw, int dh)
{
    if (!src || !dst || sw <= 0 || sh <= 0 || dw <= 0 || dh <= 0)
        return;
    if (dw > sw || dh > sh)
    {
        resizeBilinear(src, sw, sh, dst, dw, dh);
        return;
    }

    // 目标列 -> 源列区间与权重，只算一次
    std::vector<int> xFirst(dw), xCount(dw);
    std::vector<size_t> xOffset(dw);
    std::vector<double> xWeight;
    xWeight.reserve((size_t)dw * 4);
    for (int x = 0; x < dw; x++)
    {
        const double xs = (double)x * (double)sw / (double)dw;
        const double xe = (double)(x + 1) * (double)sw / (double)dw;
        int first = (int)std::floor(xs);
        if (first < 0) first = 0;
        if (first > sw - 1) first = sw - 1;
        int last = (int)std::ceil(xe);
        if (last > sw) last = sw;
        if (last <= first) last = first + 1;
        if (last > sw) last = sw;

        xFirst[x] = first;
        xCount[x] = last - first;
        xOffset[x] = xWeight.size();
        for (int i = first; i < last; i++)
        {
            const double lo = xs > (double)i ? xs : (double)i;
            const double hi = xe < (double)(i + 1) ? xe : (double)(i + 1);
            xWeight.push_back(hi - lo);
        }
    }

    for (int y = 0; y < dh; y++)
    {
        const double ys = (double)y * (double)sh / (double)dh;
        const double ye = (double)(y + 1) * (double)sh / (double)dh;
        int yFirst = (int)std::floor(ys);
        if (yFirst < 0) yFirst = 0;
        if (yFirst > sh - 1) yFirst = sh - 1;
        int yLast = (int)std::ceil(ye);
        if (yLast > sh) yLast = sh;
        if (yLast <= yFirst) yLast = yFirst + 1;
        if (yLast > sh) yLast = sh;

        for (int x = 0; x < dw; x++)
        {
            const int xf = xFirst[x];
            const int xn = xCount[x];
            const double* xw = xWeight.data() + xOffset[x];

            double ar = 0.0, ag = 0.0, ab = 0.0, total = 0.0;
            for (int j = yFirst; j < yLast; j++)
            {
                const double lo = ys > (double)j ? ys : (double)j;
                const double hi = ye < (double)(j + 1) ? ye : (double)(j + 1);
                const double wy = hi - lo;
                if (wy <= 0.0) continue;
                const uint8_t* row = src + ((size_t)j * sw + xf) * 3;
                for (int k = 0; k < xn; k++)
                {
                    const double w = wy * xw[k];
                    if (w <= 0.0) continue;
                    const uint8_t* p = row + (size_t)k * 3;
                    ar += w * (double)p[0];
                    ag += w * (double)p[1];
                    ab += w * (double)p[2];
                    total += w;
                }
            }

            uint8_t* d = dst + ((size_t)y * dw + x) * 3;
            if (total > 0.0)
            {
                d[0] = clampByte((int)(ar / total + 0.5));
                d[1] = clampByte((int)(ag / total + 0.5));
                d[2] = clampByte((int)(ab / total + 0.5));
            }
            else
            {
                // dw<=sw、dh<=sh 时权重和恒为正，这里只是兜底取最近邻
                const uint8_t* p = src + ((size_t)yFirst * sw + xf) * 3;
                d[0] = p[0];
                d[1] = p[1];
                d[2] = p[2];
            }
        }
    }
}

// 构建期是否编入 Vulkan（ENHANCE_ENABLE_VULKAN）。Kotlin 侧据此决定要不要先试 useVulkan=true：
// 没编入 Vulkan 时传 true 也只会白跑一遍 CPU 自检。
bool vulkanCompiled()
{
#if ENHANCE_ENABLE_VULKAN
    return true;
#else
    return false;
#endif
}

} // namespace enhance

#if defined(__ANDROID__)
// JNI：对应 Kotlin 侧 EnhanceNative.vulkanCompiled()
extern "C" JNIEXPORT jboolean JNICALL Java_com_saki_videocut_enhance_EnhanceNative_vulkanCompiled(JNIEnv*, jclass)
{
    return enhance::vulkanCompiled() ? JNI_TRUE : JNI_FALSE;
}
#endif
