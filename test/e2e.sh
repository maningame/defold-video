#!/usr/bin/env bash
# Everything that runs without a device: host tests of the core and of the Android side, the example built by the Defold build server for the
# web (headless Chromium: real videos from another origin) and for Linux (Xvfb: the stub), a Windows build (the stub
# compiles for the editor there) and an Android build.
#
#   test/e2e.sh
#
# Needs a JDK, clang, node, `npm install` here (playwright-core), a chrome-headless-shell in ~/.cache/ms-playwright, ffmpeg
# and Xvfb. BOB is bob.jar 1.14.2 (1.14.1 works too). Builds go to WORK; the build/ folder of the copy is wiped before
# each build, a stale one makes bob mix old and new engines.

set -eo pipefail
cd "$(dirname "$0")/.."

WORK=${WORK:-/var/tmp/video-test}
BOB=${BOB:-$HOME/.cache/defold-cli/bob/1.14.2/bob.jar}
BUILD_SERVER=${BUILD_SERVER:-https://build.defold.com}
mkdir -p "$WORK"

WORK=$WORK test/host.sh
WORK=$WORK test/android.sh

bundle() { # bundle <platform> <output> [extra bob args]
  local platform=$1 output=$2
  shift 2
  rm -rf "$WORK/src" "$output"
  rsync -a --exclude .git --exclude build --exclude .internal --exclude node_modules ./ "$WORK/src/"

  if ! (cd "$WORK/src" && java -jar "$BOB" --platform "$platform" --archive --build-server "$BUILD_SERVER" \
      --variant debug --bundle-output "$output" "$@" resolve build bundle > "$output.log" 2>&1); then
    grep -v '^ *[0-9]*% ' "$output.log" | tail -30
    exit 1
  fi
}

echo "== web build"
bundle wasm-web "$WORK/web"
BUNDLE=$(ls -d "$WORK"/web/*/ | head -1) node test/web/e2e.js

echo "== linux build"
bundle x86_64-linux "$WORK/linux"

LIBS=""
if ! ldconfig -p | grep -q 'libGLU.so.1 ' || ! ldconfig -p | grep -q 'libOpenGL.so.0 '; then
  mkdir -p "$WORK/libs" && (cd "$WORK/libs" && apt-get download -q libglu1-mesa libopengl0 > /dev/null &&
    for deb in *.deb; do dpkg-deb -x "$deb" root; done)
  LIBS="$WORK/libs/root/usr/lib/x86_64-linux-gnu"
fi

ENGINE=$(ls "$WORK"/linux/*/*.x86_64) LIBS=$LIBS test/desktop/stub.sh

echo "== windows build"
bundle x86_64-win32 "$WORK/windows"
ls "$WORK"/windows/*/*.exe > /dev/null
echo "  ok   the stub compiles for the editor on Windows"

echo "== android build"
bundle arm64-android "$WORK/android"
APK=$(ls "$WORK"/android/*/*.apk)
for class in VideoOverlay VideoCache VideoNetwork; do
  unzip -p "$APK" 'classes*.dex' | grep -aq "com/maningame/video/$class"
done
echo "  ok   the overlay classes are in the APK"

echo "all tests passed"
