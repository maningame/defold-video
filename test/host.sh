#!/usr/bin/env bash
# Host tests of the core: plain build, then AddressSanitizer + UndefinedBehaviorSanitizer.
set -eo pipefail
cd "$(dirname "$0")/.."
OUT=${WORK:-/var/tmp/video-test}/host
mkdir -p "$OUT"
SRC="test/host/core_test.cpp video/src/core.cpp"
CXX=${CXX:-clang++}

echo "== host"
$CXX -std=c++11 -O1 -Wall -Wextra -Werror -o "$OUT/core_test" $SRC
"$OUT/core_test"

echo "== host asan+ubsan"
$CXX -std=c++11 -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=all -o "$OUT/core_test_san" $SRC
"$OUT/core_test_san"
