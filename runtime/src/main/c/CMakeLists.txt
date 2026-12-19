# Pagurus' own native code. proot and the fast path are built by
# runtime/build.gradle.kts from third_party/droiddeck.
cmake_minimum_required(VERSION 3.22.1)
project(pagurus_native C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

add_compile_options(-Wall -Wextra -Werror)

# 16 KB page alignment: required on Android 15+ devices with 16 KB pages.
# NDK r28+ already defaults to it; it is set here so it stays explicit.
add_link_options(-Wl,-z,max-page-size=16384)

add_library(pagurus SHARED native_info.c file_identity.c)
