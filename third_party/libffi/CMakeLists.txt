# libffi from src/ for libwayland, as a static library: aarch64 (Android) and x86_64 (host tests). config/ holds
# what configure would find; ffi.h is made from src/include/ffi.h.in.
cmake_minimum_required(VERSION 3.22)
project(pagurus_libffi C ASM)

set(FFI_VERSION 3.8.3)
set(FFI_VERSION_NUMBER 30803)
set(_src ${CMAKE_CURRENT_SOURCE_DIR}/src)

if(CMAKE_SYSTEM_PROCESSOR MATCHES "^(aarch64|arm64)$")
    set(_target AARCH64)
    set(_arch aarch64)
    set(_arch_sources ${_src}/src/aarch64/ffi.c ${_src}/src/aarch64/sysv.S)
elseif(CMAKE_SYSTEM_PROCESSOR MATCHES "^(x86_64|AMD64)$")
    set(_target X86_64)
    set(_arch x86)
    set(_arch_sources ${_src}/src/x86/ffi64.c ${_src}/src/x86/unix64.S ${_src}/src/x86/ffiw64.c
            ${_src}/src/x86/win64.S)
else()
    message(FATAL_ERROR "libffi: unsupported processor ${CMAKE_SYSTEM_PROCESSOR}")
endif()

set(VERSION ${FFI_VERSION})
set(TARGET ${_target})
set(HAVE_LONG_DOUBLE 1)
set(FFI_EXEC_TRAMPOLINE_TABLE 0)
set(FFI_VERSION_STRING ${FFI_VERSION})
configure_file(${_src}/include/ffi.h.in ${CMAKE_CURRENT_BINARY_DIR}/include/ffi.h @ONLY)

add_library(ffi STATIC
        ${_src}/src/prep_cif.c
        ${_src}/src/types.c
        ${_src}/src/raw_api.c
        ${_src}/src/java_raw_api.c
        ${_src}/src/closures.c
        ${_src}/src/tramp.c
        ${_src}/src/debug.c
        ${_arch_sources})
target_include_directories(ffi
        PUBLIC ${CMAKE_CURRENT_BINARY_DIR}/include ${_src}/src/${_arch}
        PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/config ${_src}/include)
target_compile_definitions(ffi PRIVATE _GNU_SOURCE)
target_compile_options(ffi PRIVATE -fvisibility=hidden -Wno-deprecated-declarations)
set_target_properties(ffi PROPERTIES POSITION_INDEPENDENT_CODE ON)
