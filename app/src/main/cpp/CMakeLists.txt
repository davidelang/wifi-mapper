cmake_minimum_required(VERSION 3.18.1)
project(walkengine C CXX)
set(CMAKE_CXX_STANDARD 17)

set(WALK_SRC ${CMAKE_CURRENT_SOURCE_DIR}/../../../../native/walkengine)

add_library(walkengine SHARED
    ${WALK_SRC}/walk_crc.c
    ${WALK_SRC}/walk_bag.c
    ${WALK_SRC}/walk_schema.c
    ${WALK_SRC}/walk_codec.c
    ${WALK_SRC}/walk_radio.c
    ${WALK_SRC}/wm_clock.c
    ${WALK_SRC}/walk_file.c
    ${WALK_SRC}/walk_pos.c
    ${WALK_SRC}/walk_anchor_pose.c
    ${WALK_SRC}/walk_stop.c
    ${WALK_SRC}/walk_diff.c
    ${WALK_SRC}/walk_rtcm.c
    ${WALK_SRC}/walk_filter.c
    ${WALK_SRC}/walk_fast.c
    ${WALK_SRC}/walk_place.cpp
    ${WALK_SRC}/walk_jni.c
)

target_include_directories(walkengine PRIVATE ${WALK_SRC})
target_compile_definitions(walkengine PRIVATE _FILE_OFFSET_BITS=64 _GNU_SOURCE _POSIX_C_SOURCE=200809L)
target_link_libraries(walkengine m)
