// 主机侧黄金帧对比（不依赖 Android SDK / JNI）：
// 用固定的小尺寸合成输入跑一次真实的 Real-ESRGAN（realesr-general-x4v3）推理，
// 把输出与 app/src/main/cpp/testdata/golden/ 下的黄金图逐像素比对。
// 推理链路（模型加载 / 线程数 / 分块 / 缩放 / 通道顺序）被改动后，这里会立刻失败。
//
// 构建（见 app/src/main/cpp/CMakeLists.txt 的 else() 分支）：
//   cmake -S app/src/main/cpp -B build-host -Dncnn_DIR=<host ncnn>/lib/cmake/ncnn
//         -DENHANCE_GOLDEN_TEST_SRC=app/src/main/cpp/enhance_golden_test.cpp
//   cmake --build build-host
//
// 用法：
//   ./enhance_golden_test --compare <modelDir> <golden.ppm> [--dump <out.ppm>] [--dump-input <in.ppm>]
//   ./enhance_golden_test --write   <modelDir> <golden.ppm> [--dump-input <in.ppm>]
//   modelDir  = app/src/main/assets/enhance（下面要有 realesr-general-x4v3/）
//   golden.ppm = P6（binary RGB）格式，尺寸必须等于 32x32 输入的 4x 输出（128x128）
//
// 退出码：0 通过；1 推理或比对失败；2 黄金帧文件不存在（CI 据此决定是否生成并上传 artifact）。
#include "enhance_core.h"

#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

namespace {

// 输入固定 32x32（与 enhance_core.cpp 的 selfCheckEsr 同尺寸），4x 模型输出固定 128x128。
const int kInW = 32;
const int kInH = 32;
const float kScale = 4.0f;
const int kOutW = 128;
const int kOutH = 128;

// 黄金帧容差（每通道 0-255 的绝对误差）：
//   平均绝对误差 <= 1.0、单通道最大绝对误差 <= 8.0 视为通过。
// 理由：主机侧 ncnn 的 x86 SIMD 分支（AVX2 / AVX512）与不同编译器版本只会在浮点累加顺序上
// 产生 1 个量化级以内的抖动；而真实回归（缩放倍数错、通道顺序错、分块拼接错、模型换了）
// 的平均绝对误差都在 5 以上，容差足以区分两者。
// 需要重新生成黄金帧时用 --write，不要为了「让它过」去放宽这里的阈值。
const double kGoldenMeanAbsTol = 1.0;
const double kGoldenMaxAbsTol = 8.0;

int g_failed = 0;

void check(bool ok, const char* name)
{
    std::printf("[%s] %s\n", ok ? " OK " : "FAIL", name);
    if (!ok)
        g_failed++;
}

// 确定性合成输入：只用整数运算，不依赖 libm / 浮点，跨平台逐字节一致。
// 内容覆盖斜向渐变、竖直与水平硬边、一个纯色方块，让推理结果对缩放与边缘处理都敏感。
void fillInput(std::vector<uint8_t>& rgb, int w, int h)
{
    rgb.assign((size_t)w * h * 3, 0);
    const int halfW = w / 2;
    const int halfH = h / 2;
    for (int y = 0; y < h; y++)
    {
        for (int x = 0; x < w; x++)
        {
            int r = (x * 255) / (w - 1);
            int g = (y * 255) / (h - 1);
            int b = ((x * 5 + y * 11) * 3) & 0xff;
            if (x >= halfW)
                r = 255 - r; // 竖直硬边
            if (y >= halfH)
                g = 255 - g; // 水平硬边
            if (x >= 8 && x < 16 && y >= 8 && y < 16)
            {
                r = 255; // 纯色方块
                g = 0;
                b = 0;
            }
            uint8_t* p = &rgb[((size_t)y * w + x) * 3];
            p[0] = (uint8_t)r;
            p[1] = (uint8_t)g;
            p[2] = (uint8_t)b;
        }
    }
}

bool writePpm(const std::string& path, const std::vector<uint8_t>& rgb, int w, int h)
{
    FILE* f = std::fopen(path.c_str(), "wb");
    if (!f)
    {
        std::printf("writePpm: fopen(%s) failed: %s\n", path.c_str(), std::strerror(errno));
        return false;
    }
    std::fprintf(f, "P6\n%d %d\n255\n", w, h);
    const size_t n = (size_t)w * h * 3;
    const bool ok = std::fwrite(rgb.data(), 1, n, f) == n;
    std::fclose(f);
    return ok;
}

// 读 P6：只接受 maxval=255、无注释的裸 RGB（就是 --write 写出来的格式）
bool readPpm(const std::string& path, std::vector<uint8_t>& rgb, int& w, int& h)
{
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f)
        return false;
    char magic[3] = {0, 0, 0};
    int maxval = 0;
    const bool headOk = std::fread(magic, 1, 2, f) == 2 && magic[0] == 'P' && magic[1] == '6'
        && std::fscanf(f, " %d %d %d", &w, &h, &maxval) == 3 && maxval == 255 && w > 0 && h > 0;
    // 头部之后固定跟一个换行
    const bool sepOk = headOk && std::fgetc(f) == '\n';
    if (!sepOk)
    {
        std::fclose(f);
        return false;
    }
    const size_t n = (size_t)w * h * 3;
    rgb.assign(n, 0);
    const bool bodyOk = std::fread(rgb.data(), 1, n, f) == n;
    std::fclose(f);
    return bodyOk;
}

