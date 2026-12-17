// SPDX-License-Identifier: GPL-3.0-only
// wl_seat: keyboard, pointer and touch input, focus and the pointer's cursor.
// Derived from DroidDeck's waylandcomp (https://github.com/Droid-Deck/DroidDeck, compositor.c at dc71f4b6b).
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#include "internal.h"

#define SEAT_VERSION 8
#define MAX_TOUCH 16
/* Surface units per wheel step. */
#define AXIS_STEP 15.0
/* Clients scroll a wheel step of 50-60 units for each 10 of a finger's axis (KWin passes on no source), so it is
 * sent at a sixth of the fingers' travel: the content then follows them. */
#define FINGER_AXIS 6.0

static struct wl_list g_pointers, g_keyboards, g_touches;

static struct surface *g_pointer_focus, *g_pointer_grab, *g_keyboard_focus;
static double g_pointer_x, g_pointer_y;
/* The pointer in the focused surface's coordinates. */
static double g_pointer_sx, g_pointer_sy;
static int g_pointer_seen;

static struct surface *g_cursor;
static int g_cursor_x, g_cursor_y;

static int g_keymap_fd = -1;
static uint32_t g_keymap_size;
static uint8_t g_keys_down[0x300 / 8];
static uint32_t g_mod_keys_held, g_mods_depressed, g_mods_locked;

static struct {
    int id;
    struct surface *surface;
} g_touch[MAX_TOUCH];
static int g_touch_count;

static uint32_t next_serial(void) { return wl_display_next_serial(g_comp.display); }

static struct wl_client *client_of(struct surface *s) { return s ? wl_resource_get_client(s->resource) : NULL; }

#define for_each_resource_of(list, client, r) \
    wl_resource_for_each(r, list) if (wl_resource_get_client(r) == (client))

static void remove_link(struct wl_resource *r) { wl_list_remove(wl_resource_get_link(r)); }

/* ---- keymap: keymap.xkb in the runtime folder, sent as a read-only file */

static int load_keymap(void) {
    char path[4096];
    snprintf(path, sizeof(path), "%s/keymap.xkb", g_comp.runtime_dir);
    FILE *f = fopen(path, "rb");
    if (!f) {
        comp_log("no keymap at %s: %s", path, strerror(errno));
        return 0;
    }
    char *text = NULL;
    size_t size = 0, capacity = 0;
    for (;;) {
        if (size + 4096 + 1 > capacity) {
            capacity = capacity ? capacity * 2 : 65536;
            char *grown = realloc(text, capacity);
            if (!grown) break;
            text = grown;
        }
        size_t n = fread(text + size, 1, capacity - size - 1, f);
        if (n == 0) break;
        size += n;
    }
    fclose(f);
    if (!text || size == 0) {
        free(text);
        return 0;
    }
    text[size++] = '\0';

    snprintf(path, sizeof(path), "%s/.keymap-XXXXXX", g_comp.runtime_dir);
    int rw = mkostemp(path, O_CLOEXEC);
    if (rw < 0) {
        free(text);
        return -1;
    }
    int ok = write(rw, text, size) == (ssize_t)size;
    g_keymap_fd = ok ? open(path, O_RDONLY | O_CLOEXEC) : -1;
    unlink(path);
    close(rw);
    free(text);
    if (g_keymap_fd < 0) return -1;
    g_keymap_size = (uint32_t)size;
    return 0;
}

/* ---- focus */

static void pointer_frame(struct wl_resource *r) {
    if (wl_resource_get_version(r) >= WL_POINTER_FRAME_SINCE_VERSION) wl_pointer_send_frame(r);
}

static void pointer_set_focus(struct surface *target) {
    if (target == g_pointer_focus) return;
    struct wl_resource *r;
    if (g_pointer_focus) {
        uint32_t serial = next_serial();
        for_each_resource_of(&g_pointers, client_of(g_pointer_focus), r) {
            wl_pointer_send_leave(r, serial, g_pointer_focus->resource);
            pointer_frame(r);
        }
    }
    g_pointer_focus = target;
    if (g_cursor && client_of(g_cursor) != client_of(target)) g_cursor = NULL;
    if (!target) return;
    uint32_t serial = next_serial();
    for_each_resource_of(&g_pointers, client_of(target), r)
        wl_pointer_send_enter(r, serial, target->resource, wl_fixed_from_double(g_pointer_sx),
                              wl_fixed_from_double(g_pointer_sy));
}

