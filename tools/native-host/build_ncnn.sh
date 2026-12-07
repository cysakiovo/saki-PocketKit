#!/usr/bin/env bash
# 构建主机版（x86_64 Linux）ncnn 静态库，供原生主机测试（enhance_host_test / enhance_golden_test）使用。
# Android 侧用的是 app/src/main/cpp/third_party/ncnn/arm64-v8a 预编译包，这里只管主机侧，两者互不影响。
#
# 用法：
#   bash tools/native-host/build_ncnn.sh              # 构建并安装；已装好且选项未变则直接跳过
#   FORCE=1 bash tools/native-host/build_ncnn.sh      # 强制重新配置 + 重建
# 环境变量（都有默认值）：
#   NATIVE_HOST_ROOT     工作根目录，默认 /tmp/native-host（不污染 git 工作区）
#   NCNN_VERSION         ncnn git tag，默认 20261020（与 third_party/ncnn/arm64-v8a 的 NCNN_VERSION 一致）
#   NCNN_SRC / NCNN_BUILD / NCNN_INSTALL_PREFIX   源码 / 构建 / 安装目录
#   NCNN_SIMD            x86 SIMD 档位，默认 sse2；avx512 仅用于实测跨档位差异，不要用于 CI
#   JOBS                 并行编译任务数，默认 nproc
# 退出码：0 成功（含命中缓存跳过）；1 失败。
set -uo pipefail

WORK="${NATIVE_HOST_ROOT:-/tmp/native-host}"
VERSION="${NCNN_VERSION:-20261020}"
SRC="${NCNN_SRC:-$WORK/ncnn-src}"
BUILD="${NCNN_BUILD:-$WORK/ncnn-build}"
PREFIX="${NCNN_INSTALL_PREFIX:-$WORK/ncnn-install}"
JOBS="${JOBS:-$(nproc 2>/dev/null || echo 2)}"

# SIMD 档位：默认只保留 SSE2 基线。
# 原因：ncnn 的 x86 kernel 是运行时按 CPU 特性分派的（AVX / AVX2 / AVX512 各有一份代码），
# 本地机器与 CI runner 的 CPU 不同就会走到不同 kernel，浮点累加顺序不同会让黄金帧出现个别像素抖动。
# 主机测试要验的是「推理链路没被改坏」，不是「x86 SIMD kernel 对不对」，所以统一成一条代码路径；
# 顺带少编一堆 *_avx*.cpp，构建也快不少。
# NCNN_RUNTIME_CPU 必须一起关掉（见下面 NCNN_OPTS 的说明），否则只关 AVX 档位不够。
SIMD="${NCNN_SIMD:-sse2}"
case "$SIMD" in
  sse2)
    SIMD_OPTS=(
      -DNCNN_SSE2=ON
      -DNCNN_AVX=OFF
      -DNCNN_AVX2=OFF
      -DNCNN_AVXVNNI=OFF
      -DNCNN_AVXVNNIINT8=OFF
      -DNCNN_AVXVNNIINT16=OFF
      -DNCNN_AVXNECONVERT=OFF
      -DNCNN_AVX512=OFF
      -DNCNN_AVX512VNNI=OFF
      -DNCNN_AVX512BF16=OFF
      -DNCNN_AVX512FP16=OFF
      -DNCNN_FMA=OFF
      -DNCNN_F16C=OFF
      -DNCNN_FMA4=OFF
      -DNCNN_XOP=OFF
    )
    ;;
  avx512)
    SIMD_OPTS=(-DNCNN_SSE2=ON -DNCNN_AVX=ON -DNCNN_AVX2=ON -DNCNN_AVX512=ON)
    ;;
  *)
    echo "未知的 NCNN_SIMD=$SIMD（可选 sse2 / avx512）" >&2
    exit 1
    ;;
esac

