// 主机侧回归测试（不依赖 Android SDK / JNI）：
// 模型文件缺失 / 为空时，loadModel 必须安全返回 false，且不能崩进程。
//
// 构建（需要主机侧 ncnn，见 app/src/main/cpp/CMakeLists.txt 的 else() 分支）：
//   cmake -S app/src/main/cpp -B build-host \
//         -Dncnn_DIR=<host ncnn>/lib/cmake/ncnn \
//         -DENHANCE_HOST_TEST_SRC=app/src/main/cpp/enhance_host_test.cpp
//   cmake --build build-host && ./build-host/enhance_host_test
#include "enhance_core.h"

#include <cerrno>
#include <cstdio>
#include <cstdlib>
#include <limits>
#include <string>
#include <sys/stat.h>
#include <unistd.h>

// enhance_core.h 未声明 vulkanCompiled()，在这里本地声明（实现见 enhance_core.cpp）
namespace enhance {
bool vulkanCompiled();
}

namespace {

int g_failed = 0;

void check(bool ok, const char* name)
{
    std::printf("[%s] %s\n", ok ? " OK " : "FAIL", name);
    if (!ok)
        g_failed++;
}

bool makeDir(const std::string& path)
{
    if (::mkdir(path.c_str(), 0755) == 0)
        return true;
    return errno == EEXIST;
}

// 写 bytes 字节的填充内容；bytes=0 即空文件
bool writeFile(const std::string& path, size_t bytes)
{
    FILE* f = std::fopen(path.c_str(), "wb");
    if (!f)
        return false;
    for (size_t i = 0; i < bytes; i++)
        std::fputc('x', f);
    std::fclose(f);
    return true;
}

} // namespace

