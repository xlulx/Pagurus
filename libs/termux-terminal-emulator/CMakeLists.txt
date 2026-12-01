# Builds libtermux.so from Termux's termux.c (third_party/termux), which
# Termux builds with ndk-build.
cmake_minimum_required(VERSION 3.22.1)
project(termux C)

add_link_options(-Wl,-z,max-page-size=16384)

add_library(termux SHARED
    ${CMAKE_CURRENT_SOURCE_DIR}/../../third_party/termux/src/terminal-emulator/src/main/jni/termux.c)
