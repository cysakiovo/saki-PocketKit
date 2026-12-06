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
#include <string>
#include <sys/stat.h>
#include <unistd.h>

// enhance_core.h 本次不改，vulkanCompiled() 在这里本地声明（实现见 enhance_core.cpp）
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