static void keyboard_set_focus(struct surface *target) {
    if (target == g_keyboard_focus) return;
    struct wl_resource *r;
    if (g_keyboard_focus) {
        uint32_t serial = next_serial();
        for_each_resource_of(&g_keyboards, client_of(g_keyboard_focus), r)
            wl_keyboard_send_leave(r, serial, g_keyboard_focus->resource);
    }
    g_keyboard_focus = target;
    /* The selection comes before the focus. */
    clipboard_keyboard_focus(target ? client_of(target) : NULL);
    if (!target) return;
    /* No keys held at enter: a key that moved the focus is sent as a key event after it. */
    struct wl_array keys;
    wl_array_init(&keys);
    uint32_t serial = next_serial();
    for_each_resource_of(&g_keyboards, client_of(target), r) {
        wl_keyboard_send_enter(r, serial, target->resource, &keys);
        wl_keyboard_send_modifiers(r, next_serial(), g_mods_depressed, 0, g_mods_locked, 0);
    }
    wl_array_release(&keys);
}

void seat_toplevel_mapped(struct surface *s) { keyboard_set_focus(s); }

void seat_surface_gone(struct surface *s) {
    if (g_pointer_grab == s) g_pointer_grab = NULL;
    if (g_pointer_focus == s) g_pointer_focus = NULL;
    if (g_keyboard_focus == s) {
        g_keyboard_focus = NULL;
        clipboard_keyboard_focus(NULL);
    }
    if (g_cursor == s) g_cursor = NULL;
    for (int i = 0; i < g_touch_count; i++) if (g_touch[i].surface == s) g_touch[i].surface = NULL;
}

/* ---- wl_pointer */

static void pointer_set_cursor(struct wl_client *c, struct wl_resource *r, uint32_t serial,
                               struct wl_resource *surface, int32_t hx, int32_t hy) {
    if (!g_pointer_focus || client_of(g_pointer_focus) != c) return;
    struct surface *s = surface_from_resource(surface);
    if (s && s->role != ROLE_NONE && s->role != ROLE_CURSOR) {
        wl_resource_post_error(r, WL_POINTER_ERROR_ROLE, "surface has another role");
        return;
    }
    if (g_cursor && g_cursor != s) g_cursor->role = ROLE_NONE;
    g_cursor = s;
    if (s) s->role = ROLE_CURSOR;
    g_cursor_x = hx;
    g_cursor_y = hy;
    comp_schedule_render();
}

static void resource_destroy_req(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }

static const struct wl_pointer_interface pointer_impl = {
    .set_cursor = pointer_set_cursor,
    .release = resource_destroy_req,
};

static const struct wl_keyboard_interface keyboard_impl = {.release = resource_destroy_req};
static const struct wl_touch_interface touch_impl = {.release = resource_destroy_req};

static void seat_get_pointer(struct wl_client *c, struct wl_resource *seat, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wl_pointer_interface, wl_resource_get_version(seat), id);
    if (!r) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(r, &pointer_impl, NULL, remove_link);
    wl_list_insert(&g_pointers, wl_resource_get_link(r));
    if (g_pointer_focus && client_of(g_pointer_focus) == c) {
        wl_pointer_send_enter(r, next_serial(), g_pointer_focus->resource, wl_fixed_from_double(g_pointer_sx),
                              wl_fixed_from_double(g_pointer_sy));
        pointer_frame(r);
    }
}