int main()
{
    char tmpl[] = "/tmp/enhance_host_test_XXXXXX";
    const char* base = ::mkdtemp(tmpl);
    if (!base)
    {
        std::perror("mkdtemp");
        return 2;
    }

    const std::string root = base;
    const std::string rifeDir = root + "/" + enhance::RIFE_SUBDIR;
    const std::string esrDir = root + "/" + enhance::UPSCALE_SUBDIR;

    check(enhance::init(), "init() 正常返回");

#if ENHANCE_ENABLE_VULKAN
    const bool expectVulkan = true;
#else
    const bool expectVulkan = false;
#endif
    check(enhance::vulkanCompiled() == expectVulkan, "vulkanCompiled() 与构建宏一致");

    // 1) 模型根目录整个不存在
    check(!enhance::loadModel(enhance::KIND_RIFE, root + "/not-exist", true), "根目录不存在 -> RIFE 返回 false");
    check(!enhance::loadModel(enhance::KIND_UPSCALE, root + "/not-exist", false), "根目录不存在 -> 超分返回 false");

    // 2) 子目录存在但两个模型文件都缺失
    check(makeDir(rifeDir), "建 rife 子目录");
    check(makeDir(esrDir), "建 realesrgan 子目录");
    check(!enhance::loadModel(enhance::KIND_RIFE, root, true), "模型文件全缺 -> RIFE 返回 false");
    check(!enhance::loadModel(enhance::KIND_UPSCALE, root, false), "模型文件全缺 -> 超分返回 false");

    const std::string rifeParam = rifeDir + "/flownet.param";
    const std::string rifeBin = rifeDir + "/flownet.bin";
    const std::string esrParam = esrDir + "/model.param";
    const std::string esrBin = esrDir + "/model.bin";

    // 3) param 是空文件 + bin 缺失
    check(writeFile(rifeParam, 0), "写空的 flownet.param");
    check(!enhance::loadModel(enhance::KIND_RIFE, root, false), "param 为空 + bin 缺失 -> RIFE 返回 false");

    // 4) param 非空 + bin 是空文件
    check(writeFile(rifeParam, 16), "写非空 flownet.param");
    check(writeFile(rifeBin, 0), "写空的 flownet.bin");
    check(!enhance::loadModel(enhance::KIND_RIFE, root, false), "bin 为空 -> RIFE 返回 false");

    // 5) param / bin 都是空文件
    check(writeFile(rifeParam, 0), "把 flownet.param 清空");
    check(!enhance::loadModel(enhance::KIND_RIFE, root, false), "param/bin 都为空 -> RIFE 返回 false");

    // 6) 超分模型：param 为空 + bin 缺失
    check(writeFile(esrParam, 0), "写空的 model.param");
    check(!enhance::loadModel(enhance::KIND_UPSCALE, root, true), "param 为空 + bin 缺失 -> 超分返回 false");

    // 7) 未知 kind
    check(!enhance::loadModel(0, root, false), "kind=0 返回 false");
    check(!enhance::loadModel(3, root, false), "kind=3 返回 false");
    check(!enhance::loadModel(-1, root, false), "kind=-1 返回 false");

    // 8) 加载失败后状态必须干净：后端回到 NONE
    check(enhance::backend(enhance::KIND_RIFE) == enhance::BACKEND_NONE, "失败后 RIFE 后端为 NONE");
    check(enhance::backend(enhance::KIND_UPSCALE) == enhance::BACKEND_NONE, "失败后超分后端为 NONE");

    // ---- C3：线程规划 / 异构判定 / fp16 阈值与默认不变量（纯函数 + 状态，host 可跑）----

    // 常量与任务书一致
    check(enhance::kMinThreads == 1, "kMinThreads == 1");
    check(enhance::kMaxThreads == 8, "kMaxThreads == 8");
    check(enhance::kFallbackThreads == 4, "kFallbackThreads == 4");
    check(enhance::kFp16MeanAbsTol == 2.0, "kFp16MeanAbsTol == 2.0");
    check(enhance::kFp16MaxAbsTol == 16.0, "kFp16MaxAbsTol == 16.0");

    // planThreads：物理大核数为准，取不到回落 4，再夹到 [1, 8] 与逻辑核数
    check(enhance::planThreads(0, 0) == 4, "planThreads(0,0) 回落 4");
    check(enhance::planThreads(-1, 0) == 4, "planThreads(-1,0) 回落 4");
    check(enhance::planThreads(0, 8) == 4, "planThreads(0,8) 回落 4");
    check(enhance::planThreads(1, 8) == 1, "planThreads(1,8) == 1");
    check(enhance::planThreads(2, 8) == 2, "planThreads(2,8) == 2");
    check(enhance::planThreads(4, 8) == 4, "planThreads(4,8) == 4");
    check(enhance::planThreads(8, 8) == 8, "planThreads(8,8) == 8");
    check(enhance::planThreads(12, 16) == 8, "planThreads(12,16) 上限夹到 8");
    check(enhance::planThreads(4, 2) == 2, "planThreads(4,2) 逻辑核数夹到 2");
    check(enhance::planThreads(0, 2) == 2, "planThreads(0,2) 回落后再夹到 2");
    check(enhance::planThreads(1, 0) == 1, "planThreads(1,0) == 1");

    // isHeterogeneous：只有大核与小核同时 > 0 才算大小核异构
    check(!enhance::isHeterogeneous(0, 0), "isHeterogeneous(0,0) == false");
    check(!enhance::isHeterogeneous(0, 4), "isHeterogeneous(0,4) == false");
    check(!enhance::isHeterogeneous(4, 0), "isHeterogeneous(4,0) == false");
    check(!enhance::isHeterogeneous(-1, 4), "isHeterogeneous(-1,4) == false");
    check(enhance::isHeterogeneous(4, 4), "isHeterogeneous(4,4) == true");
    check(enhance::isHeterogeneous(1, 7), "isHeterogeneous(1,7) == true");

    // fp16WithinTolerance：两个阈值都满足才保留 fp16；NaN / 负数一律判超阈值
    check(enhance::fp16WithinTolerance(0.0, 0.0), "fp16 误差 (0,0) 在阈值内");
    check(enhance::fp16WithinTolerance(2.0, 16.0), "fp16 误差恰在阈值边界仍保留");
    check(enhance::fp16WithinTolerance(0.5, 3.0), "fp16 误差 (0.5,3) 在阈值内");
    check(!enhance::fp16WithinTolerance(2.01, 16.0), "fp16 平均误差超阈值 -> 回退");
    check(!enhance::fp16WithinTolerance(0.5, 16.01), "fp16 最大误差超阈值 -> 回退");
    check(!enhance::fp16WithinTolerance(3.0, 20.0), "fp16 双阈值都超 -> 回退");
    check(!enhance::fp16WithinTolerance(std::numeric_limits<double>::quiet_NaN(), 0.0), "fp16 平均误差 NaN -> 回退");
    check(!enhance::fp16WithinTolerance(0.0, std::numeric_limits<double>::quiet_NaN()), "fp16 最大误差 NaN -> 回退");
    check(!enhance::fp16WithinTolerance(-1.0, 0.0), "fp16 平均误差为负 -> 回退");
    check(!enhance::fp16WithinTolerance(0.0, -1.0), "fp16 最大误差为负 -> 回退");

    // 默认不变量：fp16 默认关闭；host（x86）不支持 asimdhp 时 setFp16(true) 必须被忽略
    check(!enhance::fp16Supported(), "host 侧 fp16Supported() == false");
    check(!enhance::fp16Enabled(), "fp16 默认关闭");
    check(!enhance::fp16FallbackTriggered(), "fp16 回退标记默认为 false");
    enhance::setFp16(true);
    check(!enhance::fp16Enabled(), "不支持 fp16 时 setFp16(true) 被忽略");
    enhance::setFp16(false);
    check(!enhance::fp16Enabled(), "setFp16(false) 后仍为关闭");
    enhance::setFp16(true);
    enhance::clearFp16Fallback();
    check(!enhance::fp16FallbackTriggered(), "clearFp16Fallback() 后标记为 false");

    // 线程数：host 上取不到核数信息，自动值必须回落 kFallbackThreads；手动值立即可读
    check(enhance::effectiveThreads() == enhance::kFallbackThreads, "自动线程数在 host 上回落 4");
    enhance::setThreads(2);
    check(enhance::effectiveThreads() == 2, "setThreads(2) -> effectiveThreads() == 2");
    enhance::setThreads(8);
    check(enhance::effectiveThreads() == 8, "setThreads(8) -> effectiveThreads() == 8");
    enhance::setThreads(0);
    check(enhance::effectiveThreads() == enhance::kFallbackThreads, "setThreads(0) 回到自动 -> 回落 4");
    enhance::setThreads(-3);
    check(enhance::effectiveThreads() == enhance::kFallbackThreads, "setThreads(-3) 回到自动 -> 回落 4");

    // detectedCores()：host 上 ncnn CPU 信息接口被 __ANDROID__ 门控掉，必须返回 0
    //（Kotlin 侧据此回落到 FALLBACK_THREADS 个手动线程选项）。
    check(enhance::detectedCores() == 0, "detectedCores() 在 host 上返回 0（接口不可用）");

    std::remove(rifeParam.c_str());
    std::remove(rifeBin.c_str());
    std::remove(esrParam.c_str());
    std::remove(esrBin.c_str());
    ::rmdir(rifeDir.c_str());
    ::rmdir(esrDir.c_str());
    ::rmdir(root.c_str());

    std::printf("%s: %d 项失败\n", g_failed == 0 ? "PASS" : "FAIL", g_failed);
    return g_failed == 0 ? 0 : 1;
}
