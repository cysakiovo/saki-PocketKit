#!/usr/bin/env bash
# 校验入库二进制与 docs/binaries.sha256 的记录是否一致。
# 用法：
#   bash tools/verify_binaries.sh            # 只校验
#   bash tools/verify_binaries.sh --update   # 按当前入库文件重写清单（改完要同步 docs/developer-guide.md「入库二进制」）
# 退出码：0 通过；1 校验失败；2 环境或清单缺失。
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT" || exit 2
MANIFEST="docs/binaries.sha256"
PATTERN='\.(a|so|bin|param|jar|apk|aar|zip|jks|pem)$'

if ! git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  echo "不在 git 仓库里，无法枚举入库文件" >&2
  exit 2
fi

tracked="$(git -c core.quotepath=false ls-files | grep -E "$PATTERN" | sort)"
if [ -z "$tracked" ]; then
  echo "没有找到入库二进制" >&2
  exit 2
fi

if [ "${1:-}" = "--update" ]; then
  {
    echo "# 入库二进制校验清单（sha256sum -c 兼容格式）"
    echo "# 由 tools/verify_binaries.sh --update 生成；来源与版本见 docs/developer-guide.md「入库二进制」"
    printf '%s\n' "$tracked" | while IFS= read -r f; do
      sha256sum "$f"
    done
  } > "$MANIFEST"
  echo "已重写 $MANIFEST（$(printf '%s\n' "$tracked" | wc -l) 项）"
  exit 0
fi

if [ ! -f "$MANIFEST" ]; then
  echo "缺少清单：$MANIFEST（先跑 bash tools/verify_binaries.sh --update）" >&2
  exit 2
fi

fail=0
tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT
grep -v '^[[:space:]]*#' "$MANIFEST" | grep -v '^[[:space:]]*$' > "$tmp"
if sha256sum -c "$tmp"; then
  echo "清单校验通过（$(wc -l < "$tmp") 项）"
else
  echo "清单校验失败：文件内容与 $MANIFEST 记录不一致" >&2
  fail=1
fi

listed="$(grep -v '^[[:space:]]*#' "$MANIFEST" | grep -v '^[[:space:]]*$' | sed 's/^[0-9a-fA-F]\{64\}  //' | sort -u)"
missing="$(comm -13 <(printf '%s\n' "$listed") <(printf '%s\n' "$tracked"))"
if [ -n "$missing" ]; then
  echo "以下入库二进制未登记在 $MANIFEST：" >&2
  printf '%s\n' "$missing" | sed 's/^/  /' >&2
  fail=1
fi
extra="$(comm -23 <(printf '%s\n' "$listed") <(printf '%s\n' "$tracked"))"
if [ -n "$extra" ]; then
  echo "清单里有已不在仓库中的文件：" >&2
  printf '%s\n' "$extra" | sed 's/^/  /' >&2
  fail=1
fi

if [ "$fail" = 0 ]; then
  echo "VERIFY OK"
else
  echo "VERIFY FAILED" >&2
fi
exit "$fail"