static void seat_get_keyboard(struct wl_client *c, struct wl_resource *seat, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wl_keyboard_interface, wl_resource_get_version(seat), id);
    if (!r) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(r, &keyboard_impl, NULL, remove_link);
    wl_list_insert(&g_keyboards, wl_resource_get_link(r));
    if (g_keymap_fd >= 0) {
        wl_keyboard_send_keymap(r, WL_KEYBOARD_KEYMAP_FORMAT_XKB_V1, g_keymap_fd, g_keymap_size);
    } else {
        int null = open("/dev/null", O_RDONLY | O_CLOEXEC);
        if (null >= 0) {
            wl_keyboard_send_keymap(r, WL_KEYBOARD_KEYMAP_FORMAT_NO_KEYMAP, null, 0);
            close(null);
        }
    }
    if (wl_resource_get_version(r) >= WL_KEYBOARD_REPEAT_INFO_SINCE_VERSION) wl_keyboard_send_repeat_info(r, 25, 500);
    if (g_keyboard_focus && client_of(g_keyboard_focus) == c) {
        struct wl_array keys;
        wl_array_init(&keys);
        wl_keyboard_send_enter(r, next_serial(), g_keyboard_focus->resource, &keys);
        wl_keyboard_send_modifiers(r, next_serial(), g_mods_depressed, 0, g_mods_locked, 0);
        wl_array_release(&keys);
    }
}

static void seat_get_touch(struct wl_client *c, struct wl_resource *seat, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wl_touch_interface, wl_resource_get_version(seat), id);
    if (!r) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(r, &touch_impl, NULL, remove_link);
    wl_list_insert(&g_touches, wl_resource_get_link(r));
}

static const struct wl_seat_interface seat_impl = {
    .get_pointer = seat_get_pointer,
    .get_keyboard = seat_get_keyboard,
    .get_touch = seat_get_touch,
    .release = resource_destroy_req,
};

static void bind_seat(struct wl_client *c, void *data, uint32_t version, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wl_seat_interface, (int)version, id);
    if (!r) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(r, &seat_impl, NULL, NULL);
    wl_seat_send_capabilities(r, WL_SEAT_CAPABILITY_POINTER | WL_SEAT_CAPABILITY_KEYBOARD |
                                     WL_SEAT_CAPABILITY_TOUCH);
    if (version >= WL_SEAT_NAME_SINCE_VERSION) wl_seat_send_name(r, "seat0");
}

int seat_init(struct wl_display *display) {
    wl_list_init(&g_pointers);
    wl_list_init(&g_keyboards);
    wl_list_init(&g_touches);
    g_pointer_focus = g_pointer_grab = g_keyboard_focus = g_cursor = NULL;
    g_pointer_seen = 0;
    g_touch_count = 0;
    g_mod_keys_held = g_mods_depressed = g_mods_locked = 0;
    memset(g_keys_down, 0, sizeof(g_keys_down));
    if (load_keymap() != 0) comp_log("cannot prepare the keymap");
    return wl_global_create(display, &wl_seat_interface, SEAT_VERSION, NULL, bind_seat) ? 0 : -1;
}

void seat_finish(void) {
    if (g_keymap_fd >= 0) close(g_keymap_fd);
    g_keymap_fd = -1;
}

/* ---- pointer input */

int seat_cursor_item(struct comp_draw_item *item) {
    if (!g_pointer_seen || !g_pointer_focus || !g_cursor || !g_cursor->has_content || !g_cursor->texture) return 0;
    int w, h;
    surface_size(g_cursor, &w, &h);
    /* KWin's nested cursor, hotspot included, is in the pixels of its output's scale, but at buffer scale 1. */
    double scale = 1;
    if (g_cursor->scale == 1 && g_pointer_focus->scale > 1 && comp_is_desktop_client(client_of(g_cursor)))
        scale = g_pointer_focus->scale;
    item->texture = g_cursor->texture;
    item->x = comp_pixels(g_pointer_x - g_cursor_x / scale);
    item->y = comp_pixels(g_pointer_y - g_cursor_y / scale);
    item->width = comp_pixels(w / scale);
    item->height = comp_pixels(h / scale);
    item->src_x = item->src_y = 0;
    item->src_width = (float)g_cursor->buffer_width;
    item->src_height = (float)g_cursor->buffer_height;
    return 1;
}

void seat_pointer_motion(double x, double y) {
    g_pointer_x = x / g_comp.unit;
    g_pointer_y = y / g_comp.unit;
    g_pointer_seen = 1;
    struct surface *target = g_pointer_grab;
    if (target) {
        double ox, oy;
        surface_origin(target, &ox, &oy);
        g_pointer_sx = g_pointer_x - ox;
        g_pointer_sy = g_pointer_y - oy;
    } else {
        target = surface_at(g_pointer_x, g_pointer_y, &g_pointer_sx, &g_pointer_sy);
    }
    pointer_set_focus(target);
    if (g_cursor) comp_schedule_render();
    if (!target) return;
    struct wl_resource *r;
    uint32_t t = comp_now_ms();
    for_each_resource_of(&g_pointers, client_of(target), r) {
        wl_pointer_send_motion(r, t, wl_fixed_from_double(g_pointer_sx), wl_fixed_from_double(g_pointer_sy));
        pointer_frame(r);
    }
}

