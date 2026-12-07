#!/usr/bin/env bash
# 重新生成黄金帧：真实跑一次推理（32x32 合成输入 -> 128x128 输出），写入
# app/src/main/cpp/testdata/golden/upscale_32x32_x4.ppm，并立刻自比对一遍确认新帧能过。
# 脚本不执行任何 git 操作，写完请自己 git diff 审阅后再提交。
#
# 什么时候需要重新生成：
#   - 有意改了推理链路：realesrgan.cpp / enhance_core.cpp 的 upscale、分块、缩放、通道顺序；
#   - 换了模型文件：app/src/main/assets/enhance/realesr-general-x4v3/；
#   - 升级了 ncnn（NCNN_VERSION）导致数值基线变化。
# 什么时候不该重新生成：纯重构 / 注释 / 格式化，或者只是测试自己挂了 —— 先看 diff 再决定。
# 审 diff（PPM 是二进制，git diff 看不出内容）：
#   python3 tools/native-host/ppm2png.py <旧.ppm> <旧.png>
#   python3 tools/native-host/ppm2png.py <新.ppm> <新.png>
#   python3 tools/native-host/ppm2png.py --diff <旧.ppm> <新.ppm> <diff.png>
#
# 用法：bash tools/native-host/gen_golden.sh [--out <golden.ppm>]
# 退出码：0 成功；1 失败。
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
WORK="${NATIVE_HOST_ROOT:-/tmp/native-host}"
BUILD="${HOST_BUILD_DIR:-$WORK/enhance-host-build}"
CPP_DIR="$ROOT/app/src/main/cpp"
MODEL_DIR="${ENHANCE_MODEL_DIR:-$ROOT/app/src/main/assets/enhance}"
OUT="${ENHANCE_GOLDEN:-$CPP_DIR/testdata/golden/upscale_32x32_x4.ppm}"
INPUT_OUT="$(dirname "$OUT")/input_32x32.ppm"

while [ $# -gt 0 ]; do
  case "$1" in
    --out) OUT="${2:-}"; INPUT_OUT="$(dirname "$OUT")/input_32x32.ppm"; shift ;;
    *) echo "未知参数：$1" >&2; exit 1 ;;
  esac
  shift
done

bash "$ROOT/tools/native-host/run_host_test.sh" --build-only || exit 1
BIN="$BUILD/enhance_golden_test"
mkdir -p "$(dirname "$OUT")"

echo "==> 生成黄金帧 -> $OUT"
"$BIN" --write "$MODEL_DIR" "$OUT" --dump-input "$INPUT_OUT" || exit 1
echo "==> 自比对（确认新黄金帧自己能过）"
"$BIN" --compare "$MODEL_DIR" "$OUT" || exit 1
echo "黄金帧已更新：$OUT"
echo "提交前请用 tools/native-host/ppm2png.py 渲染新旧两版 + 差异图，人工确认改动符合预期"
