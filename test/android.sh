#!/usr/bin/env bash
# The Android side without a device: the real Java classes and the real JNI backend with the core on a JVM. Only the
# classes of Android itself are fakes (test/android/fakes): the test fires the callbacks of MediaPlayer, the surface and
# the network. The cache downloads from a real HTTP server. Needs a JDK and clang.
set -eo pipefail
cd "$(dirname "$0")/.."
OUT=${WORK:-/var/tmp/video-test}/android-host
CXX=${CXX:-clang++}
JAVA_INCLUDE=${JAVA_INCLUDE:-$(dirname "$(find -L "${JAVA_HOME:-/usr/lib/jvm}" -name jni.h -path '*include*' 2>/dev/null | sort | tail -1)")}
rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/tmp"

echo "== android classes on the host"
$CXX -std=c++11 -g -Wall -Wextra -Werror -shared -fPIC -DDM_PLATFORM_ANDROID -Itest/android/shim -I"$JAVA_INCLUDE" \
  -I"$JAVA_INCLUDE/linux" -o "$OUT/libvideo_test.so" test/android/engine.cpp video/src/core.cpp video/src/platform_android.cpp
javac -nowarn -Xlint:-options --release 8 -d "$OUT/classes" $(find test/android/fakes -name '*.java') test/android/*.java \
  video/src/java/com/maningame/video/*.java 2>&1 | grep -v '^Note' || true
java --enable-native-access=ALL-UNNAMED -Xcheck:jni -Djava.io.tmpdir="$OUT/tmp" -Djava.library.path="$OUT" -cp "$OUT/classes" HostTest