# NCNN_VULKAN 必须 ON：realesrgan.cpp / third_party/rife-ncnn-vulkan/rife.h 无条件使用
# ncnn::VulkanDevice / ncnn::Pipeline / net.set_vulkan_device() / ncnn::get_gpu_device()，
# NCNN_VULKAN=OFF 时 ncnn 头文件会把这些声明剔除，主机侧根本编译不过。
# 与 third_party/ncnn/arm64-v8a 预编译包保持一致（NCNN_VULKAN ON / NCNN_SIMPLEVK ON / 自带 glslang）。
# 注意：这只影响「ncnn 库里有没有 Vulkan 代码」；主机测试仍用 -DENHANCE_ENABLE_VULKAN=OFF 跑纯 CPU，
# 不会在 runner 上初始化 Vulkan，CI 不需要 GPU。
# NCNN_RUNTIME_CPU=OFF：关掉「同一份 kernel 按 CPU 特性编多份、运行时再分派」的机制，只留 SSE2 基线一份。
# 原因：开着它时 src/layer/x86/convolution_im2col_gemm_int8.h 会按编译期宏选命名空间
#   #if NCNN_RUNTIME_CPU && __AVX512F__  -> Gemm_x86_avx512_utility
#   #elif NCNN_RUNTIME_CPU && __AVX__   -> Gemm_x86_avx_utility
#   #else                               -> Gemm_x86_utility
# CI runner（gcc 15.2 / cmake 4.5.1）上 convolution_x86.cpp 会被编出 __AVX__ 变体、引用
# Gemm_x86_avx_utility::pack_A_tile_int8 / gemm_transB_packed_tile_int8，但对应 AVX 变体的定义没进 libncnn.a，
# 链接 enhance_host_test 时报 undefined reference；本地 gcc 编出来不触发，所以只有 CI 红。
# 关掉后每个源文件只编一次、不存在跨变体符号，也和「统一一条代码路径保黄金帧稳定」的初衷一致。
# 想复现旧行为可设 NCNN_RUNTIME_CPU=ON 覆盖。
NCNN_OPTS=(
  -DCMAKE_BUILD_TYPE=Release
  -DNCNN_RUNTIME_CPU="${NCNN_RUNTIME_CPU:-OFF}"
  -DCMAKE_INSTALL_PREFIX="$PREFIX"
  -DNCNN_VULKAN=ON
  -DNCNN_SIMPLEVK=ON
  -DNCNN_SYSTEM_GLSLANG=OFF
  -DNCNN_SHARED_LIB=OFF
  -DNCNN_OPENMP=ON
  -DNCNN_THREADS=ON
  -DNCNN_BUILD_TOOLS=OFF
  -DNCNN_BUILD_EXAMPLES=OFF
  -DNCNN_BUILD_BENCHMARK=OFF
  -DNCNN_BUILD_TESTS=OFF
  "${SIMD_OPTS[@]}"
)

need() { command -v "$1" >/dev/null 2>&1 || { echo "缺少 $1" >&2; exit 1; }; }
need git
need cmake

CMAKE_VER="$(cmake --version | head -n1 | awk '{print $3}')"
CXX_BIN="${CXX:-c++}"
CXX_VER="$("$CXX_BIN" --version 2>/dev/null | head -n1)"
STAMP_FILE="$PREFIX/.native-host-ncnn-stamp"
STAMP="ncnn=$VERSION simd=$SIMD cmake=$CMAKE_VER cxx=$CXX_VER opts=${NCNN_OPTS[*]}"

if [ "${FORCE:-0}" != "1" ] && [ -f "$PREFIX/lib/cmake/ncnn/ncnnConfig.cmake" ] && [ -f "$STAMP_FILE" ] && [ "$(cat "$STAMP_FILE")" = "$STAMP" ]; then
  echo "ncnn $VERSION 已在 $PREFIX 就绪（版本 / 工具链 / 选项均未变），跳过构建"
  exit 0
fi

mkdir -p "$WORK"
if [ ! -d "$SRC/.git" ]; then
  echo "==> clone ncnn $VERSION"
  rm -rf "$SRC"
  git clone --depth 1 --branch "$VERSION" https://github.com/Tencent/ncnn.git "$SRC" || exit 1
fi

# NCNN_VULKAN=ON 且 NCNN_SYSTEM_GLSLANG=OFF 时，ncnn 用仓库自带的 glslang 子模块（nihui/glslang）
if [ ! -f "$SRC/glslang/CMakeLists.txt" ]; then
  echo "==> 拉取 glslang 子模块"
  git -C "$SRC" submodule update --init --depth 1 glslang || exit 1
fi

echo "==> configure ncnn（cmake $CMAKE_VER，SIMD=$SIMD）"
cmake -S "$SRC" -B "$BUILD" "${NCNN_OPTS[@]}" || exit 1
echo "==> build ncnn（-j$JOBS）"
cmake --build "$BUILD" --parallel "$JOBS" || exit 1
echo "==> install ncnn -> $PREFIX"
cmake --install "$BUILD" || exit 1
printf '%s' "$STAMP" > "$STAMP_FILE"
echo "ncnn $VERSION 安装完成：$PREFIX"
