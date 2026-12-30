#!/usr/bin/env bash
# ساخت APK اپ موبایل ADOVE بدون Gradle (aapt2 + javac + d8 + apksigner).
# پیش‌نیاز: JAVA_HOME (JDK 17) و ANDROID_HOME (Android SDK با platforms;android-34 و build-tools;34.0.0)
# اگر کتابخانه‌های sherpa-onnx و commons-compress نبودند، خودکار دانلود می‌شوند.
set -euo pipefail

MOBILE_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEPS="$MOBILE_DIR/.deps"
BUILD="$MOBILE_DIR/.build"
DIST="$MOBILE_DIR/dist"
VERSION="4.1.6-mobile"

: "${JAVA_HOME:?JAVA_HOME را روی مسیر JDK 17 بگذارید}"
: "${ANDROID_HOME:?ANDROID_HOME را روی مسیر Android SDK بگذارید}"
export PATH="$JAVA_HOME/bin:$PATH"
SDK="$ANDROID_HOME"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
JAVAC="$JAVA_HOME/bin/javac"
KEYTOOL="$JAVA_HOME/bin/keytool"
JAVA_BIN="$JAVA_HOME/bin/java"

mkdir -p "$DEPS" "$BUILD" "$DIST"

SHERPA_VER="1.13.8"
SHERPA_URL="https://github.com/k2-fsa/sherpa-onnx/releases/download/v${SHERPA_VER}/sherpa-onnx-${SHERPA_VER}.aar"
KOTLIN_URL="https://repo1.maven.org/maven2/org/jetbrains/kotlin/kotlin-stdlib/2.0.21/kotlin-stdlib-2.0.21.jar"
CC_URL="https://repo1.maven.org/maven2/org/apache/commons/commons-compress/1.27.1/commons-compress-1.27.1.jar"
CIO_URL="https://repo1.maven.org/maven2/commons-io/commons-io/2.16.1/commons-io-2.16.1.jar"
CL_URL="https://repo1.maven.org/maven2/org/apache/commons/commons-lang3/3.16.0/commons-lang3-3.16.0.jar"

fetch() { # url dest
  if [ ! -s "$2" ]; then
    echo ">> دانلود $1"
    curl -sSL --retry 3 -o "$2.part" "$1" && mv "$2.part" "$2" || { rm -f "$2.part"; echo "دانلود ناموفق: $1"; exit 1; }
  fi
}

fetch "$SHERPA_URL" "$DEPS/sherpa-onnx.aar"
fetch "$KOTLIN_URL" "$DEPS/kotlin-stdlib.jar"
fetch "$CC_URL" "$DEPS/commons-compress.jar"
fetch "$CIO_URL" "$DEPS/commons-io.jar"

# استخراج کلاس‌ها و کتابخانه‌های بومی sherpa-onnx
rm -rf "$DEPS/sherpa" && mkdir -p "$DEPS/sherpa"
unzip -q -o "$DEPS/sherpa-onnx.aar" classes.jar -d "$DEPS/sherpa"
mkdir -p "$BUILD/libs/arm64-v8a" "$BUILD/libs/armeabi-v7a"
for abi in arm64-v8a armeabi-v7a; do
  unzip -q -o "$DEPS/sherpa-onnx.aar" "jni/$abi/*" -d "$DEPS/sherpa"
  cp -f "$DEPS/sherpa/jni/$abi/"*.so "$BUILD/libs/$abi/"
done

# ۱) کامپایل منابع
echo ">> aapt2 compile"
rm -rf "$BUILD/res_flat" "$BUILD/gen" && mkdir -p "$BUILD/res_flat" "$BUILD/gen"
"$BT/aapt2" compile --dir "$MOBILE_DIR/res" -o "$BUILD/res_flat/res.zip"

echo ">> aapt2 link"
"$BT/aapt2" link -o "$BUILD/base.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$MOBILE_DIR/AndroidManifest.xml" \
  -R "$BUILD/res_flat/res.zip" \
  --auto-add-overlay \
  --java "$BUILD/gen" \
  -A "$MOBILE_DIR/assets" \
  --min-sdk-version 26 --target-sdk-version 34 \
  --version-code 8 --version-name "$VERSION" \
  --no-version-vectors

