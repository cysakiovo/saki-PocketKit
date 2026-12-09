#!/bin/bash
# 纯 JVM 单测：不依赖 Android SDK / gradle，用本机 kotlinc-embeddable 编纯逻辑源码 + 测试，跑 JUnitCore。
# 用法：tools/jvm-tests.sh   （必须在仓库根执行）
set -u
LIB=${KT_LIB:-/opt/gradle/gradle-8.9/lib}
REPO=$(cd "$(dirname "$0")/.." && pwd)
OUT=/tmp/pocketkit-jvm
STUB=$OUT/stub
rm -rf $OUT && mkdir -p $STUB
cd $REPO || exit 1
python3 tools/gen_r_stub.py > $OUT/stub/R.kt || exit 1
COMPILER_CP=$LIB/kotlin-compiler-embeddable-1.9.23.jar:$LIB/kotlin-stdlib-1.9.23.jar:$LIB/trove4j-1.0.20200330.jar:$LIB/annotations-24.0.1.jar:$LIB/kotlin-reflect-1.9.23.jar:$LIB/kotlin-script-runtime-1.9.23.jar:$LIB/kotlin-daemon-embeddable-1.9.23.jar
RUN_CP=$LIB/kotlin-stdlib-1.9.23.jar:$LIB/junit-4.13.2.jar:$LIB/hamcrest-core-1.3.jar
MAIN=app/src/main/java/com/saki/videocut
TEST=app/src/test/java/com/saki/videocut
java -cp "$COMPILER_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -nowarn -classpath "$RUN_CP" -d $OUT/classes \
  $OUT/stub/R.kt \
  $MAIN/splash/SplashTimeline.kt $MAIN/splash/SplashLinePicker.kt \
  $MAIN/egg/EggScene.kt $MAIN/egg/EggLines.kt \
  $MAIN/photo/core/BatchRename.kt $MAIN/photo/core/OverlayMath.kt $MAIN/photo/core/ExifGeometry.kt $MAIN/photo/model/OverlayPreset.kt \
  $TEST/splash/SplashTimelineTest.kt $TEST/splash/SplashLinePickerTest.kt \
  $TEST/egg/EggLinesTest.kt \
  $TEST/photo/core/BatchRenameTest.kt $TEST/photo/core/OverlayMathTest.kt $TEST/photo/core/ExifGeometryTest.kt
echo "COMPILE_EXIT=$?"
java -cp "$OUT/classes:$RUN_CP" org.junit.runner.JUnitCore \
  com.saki.videocut.splash.SplashTimelineTest com.saki.videocut.splash.SplashLinePickerTest \
  com.saki.videocut.egg.EggLinesTest \
  com.saki.videocut.photo.core.BatchRenameTest com.saki.videocut.photo.core.OverlayMathTest com.saki.videocut.photo.core.ExifGeometryTest
echo "TEST_EXIT=$?"