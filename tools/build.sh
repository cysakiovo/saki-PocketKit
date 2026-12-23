#!/usr/bin/env bash
# 构建 saki-PocketKit APK，产物复制到 dist/（文件名带版本号）
# 用法：tools/build.sh [debug|release] [额外 gradle 参数...]
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
source "$ROOT/tools/build_env.sh"
cd "$ROOT"

VARIANT="${1:-debug}"
if [ "$#" -gt 0 ]; then shift; fi

case "$VARIANT" in
  debug)
    TASK=assembleDebug
    OUT_DIR=app/build/outputs/apk/debug
    ;;
  release)
    TASK=assembleRelease
    OUT_DIR=app/build/outputs/apk/release
    if ! grep -q '^release.storeFile=' "$ROOT/local.properties" 2>/dev/null && [ -z "${SAKI_KEYSTORE_PATH:-}" ]; then
      echo "release 构建需要签名：请在 local.properties 里写 release.storeFile / release.storePassword / release.keyAlias / release.keyPassword" >&2
      echo "或导出环境变量 SAKI_KEYSTORE_PATH / SAKI_KEYSTORE_PASSWORD / SAKI_KEY_ALIAS / SAKI_KEY_PASSWORD" >&2
      exit 2
    fi
    ;;
  *)
    echo "用法: tools/build.sh [debug|release] [gradle 参数...]" >&2
    exit 2
    ;;
esac

VER="$(sed -n 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"\([^"]*\)".*/\1/p' app/build.gradle.kts | head -n1)"

./gradlew --no-daemon "$TASK" "$@"

SRC="$(ls -1 "$OUT_DIR"/*.apk | head -n1)"
mkdir -p "$ROOT/dist"
DEST="$ROOT/dist/saki-PocketKit-$VER-$VARIANT.apk"
cp -f "$SRC" "$DEST"
ls -lh "$DEST"
sha256sum "$DEST"
