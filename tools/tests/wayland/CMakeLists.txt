# Host build of third_party/wayland and third_party/libffi with a client/server round trip (test_wayland.py).
cmake_minimum_required(VERSION 3.22)
project(wayland_roundtrip C)

set(WAYLAND_CLIENT ON)
add_subdirectory(../../../third_party/libffi libffi)
add_subdirectory(../../../third_party/wayland wayland)
find_package(Threads REQUIRED)

add_executable(roundtrip roundtrip.c)
target_link_libraries(roundtrip wayland-server wayland-client Threads::Threads)
