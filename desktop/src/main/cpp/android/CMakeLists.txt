# libpagurus-desktop.so: the compositor with the Vulkan renderer, for the app.
find_program(GLSLC glslc HINTS ${ANDROID_NDK}/shader-tools/${ANDROID_HOST_TAG} REQUIRED)
set(SHADERS quad.vert quad.frag)
foreach(shader ${SHADERS})
    add_custom_command(
        OUTPUT ${CMAKE_CURRENT_BINARY_DIR}/${shader}.inc
        COMMAND ${GLSLC} -O -mfmt=c -o ${CMAKE_CURRENT_BINARY_DIR}/${shader}.inc ${CMAKE_CURRENT_SOURCE_DIR}/${shader}
        DEPENDS ${shader}
        VERBATIM)
    list(APPEND SHADER_OUTPUTS ${CMAKE_CURRENT_BINARY_DIR}/${shader}.inc)
endforeach()

add_library(pagurus-desktop SHARED jni.c vk_renderer.c ${SHADER_OUTPUTS})
target_include_directories(pagurus-desktop PRIVATE ${CMAKE_CURRENT_BINARY_DIR})
target_compile_options(pagurus-desktop PRIVATE -Wall -Wextra -Werror -Wno-unused-parameter -fvisibility=hidden)
target_link_libraries(pagurus-desktop PRIVATE compositor vulkan android log)
# Only the JNI methods are exported, not libwayland's or libffi's symbols.
target_link_options(pagurus-desktop PRIVATE -Wl,--exclude-libs,ALL -Wl,--gc-sections)