// FNV-1a 64：只用于在日志里一眼看出两台机器的输出是否完全一致
uint64_t fnv1a64(const std::vector<uint8_t>& data)
{
    uint64_t hash = 1469598103934665603ull;
    for (size_t i = 0; i < data.size(); i++)
    {
        hash ^= data[i];
        hash *= 1099511628211ull;
    }
    return hash;
}

bool runInference(const std::string& modelDir, std::vector<uint8_t>& out)
{
    std::vector<uint8_t> in;
    fillInput(in, kInW, kInH);
    out.assign((size_t)kOutW * kOutH * 3, 0);

    check(enhance::init(), "init()");
    // 线程数在 loadModel 时固化：默认固定 1 线程 + 不分块 + 关 fp16 + 开 winograd，保证同一次构建下输出可复现。
    // 诊断用环境变量（CI 变体矩阵）：ENHANCE_TEST_THREADS / ENHANCE_TEST_TILE / ENHANCE_TEST_WINOGRAD。
    const char* envThreads = std::getenv("ENHANCE_TEST_THREADS");
    const char* envTile = std::getenv("ENHANCE_TEST_TILE");
    const char* envWinograd = std::getenv("ENHANCE_TEST_WINOGRAD");
    const int threads = envThreads ? std::atoi(envThreads) : 1;
    const int tile = envTile ? std::atoi(envTile) : 0;
    const bool winograd = envWinograd ? std::atoi(envWinograd) != 0 : true;
    std::fprintf(stdout, "golden: config threads=%d tile=%d winograd=%d\n", threads, tile, winograd ? 1 : 0);
    enhance::setThreads(threads);
    enhance::setTileSize(tile);
    enhance::setFp16(false);
    enhance::setWinograd(winograd);
    check(enhance::loadModel(enhance::KIND_UPSCALE, modelDir, false), "loadModel(UPSCALE, useVulkan=false)");
    check(enhance::backend(enhance::KIND_UPSCALE) == enhance::BACKEND_CPU, "backend == CPU");
    check(enhance::upscale(in.data(), kInW, kInH, kScale, out.data()), "upscale(32x32, 4.0)");
    return g_failed == 0;
}

} // namespace

