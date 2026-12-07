#!/usr/bin/env bash
# 主机侧原生测试：配置 + 构建 enhance_core，运行 enhance_host_test（功能检查）与
# enhance_golden_test（真实推理一次 + 与 testdata/golden 黄金帧逐像素比对）。
# 不碰 gradle、不碰 Android 侧 JNI；构建目录默认在 /tmp/native-host 下，不污染 git 工作区。
#
# 用法：
#   bash tools/native-host/run_host_test.sh                 # 构建 + 功能检查 + 黄金帧对比
#   bash tools/native-host/run_host_test.sh --no-golden     # 只跑功能检查
#   bash tools/native-host/run_host_test.sh --golden-only   # 只跑黄金帧对比
#   bash tools/native-host/run_host_test.sh --build-only    # 只构建
#   追加 --dump <out.ppm> 可把本次推理输出与合成输入落盘（对比失败时用来审 diff）
# 环境变量：
#   NATIVE_HOST_ROOT      工作根目录，默认 /tmp/native-host
#   NCNN_INSTALL_PREFIX   主机版 ncnn 安装目录，默认 $NATIVE_HOST_ROOT/ncnn-install
#   HOST_BUILD_DIR        enhance 主机构建目录，默认 $NATIVE_HOST_ROOT/enhance-host-build
#   ENHANCE_MODEL_DIR     模型目录，默认 app/src/main/assets/enhance
#   ENHANCE_GOLDEN        黄金帧路径，默认 app/src/main/cpp/testdata/golden/upscale_32x32_x4.ppm
#   AUTO_BUILD_NCNN       缺主机版 ncnn 时是否自动调用 build_ncnn.sh，默认 1
# 退出码：0 通过；1 失败；2 黄金帧文件缺失（CI 据此生成并上传 artifact）；
#       3 黄金帧测试进程被信号终止（崩溃，不是像素差异）。
# 构建后会校验指令集基线（纯 SSE2，ymm/zmm 必须为 0），不满足直接失败。
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
WORK="${NATIVE_HOST_ROOT:-/tmp/native-host}"
PREFIX="${NCNN_INSTALL_PREFIX:-$WORK/ncnn-install}"
BUILD="${HOST_BUILD_DIR:-$WORK/enhance-host-build}"
CPP_DIR="$ROOT/app/src/main/cpp"
MODEL_DIR="${ENHANCE_MODEL_DIR:-$ROOT/app/src/main/assets/enhance}"
GOLDEN="${ENHANCE_GOLDEN:-$CPP_DIR/testdata/golden/upscale_32x32_x4.ppm}"
JOBS="${JOBS:-$(nproc 2>/dev/null || echo 2)}"
NCNN_CMAKE_DIR="$PREFIX/lib/cmake/ncnn"

# 与 build_ncnn.sh 一致的 x86 指令集基线（纯 SSE2，不生成 AVX/AVX512）。
# ncnn::Mat 的对齐按 __AVX__/__AVX512F__ 逐 TU 决定，两侧指令集必须一致，否则推理时 vmovaps SIGSEGV。
ISA_BASELINE_FLAGS="${ISA_BASELINE_FLAGS:--march=x86-64 -mtune=generic -mno-avx -mno-avx2 -mno-fma -mno-f16c -mno-avx512f}"
source "$ROOT/tools/native-host/check_isa.sh"

MODE="all"
DUMP=""
while [ $# -gt 0 ]; do
  case "$1" in
    --no-golden) MODE="no-golden" ;;
    --golden-only) MODE="golden-only" ;;
    --build-only) MODE="build-only" ;;
    --dump) DUMP="${2:-}"; shift ;;
    *) echo "未知参数：$1" >&2; exit 1 ;;
  esac
  shift
done

if [ ! -f "$MODEL_DIR/realesr-general-x4v3/model.param" ]; then
  echo "找不到模型：$MODEL_DIR/realesr-general-x4v3/model.param" >&2
  exit 1
fi

if [ ! -f "$NCNN_CMAKE_DIR/ncnnConfig.cmake" ]; then
  if [ "${AUTO_BUILD_NCNN:-1}" = "1" ]; then
    echo "==> 未找到主机版 ncnn（$NCNN_CMAKE_DIR），先执行 build_ncnn.sh"
    bash "$ROOT/tools/native-host/build_ncnn.sh" || exit 1
  else
    echo "未找到主机版 ncnn：$NCNN_CMAKE_DIR（先跑 bash tools/native-host/build_ncnn.sh）" >&2
    exit 1
  fi
fi

echo "==> configure enhance（主机，ncnn_DIR=$NCNN_CMAKE_DIR）"
cmake -S "$CPP_DIR" -B "$BUILD" \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_CXX_FLAGS="$ISA_BASELINE_FLAGS" \
  -Dncnn_DIR="$NCNN_CMAKE_DIR" \
  -DENHANCE_ENABLE_VULKAN=OFF \
  -DENHANCE_HOST_TEST_SRC="$CPP_DIR/enhance_host_test.cpp" \
  -DENHANCE_GOLDEN_TEST_SRC="$CPP_DIR/enhance_golden_test.cpp" || exit 1
echo "==> build（-j$JOBS）"
cmake --build "$BUILD" --parallel "$JOBS" || exit 1

# 兜底校验：enhance 侧目标文件与测试二进制同样必须是纯 SSE2（不得出现 ymm/zmm）。
echo "==> 校验指令集基线（不得出现 ymm/zmm）"
if ! isa_check "$BUILD"/*.a "$BUILD"/enhance_host_test "$BUILD"/enhance_golden_test; then
  isa_explain
  exit 1
fi

if [ "$MODE" = "build-only" ]; then
  exit 0
fi

rc=0
if [ "$MODE" != "golden-only" ]; then
  echo "==> enhance_host_test"
  "$BUILD/enhance_host_test" || rc=1
fi

grc=0
if [ "$MODE" != "no-golden" ]; then
  echo "==> enhance_golden_test --compare $GOLDEN"
  args=(--compare "$MODEL_DIR" "$GOLDEN")
  if [ -n "$DUMP" ]; then
    mkdir -p "$(dirname "$DUMP")"
    args+=(--dump "$DUMP" --dump-input "${DUMP%.ppm}_input.ppm")
  fi
  "$BUILD/enhance_golden_test" "${args[@]}"
  grc=$?
fi

if [ "$rc" != "0" ]; then
  echo "HOST TEST FAILED"
  exit 1
fi
if [ "$grc" = "2" ]; then
  echo "黄金帧缺失：$GOLDEN（用 bash tools/native-host/gen_golden.sh 生成）"
  exit 2
fi
# 进程被信号终止时 bash 的 $? 是 128+信号号；这类失败和「像素差异」要分开报，
# 否则 CI 会去渲染一张根本不存在的实际输出图，错误信息完全跑偏。
if [ "$grc" -gt 128 ] 2>/dev/null; then
  echo "黄金帧测试进程被信号终止（信号 $((grc - 128))）：这是崩溃，不是像素差异"
  exit 3
fi
if [ "$grc" != "0" ]; then
  echo "GOLDEN COMPARE FAILED"
  exit 1
fi
echo "HOST TEST OK"
exit 0
