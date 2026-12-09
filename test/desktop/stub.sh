#!/usr/bin/env bash
# Desktop end-to-end: the Linux build of the example under Xvfb with [video] stub on. The example plays on start
# (--config=example.autoplay=1); the stub must report the start and, three seconds later, the end.
#
#   ENGINE=<path to the .x86_64> [LIBS=<dir with libGLU and libOpenGL>] test/desktop/stub.sh
set -eo pipefail

DISPLAY_NUMBER=${TEST_DISPLAY:-:97}
LOG=$(mktemp /tmp/video-stub.XXXXXX)
trap 'kill $ENGINE_PID $XVFB_PID 2>/dev/null || true; rm -f "$LOG"' EXIT

Xvfb "$DISPLAY_NUMBER" -screen 0 1280x800x24 -nolisten tcp > /dev/null 2>&1 &
XVFB_PID=$!
sleep 1

export DISPLAY=$DISPLAY_NUMBER
if [ -n "$LIBS" ]; then export LD_LIBRARY_PATH=$LIBS${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}; fi

(cd "$(dirname "$ENGINE")" && exec "$ENGINE" --graphics-adapter=opengl --config=example.autoplay=1) > "$LOG" 2>&1 &
ENGINE_PID=$!
sleep 9

failed=0
check() { # check <title> <pattern>
  if grep -q -- "$2" "$LOG"; then echo "  ok   $1"; else echo "FAIL   $1"; failed=1; fi
}

check "stub mode" "video_example: mode stub"
check "play" "video_example: play sample.mp4"
check "started without a picture" "video_example: started 0x0 3.0"
check "ended after the duration" "video_example: ended 3.0"
check "muted state reported" "video_example: muted false"

if [ $failed -ne 0 ]; then
  echo "-- engine log"
  grep -v "^$" "$LOG" | tail -30
  exit 1
fi
