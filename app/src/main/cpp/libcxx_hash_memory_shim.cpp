// 兼容补丁：ncnn 20261020 预编译包里的 glslang 是用更新的 libc++ 头编译的，
// 其 std::hash<std::string> 引用了 std::__ndk1::__hash_memory；NDK 26.1 (LLVM 17)
// 的 libc++ 既没有导出该符号、头文件里也没有声明（只有 __murmur2_or_cityhash）。
// 这里按上游 libc++ src/functional.cpp 的实现补一份弱定义：
//   size_t __hash_memory(const void* ptr, size_t size) noexcept
//     { return __murmur2_or_cityhash<size_t>()(ptr, size); }
// 只有运行时编译 SPIR-V（Vulkan 路径）时 glslang 才会调用它，CPU 路径永不触发。
#include <__functional/hash.h>

#if !defined(_LIBCPP_BEGIN_NAMESPACE_STD)
#error "libc++ internal macros not found; this shim needs libc++ headers"
#endif

_LIBCPP_BEGIN_NAMESPACE_STD

__attribute__((weak)) size_t __hash_memory(const void* ptr, size_t size) noexcept
{
    return __murmur2_or_cityhash<size_t>()(ptr, size);
}

_LIBCPP_END_NAMESPACE_STD
