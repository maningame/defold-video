#!/usr/bin/env bash
# The Android side on a connected device or an emulator: the real MediaPlayer, window, surface and network with the real
# core, backend and Java classes of the extension, in a small app without the engine. Works from Android 5.0.
#
#   [SERIAL=emulator-5554] [PORT=8850] test/device.sh [scenario ...]
#
# Needs adb, the Android SDK (platform, build-tools), an NDK, node and ffmpeg.
set -eo pipefail
cd "$(dirname "$0")/.."

SDK=${ANDROID_SDK:-$HOME/Android/Sdk}
TOOLS=$(ls -d "$SDK"/build-tools/* | sort -V | tail -1)
PLATFORM=$(ls -d "$SDK"/platforms/android-*/ | sort -V | tail -1)android.jar
NDK=${ANDROID_NDK:-$(ls -d "$SDK"/ndk/* | sort -V | tail -1)}
export SERIAL=${SERIAL:-$(adb devices | awk '$2 == "device" { print $1; exit }')}
[ -n "$SERIAL" ] || { echo "no device"; exit 1; }
ABI=$(adb -s "$SERIAL" shell getprop ro.product.cpu.abi | tr -d '\r')
OUT=${WORK:-/var/tmp/video-test}/device-$SERIAL

case $ABI in
  arm64-v8a) TARGET=aarch64-linux-android21 ;;
  armeabi-v7a) TARGET=armv7a-linux-androideabi21 ;;
  x86_64) TARGET=x86_64-linux-android21 ;;
  *) echo "unknown abi $ABI"; exit 1 ;;
esac

rm -rf "$OUT" && mkdir -p "$OUT/java/com/maningame/video/test" "$OUT/classes" "$OUT/lib/$ABI"

# The app has a package, the host tests do not
(echo "package com.maningame.video.test;"; cat test/android/Engine.java) > "$OUT/java/com/maningame/video/test/Engine.java"
sed 's/Java_Engine_/Java_com_maningame_video_test_Engine_/; s#\.\./\.\./video#video#; s#"shim/#"#' test/android/engine.cpp > "$OUT/engine.cpp"

"$NDK"/toolchains/llvm/prebuilt/linux-x86_64/bin/clang++ --target=$TARGET -std=c++11 -O1 -shared -fPIC -static-libstdc++ \
  -DDM_PLATFORM_ANDROID -I. -Itest/android/shim -o "$OUT/lib/$ABI/libvideo_test.so" "$OUT/engine.cpp" video/src/core.cpp \
  video/src/platform_android.cpp
javac -nowarn -Xlint:-options -source 8 -target 8 -bootclasspath "$PLATFORM" -d "$OUT/classes" \
  test/android/app/MainActivity.java "$OUT"/java/com/maningame/video/test/Engine.java \
  video/src/java/com/maningame/video/*.java 2>&1 | grep -v '^Note' || true
"$TOOLS/d8" --min-api 21 --lib "$PLATFORM" --output "$OUT" $(find "$OUT/classes" -name '*.class')
"$TOOLS/aapt2" link --manifest test/android/app/AndroidManifest.xml -I "$PLATFORM" -o "$OUT/raw.apk"
(cd "$OUT" && zip -q raw.apk classes.dex "lib/$ABI/libvideo_test.so")
"$TOOLS/zipalign" -f 4 "$OUT/raw.apk" "$OUT/test.apk"
# One key for every run: the app is installed over the last one
KEY=$(dirname "$OUT")/device-key.jks
[ -f "$KEY" ] || keytool -genkeypair -keystore "$KEY" -storepass android -keypass android -alias test -dname CN=test -keyalg RSA \
  -validity 1000 2> /dev/null
JAVA_TOOL_OPTIONS=--enable-native-access=ALL-UNNAMED "$TOOLS/apksigner" sign --ks "$KEY" --ks-pass pass:android "$OUT/test.apk" 2> /dev/null
adb -s "$SERIAL" install -r -t "$OUT/test.apk" > /dev/null

OUT=$OUT node test/device.js "$@"
