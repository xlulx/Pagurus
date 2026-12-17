// SPDX-License-Identifier: GPL-3.0-or-later
// The compositor's interface to the app (JNI) and to tests. It has no Android dependency: drawing goes through
// the renderer (renderer.h).
#pragma once

#include <stddef.h>
#include <stdint.h>

#include "renderer.h"

struct comp_config {
    /* Holds the socket and keymap.xkb, the keymap sent to clients. */
    const char *runtime_dir;
    /* NULL: "wayland-0". */
    const char *socket_name;
    /* NULL, or a second socket for nested desktops. While a client of it is connected the output scale is 1:
     * wlroots' Wayland backend ignores the output scale, so it gets the size in pixels and scales by itself. Or
     * in pixels of the desktop's zoom (comp_set_desktop_zoom), which the compositor scales up. */
    const char *desktop_socket_name;
    /* NULL, or a socket for the program that types what comp_type_text and comp_type_key send into a desktop. */
    const char *input_socket_name;
    const struct comp_renderer *renderer;
    /* NULL: no log. Called on the compositor thread. */
    void (*log)(const char *message);
    /* The output, in pixels; scale is the integer factor clients render at (see desktop_socket_name). */
    int width, height, scale;
    int refresh_mhz;
    /* NULL, or called on the compositor thread once clients can connect and the calls below are taken. */
    void (*ready)(void);
    /* NULL, or called on the compositor thread as the program on the input socket (reader, see comp_typing_reader)
     * reports a desktop program's text field getting the focus (active, field: its number, new each time, with
     * text-input-v3's content hint and purpose) or losing it; also when that program goes, with a field active. */
    void (*text_field)(uint32_t reader, int active, uint32_t field, uint32_t hint, uint32_t purpose);
    /* NULL, or called on the compositor thread with the text around the cursor in text field field (at most
     * COMP_SURROUNDING_MAX bytes of UTF-8, not 0-terminated) as it reports it, cursor and anchor (the selection's
     * other end) as byte offsets into it, which it has not checked. */
    void (*surrounding)(uint32_t reader, uint32_t field, uint32_t cursor, uint32_t anchor, const char *utf8,
                        size_t length);
};

#define COMP_SURROUNDING_MAX 4000

/* Runs the compositor on the calling thread until comp_stop(). Returns 0, or -1 if it could not start. */
int comp_run(const struct comp_config *config);

/* The calls below may come from any thread while comp_run runs (they are dropped otherwise): they are queued to
 * the compositor thread. Coordinates are output pixels. */
void comp_stop(void);
void comp_resize(int width, int height, int scale);
/* While a client of the desktop socket is connected, each of its units is zoom output pixels: it gets fewer, and draws
 * at the size it is made for. A buffer of a higher scale (KWin's own, a whole number) is scaled down to it, sharp. 1 at
 * first. */
void comp_set_desktop_zoom(double zoom);
/* The renderer's window came or changed: draw again. */
void comp_redraw(void);
void comp_pointer_motion(double x, double y);
/* button: a Linux BTN_* code. */
void comp_pointer_button(uint32_t button, int pressed);
/* In 1/120 of a wheel step, positive down and right. */
void comp_pointer_axis(int vertical120, int horizontal120);
/* Fingers scrolling, in output pixels, positive down and right; stop once they are lifted. */
void comp_pointer_scroll(double dx, double dy, int stop);
/* key: a Linux KEY_* (evdev) code. */
void comp_key(uint32_t key, int pressed);

enum comp_touch_action { COMP_TOUCH_DOWN, COMP_TOUCH_MOTION, COMP_TOUCH_UP, COMP_TOUCH_CANCEL };
void comp_touch(enum comp_touch_action action, int id, double x, double y);

/* The program on the input socket now, which a new one replaces: 0 when there is none. Any thread. */
uint32_t comp_typing_reader(void);
/* Typed into the desktop by the program on the input socket, in order, if it is still reader: what was typed for
 * another one is not for this one. modifiers: 1 Shift, 4 Control, 8 Alt. 0 once queued, -1 when it is lost here. */
int comp_type_text(uint32_t reader, uint32_t modifiers, const char *utf8, size_t length);
/* key: a Linux KEY_* code, pressed and released. */
int comp_type_key(uint32_t reader, uint32_t modifiers, uint32_t key);
/* The same, but only while text field field (see text_field) has the focus. */
int comp_type_field_key(uint32_t reader, uint32_t field, uint32_t modifiers, uint32_t key);
/* Into text field field (see text_field): committed text, or the word being composed in place of the last one
 * (empty: none). Dropped once that field has lost the focus. */
int comp_type_field_text(uint32_t reader, uint32_t field, int committed, const char *utf8, size_t length);
