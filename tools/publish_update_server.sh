#!/usr/bin/env bash
# 发布到应用内更新服务器：上传 APK，并按 APK 自动生成 version.json
# 用法：tools/publish_update_server.sh <apk 路径> [更新说明]
set -euo pipefail

# 本机私有配置（不入库）：UPDATE_SSH_HOST / UPDATE_SSH_KEY / UPDATE_PUBLIC_BASE
[ -f "$(dirname "$0")/publish.local.env" ] && . "$(dirname "$0")/publish.local.env"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="${1:?用法: tools/publish_update_server.sh <apk路径> [更新说明]}"
CHANGELOG="${2:-}"
SSH_HOST="${UPDATE_SSH_HOST:-root@<更新服务器>}"
SSH_KEY="${UPDATE_SSH_KEY:-$HOME/.ssh/<私钥文件名>}"
REMOTE_DIR="${UPDATE_REMOTE_DIR:-/var/www/videocut-update/update}"
PUBLIC_BASE="${UPDATE_PUBLIC_BASE:-http://<更新服务器>/update}"
AAPT2="${AAPT2:-/opt/android-sdk/build-tools/35.0.0/aapt2}"
case "$SSH_HOST" in *"<"*) echo "请先在 tools/publish.local.env 里填好 UPDATE_SSH_HOST / UPDATE_SSH_KEY / UPDATE_PUBLIC_BASE" >&2; exit 2;; esac

NAME="$(basename "$APK")"
SHA="$(sha256sum "$APK" | cut -d' ' -f1)"
SIZE="$(stat -c %s "$APK")"
BADGING="$("$AAPT2" dump badging "$APK")"
VC="$(printf '%s' "$BADGING" | sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" | head -1)"
VN="$(printf '%s' "$BADGING" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -1)"
[ -n "$VC" ] && [ -n "$VN" ] || { echo "无法从 APK 读取版本号" >&2; exit 2; }

python3 - "$VC" "$VN" "$PUBLIC_BASE/$NAME" "$SHA" "$SIZE" "$CHANGELOG" > /tmp/version.json <<'PY'
import json, sys
vc, vn, url, sha, size, log = sys.argv[1:7]
print(json.dumps({
    "versionCode": int(vc),
    "versionName": vn,
    "apkUrl": url,
    "sha256": sha,
    "size": int(size),
    "changelog": log,
    "force": False,
}, ensure_ascii=False, indent=2))
PY

SSH_OPTS="-o StrictHostKeyChecking=no -o ConnectTimeout=15 -o BatchMode=yes -i $SSH_KEY"
ssh $SSH_OPTS "$SSH_HOST" "mkdir -p $REMOTE_DIR"
scp $SSH_OPTS "$APK" /tmp/version.json "$SSH_HOST:$REMOTE_DIR/"
ssh $SSH_OPTS "$SSH_HOST" "chmod 644 $REMOTE_DIR/$NAME $REMOTE_DIR/version.json; sha256sum $REMOTE_DIR/$NAME; cat $REMOTE_DIR/version.json"
cp /tmp/version.json "$ROOT/dist/version.json"
echo "published: $PUBLIC_BASE/$NAME ($SIZE bytes, sha256 $SHA)"
