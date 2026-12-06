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

namespace {

std::mutex g_mutex;

bool g_inited = false;
bool g_gpu_ok = false;
int g_threads = 4;
int g_tile = 256;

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
            std::unique_ptr<RIFE> rife(new RIFE(gpuid, false, false, false, g_threads, false, true));
            rife->load(dir);
            if (selfCheckRife(rife.get(), tryVulkan))
            {
                g_rife = std::move(rife);
                g_rife_backend = tryVulkan ? BACKEND_VULKAN : BACKEND_CPU;
                ENHANCE_LOGI("loadModel: rife ok dir=%s backend=%d threads=%d", dir.c_str(), g_rife_backend, g_threads);
                return true;
            }
            ENHANCE_LOGW("loadModel: rife attempt failed (vulkan=%d)", tryVulkan ? 1 : 0);
        }
        else
        {
            const int gpuid = tryVulkan ? ncnn::get_default_gpu_index() : -1;
            std::unique_ptr<RealESRGAN> esr(new RealESRGAN(gpuid, g_threads));
            if (esr->load(dir) == 0 && selfCheckEsr(esr.get()))
            {
                g_esr = std::move(esr);
                g_esr_backend = tryVulkan ? BACKEND_VULKAN : BACKEND_CPU;
                ENHANCE_LOGI("loadModel: realesrgan ok dir=%s backend=%d threads=%d", dir.c_str(), g_esr_backend, g_threads);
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

// 注意：线程数在 loadModel 时写入模型（RIFE 构造时固化），需在 loadModel 之前调用
void setThreads(int n)
{
    std::lock_guard<std::mutex> lock(g_mutex);
    if (n > 0)
    {
        g_threads = n;
        ENHANCE_LOGI("setThreads: %d (applies on next loadModel)", n);
    }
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

        resizeBilinear(big.data(), w4, h4, out, ow, oh);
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
