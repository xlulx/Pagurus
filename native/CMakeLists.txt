# Native code for Pagurus. Built by the :runtime module (runtime/build.gradle.kts).
#
# The fast path and the native hook will be built here too. proot itself is
# built by :runtime's buildProot task from third_party/droiddeck.
cmake_minimum_required(VERSION 3.22.1)
project(pagurus_native C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

add_compile_options(-Wall -Wextra -Werror)

# 16 KB page alignment: required on Android 15+ devices with 16 KB pages.
# NDK r28+ already defaults to it; it is set here so it stays explicit.
add_link_options(-Wl,-z,max-page-size=16384)

add_library(pagurus SHARED pagurus/native_info.c)