int main(int argc, char** argv)
{
    if (argc < 4 || (std::strcmp(argv[1], "--compare") != 0 && std::strcmp(argv[1], "--write") != 0))
    {
        std::fprintf(stderr,
                     "usage: %s --compare|--write <modelDir> <golden.ppm> [--dump <out.ppm>] [--dump-input <in.ppm>]\n",
                     argc > 0 ? argv[0] : "enhance_golden_test");
        return 1;
    }

    const bool writeMode = std::strcmp(argv[1], "--write") == 0;
    const std::string modelDir = argv[2];
    const std::string goldenPath = argv[3];
    const char* dumpPath = nullptr;
    const char* dumpInputPath = nullptr;
    for (int i = 4; i + 1 < argc; i++)
    {
        if (std::strcmp(argv[i], "--dump") == 0)
            dumpPath = argv[i + 1];
        else if (std::strcmp(argv[i], "--dump-input") == 0)
            dumpInputPath = argv[i + 1];
    }

    if (dumpInputPath)
    {
        // 把合成输入也落盘，审 diff 时能对照「输入 -> 输出」
        std::vector<uint8_t> in;
        fillInput(in, kInW, kInH);
        if (!writePpm(dumpInputPath, in, kInW, kInH))
            g_failed++;
    }

    std::vector<uint8_t> out;
    if (!runInference(modelDir, out))
    {
        std::printf("FAIL: 推理未跑通，无法比对黄金帧\n");
        return 1;
    }

    // 同一进程内再跑一次，输出必须逐字节一致（线程 / 分块引入的不确定性在这里就会被拦下）
    std::vector<uint8_t> out2;
    if (runInference(modelDir, out2))
        check(out == out2, "两次推理输出逐字节一致");
    else
        g_failed++;

    std::printf("golden: out=%dx%d fnv1a64=0x%016llx\n", kOutW, kOutH,
                (unsigned long long)fnv1a64(out));

    if (dumpPath && !writePpm(dumpPath, out, kOutW, kOutH))
        g_failed++;

    if (writeMode)
    {
        const bool ok = writePpm(goldenPath, out, kOutW, kOutH);
        check(ok, "写出黄金帧");
        if (ok)
            std::printf("golden: 已写入 %s（提交前请用 tools/native-host/ppm2png.py 渲染后审 diff）\n",
                        goldenPath.c_str());
        enhance::release(enhance::KIND_UPSCALE);
        return g_failed == 0 ? 0 : 1;
    }

    std::vector<uint8_t> golden;
    int gw = 0;
    int gh = 0;
    if (!readPpm(goldenPath, golden, gw, gh))
    {
        std::printf("golden: 读取失败或格式不符：%s\n", goldenPath.c_str());
        std::printf("golden: 用 --write 重新生成（tools/native-host/gen_golden.sh）\n");
        enhance::release(enhance::KIND_UPSCALE);
        return 2;
    }

    check(gw == kOutW && gh == kOutH, "黄金帧尺寸 == 128x128");
    if (gw != kOutW || gh != kOutH)
    {
        std::printf("FAIL: 黄金帧尺寸 %dx%d 与期望 %dx%d 不符\n", gw, gh, kOutW, kOutH);
        enhance::release(enhance::KIND_UPSCALE);
        return 1;
    }

    double sumAbs = 0.0;
    int maxAbs = 0;
    size_t diffBytes = 0;
    for (size_t i = 0; i < out.size(); i++)
    {
        const int d = std::abs((int)out[i] - (int)golden[i]);
        if (d != 0)
            diffBytes++;
        sumAbs += d;
        if (d > maxAbs)
            maxAbs = d;
    }
    const double meanAbs = sumAbs / (double)out.size();

    std::printf("golden: mean_abs=%.4f (tol %.2f) max_abs=%d (tol %.0f) diff_bytes=%zu/%zu\n",
                meanAbs, kGoldenMeanAbsTol, maxAbs, kGoldenMaxAbsTol, diffBytes, out.size());
    check(meanAbs <= kGoldenMeanAbsTol, "平均绝对误差 <= 1.0");
    check(maxAbs <= (int)kGoldenMaxAbsTol, "最大绝对误差 <= 8");
    if (g_failed != 0)
        std::printf("golden: 输出与 %s 不一致；确认是预期内的改动后，用 tools/native-host/gen_golden.sh 重新生成\n",
                    goldenPath.c_str());

    enhance::release(enhance::KIND_UPSCALE);
    std::printf("%s: %d 项失败\n", g_failed == 0 ? "PASS" : "FAIL", g_failed);
    return g_failed == 0 ? 0 : 1;
}
