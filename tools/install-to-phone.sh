#!/usr/bin/env bash
# install-to-phone.sh - 无线 ADB 安装 dist/ 里的 APK 到手机
#   bash tools/install-to-phone.sh [apk路径] [设备ip]
#   默认 APK: dist/ 里最新的 *-debug.apk；默认设备: 100.94.14.32:5555
# 前提: 手机已开「开发者选项 -> 无线调试」, 且已 adbw pair 配对过
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ADB="${ADB:-adb}"
IP="${2:-100.94.14.32}"
PORT="5555"

APK="${1:-}"
if [ -z "$APK" ]; then
  APK="$(ls -1t "$ROOT"/dist/*-debug.apk 2>/dev/null | head -1 || true)"
fi
if [ -z "$APK" ] || [ ! -f "$APK" ]; then
  echo "找不到 APK，先跑 bash tools/build.sh debug"; exit 2
fi
echo "APK : $APK ($(stat -c%s "$APK") bytes)"
echo "SHA : $(sha256sum "$APK" | cut -d' ' -f1)"

# 1. 已连接就直接用
SERIAL="$("$ADB" devices | awk 'NR>1 && $2=="device"{print $1; exit}')"
if [ -z "$SERIAL" ]; then
  echo "未连接设备，尝试 adb connect $IP:$PORT ..."
  "$ADB" connect "$IP:$PORT" || true
  sleep 2
  SERIAL="$("$ADB" devices | awk 'NR>1 && $2=="device"{print $1; exit}')"
fi
if [ -z "$SERIAL" ]; then
  echo "连接失败：手机上确认 无线调试 已开、Tailscale 在线；首次需 adbw pair <ip:端口> <配对码>"
  exit 3
fi
echo "设备: $SERIAL"

# 2. 安装（-r 覆盖保留数据；-g 授予运行时权限）
echo "开始安装，tailnet 传 45MB 约需 2~5 分钟 ..."
if "$ADB" -s "$SERIAL" install -r -g "$APK"; then
  echo "安装成功"
  "$ADB" -s "$SERIAL" shell dumpsys package com.saki.pocketkit | grep -m2 'versionName\|versionCode' || true
  exit 0
else
  echo "安装失败；若提示 INSTALL_FAILED_INSUFFICIENT_STORAGE 请先清理手机存储"
  exit 4
fi
