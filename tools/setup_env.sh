#!/usr/bin/env bash
set -euo pipefail
export DEBIAN_FRONTEND=noninteractive

pick_url() {
  for u in "$@"; do
    code=$(curl -sL -o /dev/null -m 10 -r 0-1024 -w '%{http_code}' "$u" || true)
    echo "  probe $u -> $code" >&2
    if [ "$code" = "200" ] || [ "$code" = "206" ]; then
      echo "$u"
      return 0
    fi
  done
  return 1
}

echo "[1/5] jdk17"
if ! command -v java >/dev/null 2>&1; then
  cp -n /etc/apt/sources.list /etc/apt/sources.list.bak.bilicut || true
  MIRROR=$(pick_url http://archive.ubuntu.com/ubuntu http://mirrors.tuna.tsinghua.edu.cn/ubuntu http://mirrors.aliyun.com/ubuntu) || {
    echo "no reachable apt mirror"
    exit 1
  }
  echo "  apt mirror: $MIRROR"
  sed -i "s#http://mirrors.cloud.aliyuncs.com/ubuntu#$MIRROR#g" /etc/apt/sources.list
  apt-get update -qq
  apt-get install -y -qq openjdk-17-jdk-headless
fi
java -version > /tmp/java-version.txt 2>&1 || true
head -2 /tmp/java-version.txt

echo "[2/5] gradle 8.9"
if [ ! -x /opt/gradle/gradle-8.9/bin/gradle ]; then
  URL=$(pick_url     https://mirrors.cloud.tencent.com/gradle/gradle-8.9-bin.zip     https://mirrors.huaweicloud.com/gradle/gradle-8.9-bin.zip     https://services.gradle.org/distributions/gradle-8.9-bin.zip) || {
    echo "no reachable gradle mirror"
    exit 1
  }
  echo "  gradle from: $URL"
  mkdir -p /opt/gradle
  curl -fL --retry 3 --connect-timeout 15 -o /tmp/gradle-8.9-bin.zip "$URL"
  unzip -q -o /tmp/gradle-8.9-bin.zip -d /opt/gradle
fi
/opt/gradle/gradle-8.9/bin/gradle --version > /tmp/gradle-version.txt 2>&1 || true
grep -E '^Gradle ' /tmp/gradle-version.txt || true

echo "[3/5] android cmdline-tools"
export ANDROID_HOME=/opt/android-sdk
export ANDROID_SDK_ROOT=/opt/android-sdk
if [ ! -x /opt/android-sdk/cmdline-tools/latest/bin/sdkmanager ]; then
  URL=$(pick_url     https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip     https://mirrors.cloud.tencent.com/AndroidSDK/commandlinetools-linux-11076708_latest.zip) || {
    echo "no reachable cmdline-tools mirror"
    exit 1
  }
  echo "  cmdline-tools from: $URL"
  mkdir -p /opt/android-sdk/cmdline-tools
  curl -fL --retry 3 --connect-timeout 15 -o /tmp/cmdline-tools.zip "$URL"
  rm -rf /tmp/cmdline-tools
  unzip -q -o /tmp/cmdline-tools.zip -d /tmp/cmdline-tools
  rm -rf /opt/android-sdk/cmdline-tools/latest
  mv /tmp/cmdline-tools/cmdline-tools /opt/android-sdk/cmdline-tools/latest
fi
SDKMANAGER=/opt/android-sdk/cmdline-tools/latest/bin/sdkmanager

echo "[4/5] licenses"
yes | "$SDKMANAGER" --sdk_root=/opt/android-sdk --licenses > /tmp/sdk-licenses.txt 2>&1 || true
tail -1 /tmp/sdk-licenses.txt || true

echo "[5/5] packages"
"$SDKMANAGER" --sdk_root=/opt/android-sdk --install "platform-tools" "platforms;android-35" "build-tools;35.0.0" > /tmp/sdk-packages.txt 2>&1 || {
  tail -20 /tmp/sdk-packages.txt
  exit 1
}
echo "DONE"
ls /opt/android-sdk
