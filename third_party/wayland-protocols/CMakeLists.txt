# The protocols' code in generated/ (made by tools/wayland-generate from src/), as a static library.
cmake_minimum_required(VERSION 3.22)
project(pagurus_wayland_protocols C)

file(GLOB _code CONFIGURE_DEPENDS generated/*.c)
add_library(wayland-protocols STATIC ${_code})
target_include_directories(wayland-protocols PUBLIC generated)
target_link_libraries(wayland-protocols PUBLIC wayland-private)
