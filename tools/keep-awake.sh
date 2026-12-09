#!/usr/bin/env bash
# 让安卓设备保持常亮（不熄屏、不自动锁屏），给真机测试用。
#
# 用法:
#   tools/keep-awake.sh                # 默认设备 100.94.14.32:44353，每 180 秒唤醒一次
#   tools/keep-awake.sh <serial> 120   # 指定设备与间隔
#
# 做三件事:
#   1. svc power stayon true —— 插着电时保持屏幕常亮（部分 ROM 会忽略，所以还要第 3 步）
#   2. screen_off_timeout 设成 30 分钟上限（系统只允许到 30 分钟）
#   3. 后台循环每 <间隔> 秒发一次 KEYCODE_WAKEUP，把已经黑掉的屏叫回来
# 停止: kill 掉本脚本进程即可，设备侧只留下 stayon/timeout 两条可随时改回的设置。
set -u

ADB="${ADB:-/opt/android-sdk/platform-tools/adb}"
SERIAL="${1:-100.94.14.32:44353}"
INTERVAL="${2:-180}"

connect() {
  "$ADB" connect "$SERIAL" >/dev/null 2>&1 || true
}

if ! "$ADB" -s "$SERIAL" get-state >/dev/null 2>&1; then
  connect
fi

if ! "$ADB" -s "$SERIAL" get-state >/dev/null 2>&1; then
  echo "[keep-awake] 无法连接 $SERIAL，先在手机上打开「无线调试」并确认端口" >&2
  exit 1
fi

"$ADB" -s "$SERIAL" shell svc power stayon true || true
"$ADB" -s "$SERIAL" shell settings put system screen_off_timeout 1800000 || true

echo "[keep-awake] 已连接 $SERIAL，每 ${INTERVAL}s 唤醒一次；Ctrl-C 或 kill 结束"

while true; do
  if ! "$ADB" -s "$SERIAL" get-state >/dev/null 2>&1; then
    connect
  fi
  "$ADB" -s "$SERIAL" shell input keyevent KEYCODE_WAKEUP >/dev/null 2>&1 || true
  sleep "$INTERVAL"
done
