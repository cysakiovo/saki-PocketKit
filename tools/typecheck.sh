#!/usr/bin/env bash
# 纯 JVM 快速类型检查：只编 model/ + extract/ + bili/ + media/HlsDownloader.kt（这些不碰 Android API）。
# 不动 gradle build 目录，多个代理可同时跑。用法：bash tools/typecheck.sh [输出目录]
set -uo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$ROOT/app/src/main/java/com/saki/videocut"
LIBS="${KTLIBS:-/tmp/ktlibs}"
GL="${GRADLE_HOME:-/opt/gradle/gradle-8.9}/lib"
STDLIB="$GL/kotlin-stdlib-1.9.23.jar"
COMPILER="$GL/kotlin-compiler-embeddable-1.9.23.jar"
RUNCP="$COMPILER:$STDLIB:$GL/trove4j-1.0.20200330.jar:$GL/kotlin-daemon-embeddable-1.9.23.jar:$GL/kotlin-script-runtime-1.9.23.jar:$GL/kotlin-reflect-1.9.23.jar:$GL/annotations-24.0.1.jar"
ANDROID_JAR="${ANDROID_JAR:-/opt/android-sdk/platforms/android-35/android.jar}"
CP="$LIBS/okhttp-4.12.0.jar:$LIBS/okio-jvm-3.6.0.jar:$LIBS/gson-2.11.0.jar:$LIBS/kotlinx-coroutines-core-jvm-1.8.1.jar:$STDLIB:$ANDROID_JAR"
OUT="${1:-/tmp/typecheck-out-$$}"
rm -rf "$OUT"
# 现在连 WebView*.kt 一起编（classpath 带 android.jar），覆盖更全
mapfile -t FILES < <(find "$SRC/model" "$SRC/extract" "$SRC/bili" -name '*.kt' | sort; echo "$SRC/media/HlsDownloader.kt")
java -cp "$RUNCP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -nowarn -jvm-target 17 -classpath "$CP" -d "$OUT" \
  "${FILES[@]}" 2>&1 \
  | grep -E "error:|Exception" | head -80
code=${PIPESTATUS[0]}
if [ "$code" = "0" ]; then echo "TYPECHECK OK"; else echo "TYPECHECK FAILED ($code)"; fi
exit $code
