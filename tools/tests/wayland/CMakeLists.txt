# Host build of third_party/wayland, libffi and the protocols' code, with a client/server round trip
# (test_wayland.py).
cmake_minimum_required(VERSION 3.22)
project(wayland_roundtrip C)

set(WAYLAND_CLIENT ON)
add_subdirectory(../../../third_party/libffi libffi)
add_subdirectory(../../../third_party/wayland wayland)
add_subdirectory(../../../third_party/wayland-protocols wayland-protocols)
add_subdirectory(../../../third_party/wlr-protocols wlr-protocols)
find_package(Threads REQUIRED)

add_executable(roundtrip roundtrip.c)
target_link_libraries(roundtrip wayland-server wayland-client Threads::Threads)

# Not used by the round trip yet: built so their code is checked.
add_custom_target(protocols ALL DEPENDS wayland-protocols wlr-protocols)
