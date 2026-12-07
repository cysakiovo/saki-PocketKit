#!/usr/bin/env bash
# 校验一批二进制 / 静态库是否为「纯 SSE2 指令集基线」（不得出现 ymm / zmm 寄存器指令）。
# 背景（2026-12-07 CI 实测）：ncnn::Mat 的内存对齐是**每个编译单元按宏**决定的
#   ncnn src/allocator.h:26-30  -> NCNN_MALLOC_ALIGN 64 / 32 / 16
#   ncnn src/mat.h:14,127       -> #if __AVX__ / #if __AVX512F__
# 只要不同 TU 的 __AVX__ 不一致，就会出现「AVX 代码往 16 字节对齐的缓冲区写 vmovaps ymm」
# -> SIGSEGV（si_addr=0x0，gdb 里表现为 vmovaps %ymm12,(%rax)）。
# 用法：source tools/native-host/check_isa.sh; isa_check <文件...>   # 返回 0 = 一致，1 = 发现 AVX/AVX512

isa_check() {
  local bad=0 f n
  if ! command -v objdump >/dev/null 2>&1; then
    echo "警告：找不到 objdump，跳过指令集基线校验" >&2
    return 0
  fi
  for f in "$@"; do
    [ -f "$f" ] || continue
    n="$(objdump -d --no-show-raw-insn "$f" 2>/dev/null | grep -cE '%ymm|%zmm')"
    echo "  $(basename "$f"): ymm/zmm=${n:-0}"
    if [ "${n:-0}" -gt 0 ] 2>/dev/null; then
      bad=1
      echo "    含 AVX/AVX512 的函数 Top:"
      objdump -d --no-show-raw-insn "$f" 2>/dev/null \
        | awk '/^[0-9a-f]+ </{fn=$2} /%ymm|%zmm/{c[fn]++} END{for(k in c) print c[k], k}' \
        | sort -rn | head -n 10 | sed 's/^/      /'
    fi
  done
  return $bad
}

isa_explain() {
  cat >&2 <<'EOF'
指令集与「纯 SSE2 基线」不一致：ncnn::Mat 的内存对齐按 __AVX__ / __AVX512F__ 逐编译单元决定
（ncnn src/allocator.h:26-30、src/mat.h:14/127）。只要不同 TU 的宏不一致，就会出现
「AVX 代码往 16 字节对齐的缓冲区写 vmovaps ymm」-> SIGSEGV（si_addr=0x0）。
请检查编译器 / 环境是否注入了 -mavx / -march=（ubuntu-24.04 + gcc 15.2 + cmake 4.5.1 的 runner 上出现过：
NCNN_AVX*=OFF、flags.make 里没有 -mavx，libncnn.a 却含 92649 条 ymm 指令）。
EOF
}
