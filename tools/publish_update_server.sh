#!/usr/bin/env bash
# 发布到应用内更新服务器：上传 APK，并用 tools/update_manifest.py 生成/签名 version.json
# 用法：UPDATE_MANIFEST_SIGNING_KEY=<仓库外清单私钥> tools/publish_update_server.sh <apk 路径> [更新说明]
# 建议把 UPDATE_MANIFEST_SIGNING_KEY 写进本机 tools/publish.local.env（不入库）。
set -euo pipefail

# 本机私有配置（不入库）：UPDATE_SSH_HOST / UPDATE_SSH_KEY / UPDATE_PUBLIC_BASE /
# UPDATE_MANIFEST_SIGNING_KEY（私钥路径，仓库外）
[ -f "$(dirname "$0")/publish.local.env" ] && . "$(dirname "$0")/publish.local.env"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APK="${1:?用法: tools/publish_update_server.sh <apk路径> [更新说明]}"
CHANGELOG="${2:-}"
SSH_HOST="${UPDATE_SSH_HOST:-root@<更新服务器>}"
SSH_KEY="${UPDATE_SSH_KEY:-$HOME/.ssh/<私钥文件名>}"
REMOTE_DIR="${UPDATE_REMOTE_DIR:-/var/www/videocut-update/update}"
PUBLIC_BASE="${UPDATE_PUBLIC_BASE:-http://<更新服务器>/update}"
AAPT2="${AAPT2:-}"
case "$SSH_HOST" in *"<"*) echo "请先在 tools/publish.local.env 里填好 UPDATE_SSH_HOST / UPDATE_SSH_KEY / UPDATE_PUBLIC_BASE" >&2; exit 2;; esac
if [ -z "${UPDATE_MANIFEST_SIGNING_KEY:-}" ]; then
  echo "缺少签名私钥：请设置 UPDATE_MANIFEST_SIGNING_KEY（仓库外的 P-256 私钥路径，可写在 tools/publish.local.env）" >&2
  exit 2
fi

NAME="$(basename "$APK")"
SHA="$(sha256sum "$APK" | cut -d' ' -f1)"
SIZE="$(stat -c %s "$APK")"
TMP_JSON="$(mktemp "${TMPDIR:-/tmp}/saki-version.XXXXXX.json")"
trap 'rm -f "$TMP_JSON"' EXIT

# 统一由 update_manifest.py 从 APK 读版本号、生成 schema 2 签名清单；
# payload.assetName 用 APK 的 .apk 文件名，顶层 apkUrl 指向服务器上的 .apk。
MANIFEST_ARGS=(--apk "$APK" --apk-url "$PUBLIC_BASE/$NAME" --changelog="$CHANGELOG" --out "$TMP_JSON")
if [ -n "$AAPT2" ]; then MANIFEST_ARGS+=(--aapt2 "$AAPT2"); fi
python3 "$ROOT/tools/update_manifest.py" build "${MANIFEST_ARGS[@]}"

SSH_OPTS="-o StrictHostKeyChecking=no -o ConnectTimeout=15 -o BatchMode=yes -i $SSH_KEY"
ssh $SSH_OPTS "$SSH_HOST" "mkdir -p $REMOTE_DIR"
scp $SSH_OPTS "$APK" "$SSH_HOST:$REMOTE_DIR/$NAME"
scp $SSH_OPTS "$TMP_JSON" "$SSH_HOST:$REMOTE_DIR/version.json"
ssh $SSH_OPTS "$SSH_HOST" "chmod 644 $REMOTE_DIR/$NAME $REMOTE_DIR/version.json; sha256sum $REMOTE_DIR/$NAME; cat $REMOTE_DIR/version.json"
mkdir -p "$ROOT/dist"
cp "$TMP_JSON" "$ROOT/dist/version.json"
echo "published: $PUBLIC_BASE/$NAME ($SIZE bytes, sha256 $SHA)"
