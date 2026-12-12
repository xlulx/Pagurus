# Host build of the desktop compositor with a stub renderer and a client that checks it (test_compositor.py).
cmake_minimum_required(VERSION 3.22)
project(compositor_test C)

set(WAYLAND_CLIENT ON)
add_subdirectory(../../../third_party/libffi libffi)
add_subdirectory(../../../third_party/wayland wayland)
add_subdirectory(../../../third_party/wayland-protocols wayland-protocols)
add_subdirectory(../../../desktop/src/main/cpp/compositor compositor)
find_package(Threads REQUIRED)

add_executable(compositor_test compositor_test.c)
target_compile_options(compositor_test PRIVATE -Wall -Wextra -Werror -Wno-unused-parameter
        -Wno-missing-field-initializers)
target_link_libraries(compositor_test compositor wayland-client Threads::Threads)

add_executable(compositor_serve compositor_serve.c)
target_compile_options(compositor_serve PRIVATE -Wall -Wextra -Werror -Wno-unused-parameter
        -Wno-missing-field-initializers)
target_link_libraries(compositor_serve compositor Threads::Threads)
