# libwayland-server (and, for host tests, libwayland-client) from src/, built as meson.build does, as static
# libraries. The protocol code in generated/ comes from src/protocol/wayland.xml (tools/wayland-generate).
cmake_minimum_required(VERSION 3.22)
project(pagurus_wayland C)

option(WAYLAND_CLIENT "Also build libwayland-client" OFF)

set(WAYLAND_VERSION 1.26.0)
string(REPLACE "." ";" _parts ${WAYLAND_VERSION})
list(GET _parts 0 WAYLAND_VERSION_MAJOR)
list(GET _parts 1 WAYLAND_VERSION_MINOR)
list(GET _parts 2 WAYLAND_VERSION_MICRO)

set(_src ${CMAKE_CURRENT_SOURCE_DIR}/src/src)
set(_gen ${CMAKE_CURRENT_BINARY_DIR}/gen)

include(CheckIncludeFile)
include(CheckSymbolExists)
set(CMAKE_REQUIRED_DEFINITIONS -D_GNU_SOURCE)
check_include_file(sys/prctl.h HAVE_SYS_PRCTL_H)
check_include_file(sys/procctl.h HAVE_SYS_PROCCTL_H)
check_include_file(sys/ucred.h HAVE_SYS_UCRED_H)
check_symbol_exists(accept4 sys/socket.h HAVE_ACCEPT4)
check_symbol_exists(mkostemp stdlib.h HAVE_MKOSTEMP)
check_symbol_exists(posix_fallocate fcntl.h HAVE_POSIX_FALLOCATE)
check_symbol_exists(prctl sys/prctl.h HAVE_PRCTL)
check_symbol_exists(memfd_create sys/mman.h HAVE_MEMFD_CREATE)
check_symbol_exists(mremap sys/mman.h HAVE_MREMAP)
check_symbol_exists(strndup string.h HAVE_STRNDUP)
check_symbol_exists(gettid unistd.h HAVE_GETTID)
unset(CMAKE_REQUIRED_DEFINITIONS)

# connection.c and wayland-os.c include "../config.h": from gen/include that is gen/config.h.
configure_file(config/config.h.in ${_gen}/config.h)
configure_file(${_src}/wayland-version.h.in ${_gen}/include/wayland-version.h @ONLY)

set(_flags -D_POSIX_C_SOURCE=200809L -fvisibility=hidden -Wno-unused-parameter)
set(_includes ${_gen}/include ${_gen} ${_src} ${CMAKE_CURRENT_SOURCE_DIR}/generated)

# Shared by both libraries, like meson.build's wayland-private and wayland-util.
add_library(wayland-private STATIC
        ${_src}/wayland-util.c
        ${_src}/connection.c
        ${_src}/wayland-os.c
        generated/wayland-protocol.c)
target_compile_options(wayland-private PRIVATE ${_flags})
target_include_directories(wayland-private PUBLIC ${_includes})
target_link_libraries(wayland-private PUBLIC ffi m)

add_library(wayland-server STATIC
        ${_src}/wayland-server.c
        ${_src}/wayland-shm.c
        ${_src}/event-loop.c)
target_compile_options(wayland-server PRIVATE ${_flags})
target_link_libraries(wayland-server PUBLIC wayland-private)

if(WAYLAND_CLIENT)
    find_package(Threads REQUIRED)
    add_library(wayland-client STATIC ${_src}/wayland-client.c)
    target_compile_options(wayland-client PRIVATE ${_flags})
    target_link_libraries(wayland-client PUBLIC wayland-private Threads::Threads)
endif()
