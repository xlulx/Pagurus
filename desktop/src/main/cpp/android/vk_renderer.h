// SPDX-License-Identifier: GPL-3.0-or-later
// The compositor's renderer on Android: Vulkan, drawing into the window set with vk_renderer_set_window.
#pragma once

#include <android/native_window.h>

#include "renderer.h"

/* NULL when Vulkan cannot start. Lives as long as the process. */
const struct comp_renderer *vk_renderer_create(void (*log)(const char *message));
/* From any thread. NULL: the window is going away; returns once it is no longer used. */
void vk_renderer_set_window(ANativeWindow *window);
/* From any thread: the window's size in pixels, as Android gave it (surfaceChanged). */
void vk_renderer_set_size(int width, int height);
