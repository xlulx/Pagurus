// SPDX-License-Identifier: GPL-3.0-or-later
// What the compositor needs from a renderer. All calls come from the compositor thread.
#pragma once

#include <stdint.h>

struct comp_texture;

struct comp_draw_item {
    struct comp_texture *texture;
    /* Where, in output pixels. */
    int x, y, width, height;
    /* Which part of the texture, in its pixels. */
    float src_x, src_y, src_width, src_height;
};

struct comp_renderer {
    void *data;
    /* Copies pixels into *texture, making a new one when *texture is NULL or has another size. format is
     * WL_SHM_FORMAT_ARGB8888 or WL_SHM_FORMAT_XRGB8888 (B, G, R, A/X bytes in memory). Returns 0, or -1. */
    int (*upload)(void *data, struct comp_texture **texture, const void *pixels, int width, int height,
                  int stride, uint32_t format);
    void (*destroy)(void *data, struct comp_texture *texture);
    /* Draws the items back to front over black. Returns 1 when the frame was shown, 0 when there is no window
     * to show it in. */
    int (*draw)(void *data, const struct comp_draw_item *items, int count);
};
