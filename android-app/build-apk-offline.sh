#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
SDK_DIR="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="$SDK_DIR/build-tools/35.0.0"
ANDROID_JAR="$SDK_DIR/platforms/android-35/android.jar"
GRADLE_LIB="/usr/share/gradle/lib"
KOTLIN_STDLIB="$GRADLE_LIB/kotlin-stdlib-1.9.22.jar"

APP_DIR="$SCRIPT_DIR/app"
ASSETS_STUDIO="$APP_DIR/src/main/assets/studio"
WORK_DIR="$SCRIPT_DIR/build/apk-work"
OUT_APK_DIR="$APP_DIR/build/outputs/apk/debug"

echo "[1/7] Syncing web-studio assets into Android APK assets/studio/..."
rm -rf "$ASSETS_STUDIO"
mkdir -p "$ASSETS_STUDIO"
cp "$REPO_ROOT/web-studio/index.html" "$ASSETS_STUDIO/"
cp -R "$REPO_ROOT/web-studio/styles" "$ASSETS_STUDIO/styles"
cp -R "$REPO_ROOT/web-studio/js" "$ASSETS_STUDIO/js"

rm -rf "$WORK_DIR" "$OUT_APK_DIR"
mkdir -p "$WORK_DIR/res-compiled" "$WORK_DIR/gen" "$WORK_DIR/classes" "$WORK_DIR/dex" "$OUT_APK_DIR"

echo "[2/7] Compiling Android resources with aapt2..."
"$BUILD_TOOLS/aapt2" compile --dir "$APP_DIR/src/main/res" -o "$WORK_DIR/res-compiled/res.zip"

echo "[3/7] Linking manifest, resources, and bundled studio assets..."
"$BUILD_TOOLS/aapt2" link \
  -I "$ANDROID_JAR" \
  --manifest "$APP_DIR/src/main/AndroidManifest.xml" \
  -A "$APP_DIR/src/main/assets" \
  --java "$WORK_DIR/gen" \
  --min-sdk-version 29 \
  --target-sdk-version 35 \
  --version-code 3 \
  --version-name "1.1.1" \
  -o "$WORK_DIR/base.apk" \
  "$WORK_DIR/res-compiled/res.zip"

echo "[4/7] Compiling Kotlin & generated R.java..."
MAIN_KT=$(find "$APP_DIR/src/main/java" -name "*.kt" | sort)
GEN_JAVA=$(find "$WORK_DIR/gen" -name "*.java" | sort)
javac -source 17 -target 17 -classpath "$ANDROID_JAR" -d "$WORK_DIR/classes" $GEN_JAVA
java -cp "$GRADLE_LIB/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect \
  -jvm-target 17 \
  -classpath "$ANDROID_JAR:$KOTLIN_STDLIB:$WORK_DIR/classes" \
  -d "$WORK_DIR/classes" \
  $MAIN_KT

echo "[5/7] Converting bytecode + kotlin-stdlib to Dalvik DEX with d8..."
CLASS_FILES=$(find "$WORK_DIR/classes" -name "*.class" | sort)
"$BUILD_TOOLS/d8" \
  --min-api 29 \
  --lib "$ANDROID_JAR" \
  --output "$WORK_DIR/dex" \
  $CLASS_FILES \
  "$KOTLIN_STDLIB"

echo "[6/7] Packaging classes.dex into APK and running zipalign..."
cp "$WORK_DIR/base.apk" "$WORK_DIR/unsigned.apk"
(cd "$WORK_DIR/dex" && python3 -c "
import zipfile, glob
with zipfile.ZipFile('$WORK_DIR/unsigned.apk', 'a', zipfile.ZIP_DEFLATED) as zf:
    for f in sorted(glob.glob('classes*.dex')):
        zf.write(f, f)
")
"$BUILD_TOOLS/zipalign" -f -p 4 "$WORK_DIR/unsigned.apk" "$WORK_DIR/aligned.apk"

echo "[7/7] Signing APK with persistent debug key (v2+v3) and verifying signature..."
KEYSTORE_DIR="$SCRIPT_DIR/.keystore"
mkdir -p "$KEYSTORE_DIR"
KEYSTORE="$KEYSTORE_DIR/kalip3d-debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" \
    -storepass android -keypass android \
    -alias androiddebugkey \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Kalip3D Debug,O=Kalip3D,C=TR" >/dev/null 2>&1
fi

FINAL_APK="$OUT_APK_DIR/kalip3d-debug.apk"
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --ks-key-alias androiddebugkey \
  --min-sdk-version 24 \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$FINAL_APK" \
  "$WORK_DIR/aligned.apk"

"$BUILD_TOOLS/apksigner" verify --min-sdk-version 24 --verbose "$FINAL_APK"
ls -lh "$FINAL_APK"
echo "APK build succeeded: $FINAL_APK"