void seat_pointer_button(uint32_t button, int pressed) {
    struct surface *target = g_pointer_focus;
    if (!target) return;
    if (pressed) {
        g_pointer_grab = target;
        keyboard_set_focus(surface_root(target));
    } else {
        g_pointer_grab = NULL;
    }
    struct wl_resource *r;
    uint32_t serial = next_serial(), t = comp_now_ms();
    for_each_resource_of(&g_pointers, client_of(target), r) {
        wl_pointer_send_button(r, serial, t, button,
                               pressed ? WL_POINTER_BUTTON_STATE_PRESSED : WL_POINTER_BUTTON_STATE_RELEASED);
        pointer_frame(r);
    }
}

static void send_axis(struct wl_resource *r, uint32_t t, uint32_t axis, int value120) {
    if (value120 == 0) return;
    int version = wl_resource_get_version(r);
    if (version >= WL_POINTER_AXIS_VALUE120_SINCE_VERSION) wl_pointer_send_axis_value120(r, axis, value120);
    else if (version >= WL_POINTER_AXIS_DISCRETE_SINCE_VERSION && value120 % 120 == 0)
        wl_pointer_send_axis_discrete(r, axis, value120 / 120);
    wl_pointer_send_axis(r, t, axis, wl_fixed_from_double(value120 * AXIS_STEP / 120.0));
}

void seat_pointer_axis(int vertical120, int horizontal120) {
    struct surface *target = g_pointer_focus;
    if (!target) return;
    struct wl_resource *r;
    uint32_t t = comp_now_ms();
    for_each_resource_of(&g_pointers, client_of(target), r) {
        if (wl_resource_get_version(r) >= WL_POINTER_AXIS_SOURCE_SINCE_VERSION)
            wl_pointer_send_axis_source(r, WL_POINTER_AXIS_SOURCE_WHEEL);
        send_axis(r, t, WL_POINTER_AXIS_VERTICAL_SCROLL, vertical120);
        send_axis(r, t, WL_POINTER_AXIS_HORIZONTAL_SCROLL, horizontal120);
        pointer_frame(r);
    }
}

void seat_pointer_scroll(double dx, double dy, int stop) {
    struct surface *target = g_pointer_focus;
    if (!target) return;
    struct wl_resource *r;
    uint32_t t = comp_now_ms();
    for_each_resource_of(&g_pointers, client_of(target), r) {
        int version = wl_resource_get_version(r);
        if (stop && version < WL_POINTER_AXIS_STOP_SINCE_VERSION) continue;
        if (version >= WL_POINTER_AXIS_SOURCE_SINCE_VERSION) wl_pointer_send_axis_source(r, WL_POINTER_AXIS_SOURCE_FINGER);
        if (stop) {
            wl_pointer_send_axis_stop(r, t, WL_POINTER_AXIS_VERTICAL_SCROLL);
            wl_pointer_send_axis_stop(r, t, WL_POINTER_AXIS_HORIZONTAL_SCROLL);
        } else {
            if (dy != 0) wl_pointer_send_axis(r, t, WL_POINTER_AXIS_VERTICAL_SCROLL, wl_fixed_from_double(dy / g_comp.unit / FINGER_AXIS));
            if (dx != 0) wl_pointer_send_axis(r, t, WL_POINTER_AXIS_HORIZONTAL_SCROLL, wl_fixed_from_double(dx / g_comp.unit / FINGER_AXIS));
        }
        pointer_frame(r);
    }
}

/* ---- keyboard input. Modifier masks follow the keymap's order: Shift, Lock, Control, Mod1 (Alt), Mod2, Mod3,
 * Mod4 (Super). */

