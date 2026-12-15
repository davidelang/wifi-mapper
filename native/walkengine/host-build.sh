#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname "$0")/../.." && pwd)
OUT="$ROOT/app/build/walkengine"
mkdir -p "$OUT"
cd "$ROOT/native/walkengine"
gcc -std=c11 -Wall -Wextra -O2 -fPIC -c -D_FILE_OFFSET_BITS=64 -D_DEFAULT_SOURCE \
    -I/usr/lib/jvm/java-17-openjdk-amd64/include \
    -I/usr/lib/jvm/java-17-openjdk-amd64/include/linux \
    wm_clock.c walk_bag.c walk_schema.c walk_codec.c walk_radio.c walk_file.c walk_pos.c walk_stop.c walk_tri.c walk_anchor_pose.c walk_diff.c walk_rtcm.c walk_filter.c walk_fast.c walk_jni.c
g++ -std=c++17 -Wall -Wextra -O2 -fPIC -c -D_FILE_OFFSET_BITS=64 walk_place.cpp
g++ -shared -o "$OUT/libwalkengine.so" \
    wm_clock.o walk_bag.o walk_schema.o walk_codec.o walk_radio.o walk_file.o walk_pos.o walk_stop.o walk_tri.o walk_anchor_pose.o walk_diff.o walk_rtcm.o walk_filter.o walk_fast.o walk_jni.o walk_place.o \
    -pthread -lm
rm -f wm_clock.o walk_bag.o walk_schema.o walk_codec.o walk_radio.o walk_file.o walk_pos.o walk_stop.o walk_tri.o walk_anchor_pose.o walk_diff.o walk_rtcm.o walk_filter.o walk_fast.o walk_jni.o walk_place.o
gcc -std=c11 -Wall -Wextra -O2 -o "$OUT/walk_host" \
    -D_FILE_OFFSET_BITS=64 -D_DEFAULT_SOURCE \
    walk_host.c wm_clock.c walk_bag.c walk_schema.c walk_codec.c walk_radio.c walk_file.c walk_pos.c walk_stop.c walk_tri.c walk_anchor_pose.c walk_diff.c walk_rtcm.c walk_filter.c \
    -pthread -lm
gcc -std=c11 -Wall -Wextra -O2 -o "$OUT/walk_dump" \
    -D_FILE_OFFSET_BITS=64 -D_DEFAULT_SOURCE \
    walk_tool.c wm_clock.c walk_bag.c walk_schema.c walk_codec.c walk_radio.c walk_file.c walk_pos.c walk_stop.c walk_diff.c walk_rtcm.c walk_filter.c \
    -pthread -lm
gcc -std=c11 -Wall -Wextra -O2 -o "$OUT/walk_tri_test" \
    -D_FILE_OFFSET_BITS=64 -D_DEFAULT_SOURCE \
    walk_tri_test.c wm_clock.c walk_bag.c walk_schema.c walk_codec.c walk_radio.c walk_file.c walk_pos.c walk_stop.c walk_tri.c walk_anchor_pose.c \
    -pthread -lm
"$OUT/walk_host" "$OUT"
"$OUT/walk_tri_test" "$OUT"
