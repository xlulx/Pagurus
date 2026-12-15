# The compositor, without a renderer: the app adds the Vulkan one, tests a stub.
add_library(compositor STATIC compositor.c surface.c seat.c clipboard.c input.c)
target_include_directories(compositor PUBLIC ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(compositor PRIVATE -Wall -Wextra -Werror -Wno-unused-parameter -fvisibility=hidden)
target_link_libraries(compositor PUBLIC wayland-server wayland-protocols)
