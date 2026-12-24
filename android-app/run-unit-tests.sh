#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_JAR="${ANDROID_HOME:-/opt/android-sdk}/platforms/android-35/android.jar"
GRADLE_LIB="/usr/share/gradle/lib"
KOTLIN_COMPILER="$GRADLE_LIB/kotlin-compiler-embeddable-1.9.22.jar"
KOTLIN_STDLIB="$GRADLE_LIB/kotlin-stdlib-1.9.22.jar"
JUNIT_JAR="$GRADLE_LIB/junit-4.13.2.jar"
HAMCREST_JAR="$(ls "$GRADLE_LIB"/hamcrest*.jar 2>/dev/null | head -n 1 || true)"

KOTLIN_COMPILER_CP="$GRADLE_LIB/*"
OUT_DIR="$SCRIPT_DIR/build/offline-test"
rm -rf "$OUT_DIR"
mkdir -p "$OUT_DIR/main-classes" "$OUT_DIR/test-classes"

echo "[1/3] Compiling Android Kotlin main sources against android-35..."
MAIN_SOURCES=$(find "$SCRIPT_DIR/app/src/main/java" -name "*.kt" | sort)
java -cp "$KOTLIN_COMPILER_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect \
  -jvm-target 17 \
  -classpath "$ANDROID_JAR:$KOTLIN_STDLIB" \
  -d "$OUT_DIR/main-classes" \
  $MAIN_SOURCES

echo "[2/3] Compiling JUnit 4 Kotlin test sources..."
TEST_SOURCES=$(find "$SCRIPT_DIR/app/src/test/java" -name "*.kt" | sort)
TEST_CP="$OUT_DIR/main-classes:$ANDROID_JAR:$KOTLIN_STDLIB:$JUNIT_JAR${HAMCREST_JAR:+:$HAMCREST_JAR}"
java -cp "$KOTLIN_COMPILER_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect \
  -jvm-target 17 \
  -classpath "$TEST_CP" \
  -d "$OUT_DIR/test-classes" \
  $TEST_SOURCES

echo "[3/3] Running JUnit 4 test suite..."
java -cp "$OUT_DIR/test-classes:$TEST_CP" org.junit.runner.JUnitCore \
  com.kalip3d.scanner.DeviceSensorRouterTest \
  com.kalip3d.scanner.DepthFrameProcessorTest \
  com.kalip3d.scanner.StereoDepthEstimatorTest \
  com.kalip3d.scanner.ReconstructionPipelineTest \
  com.kalip3d.scanner.MeshExportersTest \
  com.kalip3d.scanner.VisualInertialDepthEstimatorTest