# ۲) کامپایل جاوا
echo ">> javac"
rm -rf "$BUILD/classes" && mkdir -p "$BUILD/classes"
# نسخه‌ای از android.jar که سازنده دو کلاس نتیجه چاپ در آن عمومی شده (فقط برای کامپایل)
COMPILE_JAR="$BUILD/android-compile.jar"
if [ ! -s "$COMPILE_JAR" ]; then
  python3 "$MOBILE_DIR/tools/patch_android_jar.py" "$ANDROID_JAR" "$COMPILE_JAR"
fi
CP="$COMPILE_JAR:$DEPS/sherpa/classes.jar:$DEPS/kotlin-stdlib.jar:$DEPS/commons-compress.jar:$DEPS/commons-io.jar"
find "$MOBILE_DIR/src" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
# بدون -bootclasspath: java.* از JDK17 گرفته می‌شود (برای LambdaMetafactory) و کلاس‌های اندروید از android.jar.
"$JAVAC" -nowarn -encoding UTF-8 -source 8 -target 8 \
  -classpath "$CP" -d "$BUILD/classes" @"$BUILD/sources.txt" 2>&1 | grep -vE "bootstrap class path|source value 8|target value 8|deprecat" || true
if [ ! -f "$BUILD/classes/ir/mravlm/adove/MainActivity.class" ]; then echo "کامپایل جاوا ناموفق بود"; exit 1; fi

# ۳) تبدیل به dex
echo ">> d8"
rm -rf "$BUILD/dex" && mkdir -p "$BUILD/dex"
"$JAVA_HOME/bin/jar" cf "$BUILD/app.jar" -C "$BUILD/classes" .
"$BT/d8" --release --min-api 26 --lib "$ANDROID_JAR" --output "$BUILD/dex" \
  "$BUILD/app.jar" "$DEPS/sherpa/classes.jar" "$DEPS/kotlin-stdlib.jar" "$DEPS/commons-compress.jar" \
  "$DEPS/commons-io.jar"

# ۴) بسته‌بندی APK
echo ">> package"
cp -f "$BUILD/base.apk" "$BUILD/unsigned.apk"
( cd "$BUILD/dex" && zip -q -X "$BUILD/unsigned.apk" classes*.dex )
# کتابخانه‌های بومی باید دقیقاً زیر lib/<abi>/ باشند
rm -rf "$BUILD/libstage" && mkdir -p "$BUILD/libstage/lib"
cp -r "$BUILD/libs/arm64-v8a" "$BUILD/libs/armeabi-v7a" "$BUILD/libstage/lib/"
( cd "$BUILD/libstage" && zip -q -r -X "$BUILD/unsigned.apk" lib )
unzip -l "$BUILD/unsigned.apk" | grep -q "lib/arm64-v8a/libsherpa-onnx-jni.so" || { echo "کتابخانه بومی در APK نیست"; exit 1; }

# ۵) zipalign و امضا
echo ">> zipalign + sign"
KS="$MOBILE_DIR/keystore/adove-debug.jks"
mkdir -p "$(dirname "$KS")"
if [ ! -s "$KS" ]; then
  "$KEYTOOL" -genkeypair -v -keystore "$KS" -storepass adove123 -keypass adove123 \
    -alias adove -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=ADOVE Mobile, OU=ADOVE, O=MRAVLM, L=Tehran, C=IR" >/dev/null 2>&1
fi
"$BT/zipalign" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
OUT="$DIST/ADOVE-Mobile-${VERSION}.apk"
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:adove123 --key-pass pass:adove123 \
  --ks-key-alias adove --out "$OUT" "$BUILD/aligned.apk"
"$BT/apksigner" verify --verbose "$OUT" | head -5
echo "APK ساخته شد: $OUT"
ls -lh "$OUT"
