# The desktop's native code: the compositor, and libwayland-server, libffi and the protocols' code from
# third_party.
cmake_minimum_required(VERSION 3.22.1)
project(pagurus_desktop C)

# 16 KB page alignment: required on Android 15+ devices with 16 KB pages.
add_link_options(-Wl,-z,max-page-size=16384)

add_subdirectory(../../../../third_party/libffi libffi)
add_subdirectory(../../../../third_party/wayland wayland)
add_subdirectory(../../../../third_party/wayland-protocols wayland-protocols)
add_subdirectory(../../../../third_party/wlr-protocols wlr-protocols)
add_subdirectory(compositor)
add_subdirectory(android)