static int update_modifiers(uint32_t key, int pressed) {
    static const struct {
        uint32_t key, mask;
    } mod_keys[] = {
        {42, 0x1}, {54, 0x1}, {29, 0x4}, {97, 0x4}, {56, 0x8}, {100, 0x8}, {125, 0x40}, {126, 0x40},
    };
    const int n = (int)(sizeof(mod_keys) / sizeof(mod_keys[0]));
    uint32_t depressed = g_mods_depressed, locked = g_mods_locked;
    if (key == 58) {
        if (pressed) locked ^= 0x2;
    } else {
        int i = 0;
        while (i < n && mod_keys[i].key != key) i++;
        if (i == n) return 0;
        if (pressed) g_mod_keys_held |= 1u << i;
        else g_mod_keys_held &= ~(1u << i);
        depressed = 0;
        for (int j = 0; j < n; j++) if (g_mod_keys_held & (1u << j)) depressed |= mod_keys[j].mask;
    }
    if (depressed == g_mods_depressed && locked == g_mods_locked) return 0;
    g_mods_depressed = depressed;
    g_mods_locked = locked;
    return 1;
}

void seat_key(uint32_t key, int pressed) {
    if (key < 0x300) {
        uint8_t bit = (uint8_t)(1u << (key & 7));
        int down = (g_keys_down[key >> 3] & bit) != 0;
        if (pressed == down) return;
        if (pressed) g_keys_down[key >> 3] |= bit;
        else g_keys_down[key >> 3] &= (uint8_t)~bit;
    }
    int mods_changed = update_modifiers(key, pressed);
    struct surface *target = g_keyboard_focus && g_keyboard_focus->mapped ? g_keyboard_focus : topmost_toplevel();
    keyboard_set_focus(target);
    if (!target) return;
    struct wl_resource *r;
    uint32_t serial = next_serial(), t = comp_now_ms();
    for_each_resource_of(&g_keyboards, client_of(target), r) {
        wl_keyboard_send_key(r, serial, t, key,
                             pressed ? WL_KEYBOARD_KEY_STATE_PRESSED : WL_KEYBOARD_KEY_STATE_RELEASED);
        if (mods_changed) wl_keyboard_send_modifiers(r, next_serial(), g_mods_depressed, 0, g_mods_locked, 0);
    }
}

/* ---- touch input */

static int touch_index(int id) {
    for (int i = 0; i < g_touch_count; i++) if (g_touch[i].id == id) return i;
    return -1;
}

static void touch_frame(struct wl_client *client) {
    struct wl_resource *r;
    for_each_resource_of(&g_touches, client, r) wl_touch_send_frame(r);
}

void seat_touch(enum comp_touch_action action, int id, double x, double y) {
    double ux = x / g_comp.unit, uy = y / g_comp.unit, sx, sy;
    struct wl_resource *r;
    uint32_t t = comp_now_ms();
    if (action == COMP_TOUCH_CANCEL) {
        wl_resource_for_each(r, &g_touches) wl_touch_send_cancel(r);
        g_touch_count = 0;
        return;
    }
    int i = touch_index(id);
    if (action == COMP_TOUCH_DOWN) {
        struct surface *target = surface_at(ux, uy, &sx, &sy);
        if (i >= 0 || !target || g_touch_count == MAX_TOUCH) return;
        g_touch[g_touch_count].id = id;
        g_touch[g_touch_count].surface = target;
        g_touch_count++;
        keyboard_set_focus(surface_root(target));
        uint32_t serial = next_serial();
        for_each_resource_of(&g_touches, client_of(target), r)
            wl_touch_send_down(r, serial, t, target->resource, id, wl_fixed_from_double(sx), wl_fixed_from_double(sy));
        touch_frame(client_of(target));
        return;
    }
    if (i < 0) return;
    struct surface *target = g_touch[i].surface;
    if (action == COMP_TOUCH_UP) g_touch[i] = g_touch[--g_touch_count];
    if (!target) return;
    if (action == COMP_TOUCH_MOTION) {
        double ox, oy;
        surface_origin(target, &ox, &oy);
        sx = ux - ox;
        sy = uy - oy;
        for_each_resource_of(&g_touches, client_of(target), r)
            wl_touch_send_motion(r, t, id, wl_fixed_from_double(sx), wl_fixed_from_double(sy));
    } else {
        uint32_t serial = next_serial();
        for_each_resource_of(&g_touches, client_of(target), r) wl_touch_send_up(r, serial, t, id);
    }
    touch_frame(client_of(target));
}
