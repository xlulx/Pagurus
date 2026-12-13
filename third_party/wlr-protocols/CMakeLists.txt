# The protocols' code in generated/ (made by tools/wayland-generate from src/), as a static library.
cmake_minimum_required(VERSION 3.22)
project(pagurus_wlr_protocols C)

file(GLOB _code CONFIGURE_DEPENDS generated/*.c)
add_library(wlr-protocols STATIC ${_code})
target_include_directories(wlr-protocols PUBLIC generated)
target_link_libraries(wlr-protocols PUBLIC wayland-private)
