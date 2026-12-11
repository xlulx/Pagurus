// SPDX-License-Identifier: GPL-3.0-or-later
// Runs the desktop compositor with a stub renderer in one thread and a Wayland client in another, and checks
// what the client sees and what would be drawn. Usage: compositor_test RUNTIME_DIR
#define _GNU_SOURCE
#include <pthread.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>
#include <wayland-client.h>

#include "compositor.h"
#include "viewporter-client-protocol.h"
#include "xdg-shell-client-protocol.h"

#define KEYMAP "xkb_keymap { test };"
#define BTN_LEFT 0x110

static int failures;
#define CHECK(cond, ...)                                       \
    do {                                                       \
        if (!(cond)) {                                         \
            fprintf(stderr, "FAIL %s:%d: ", __FILE__, __LINE__); \
            fprintf(stderr, __VA_ARGS__);                      \
            fprintf(stderr, "\n");                             \
            failures++;                                        \
        }                                                      \
    } while (0)

/* ---- stub renderer */

struct comp_texture {
    int width, height;
    uint32_t first_pixel;
};

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static atomic_int g_window = 1;
static int g_draws, g_last_count;
static struct comp_draw_item g_last_items[8];
static struct comp_texture g_last_textures[8];

static int stub_upload(void *data, struct comp_texture **texture, const void *pixels, int width, int height,
                       int stride, uint32_t format) {
    if (!*texture) *texture = calloc(1, sizeof(**texture));
    if (!*texture) return -1;
    (*texture)->width = width;
    (*texture)->height = height;
    memcpy(&(*texture)->first_pixel, pixels, 4);
    return 0;
}

static void stub_destroy(void *data, struct comp_texture *texture) { free(texture); }

static int stub_draw(void *data, const struct comp_draw_item *items, int count) {
    if (!atomic_load(&g_window)) return 0;
    pthread_mutex_lock(&g_lock);
    g_draws++;
    g_last_count = count;
    for (int i = 0; i < count && i < 8; i++) {
        g_last_items[i] = items[i];
        g_last_textures[i] = *items[i].texture;
    }
    pthread_mutex_unlock(&g_lock);
    return 1;
}

static const struct comp_renderer stub_renderer = {
    .upload = stub_upload, .destroy = stub_destroy, .draw = stub_draw,
};

static void log_line(const char *message) { fprintf(stderr, "compositor: %s\n", message); }

static char g_runtime[4096];
static atomic_int g_ready;

static void on_ready(void) { atomic_store(&g_ready, 1); }

static void *run_compositor(void *arg) {
    struct comp_config config = {
        .runtime_dir = g_runtime,
        .socket_name = "wayland-test",
        .renderer = &stub_renderer,
        .log = log_line,
        .width = 800,
        .height = 600,
        .scale = 2,
        .refresh_mhz = 60000,
        .ready = on_ready,
    };
    *(int *)arg = comp_run(&config);
    return NULL;
}

/* ---- client state */

static struct wl_display *dpy;
static struct wl_compositor *compositor;
static struct wl_shm *shm;
static struct wl_seat *seat;
static struct wl_output *output;
static struct xdg_wm_base *wm_base;
static struct wp_viewporter *viewporter;

static struct {
    int width, height, refresh, scale, done;
} out;
static uint32_t seat_caps;
static struct {
    int32_t width, height;
    int activated, maximized;
    uint32_t serial;
    int count;
} configure;
static int frame_done, released;
static struct {
    int format, size, matches, enters, key, key_state;
    uint32_t mods;
} kb;
static struct {
    int enters, buttons;
    double x, y;
} ptr;
static struct {
    int downs;
    double x, y;
} touch;

static void output_geometry(void *d, struct wl_output *o, int32_t x, int32_t y, int32_t pw, int32_t ph,
                            int32_t subpixel, const char *make, const char *model, int32_t transform) {}
static void output_mode(void *d, struct wl_output *o, uint32_t flags, int32_t w, int32_t h, int32_t refresh) {
    out.width = w;
    out.height = h;
    out.refresh = refresh;
}
static void output_done(void *d, struct wl_output *o) { out.done++; }
static void output_scale(void *d, struct wl_output *o, int32_t factor) { out.scale = factor; }
static void output_name(void *d, struct wl_output *o, const char *name) {}
static void output_description(void *d, struct wl_output *o, const char *description) {}
static const struct wl_output_listener output_listener = {
    output_geometry, output_mode, output_done, output_scale, output_name, output_description,
};

static void seat_capabilities(void *d, struct wl_seat *s, uint32_t caps) { seat_caps = caps; }
static void seat_name(void *d, struct wl_seat *s, const char *name) {}
static const struct wl_seat_listener seat_listener = {seat_capabilities, seat_name};

static void wm_ping(void *d, struct xdg_wm_base *b, uint32_t serial) { xdg_wm_base_pong(b, serial); }
static const struct xdg_wm_base_listener wm_listener = {wm_ping};

static void global(void *d, struct wl_registry *r, uint32_t name, const char *iface, uint32_t version) {
    if (!strcmp(iface, wl_compositor_interface.name)) compositor = wl_registry_bind(r, name, &wl_compositor_interface, 4);
    else if (!strcmp(iface, wl_shm_interface.name)) shm = wl_registry_bind(r, name, &wl_shm_interface, 1);
    else if (!strcmp(iface, wl_seat_interface.name)) {
        seat = wl_registry_bind(r, name, &wl_seat_interface, 8);
        wl_seat_add_listener(seat, &seat_listener, NULL);
    } else if (!strcmp(iface, wl_output_interface.name)) {
        output = wl_registry_bind(r, name, &wl_output_interface, 4);
        wl_output_add_listener(output, &output_listener, NULL);
    } else if (!strcmp(iface, xdg_wm_base_interface.name)) {
        wm_base = wl_registry_bind(r, name, &xdg_wm_base_interface, 3);
        xdg_wm_base_add_listener(wm_base, &wm_listener, NULL);
    } else if (!strcmp(iface, wp_viewporter_interface.name)) {
        viewporter = wl_registry_bind(r, name, &wp_viewporter_interface, 1);
    }
}
static void global_remove(void *d, struct wl_registry *r, uint32_t name) {}
static const struct wl_registry_listener registry_listener = {global, global_remove};

static void xdg_surface_configure(void *d, struct xdg_surface *s, uint32_t serial) {
    configure.serial = serial;
    configure.count++;
    xdg_surface_ack_configure(s, serial);
}
static const struct xdg_surface_listener xdg_surface_listener = {xdg_surface_configure};

static void toplevel_configure(void *d, struct xdg_toplevel *t, int32_t w, int32_t h, struct wl_array *states) {
    configure.width = w;
    configure.height = h;
    configure.activated = configure.maximized = 0;
    uint32_t *state;
    wl_array_for_each(state, states) {
        if (*state == XDG_TOPLEVEL_STATE_ACTIVATED) configure.activated = 1;
        if (*state == XDG_TOPLEVEL_STATE_MAXIMIZED) configure.maximized = 1;
    }
}
static void toplevel_close(void *d, struct xdg_toplevel *t) {}
static const struct xdg_toplevel_listener toplevel_listener = {toplevel_configure, toplevel_close};

static void frame_callback_done(void *d, struct wl_callback *cb, uint32_t time) {
    frame_done++;
    wl_callback_destroy(cb);
}
static const struct wl_callback_listener frame_listener = {frame_callback_done};

static void buffer_release(void *d, struct wl_buffer *b) { released++; }
static const struct wl_buffer_listener buffer_listener = {buffer_release};

static void kb_keymap(void *d, struct wl_keyboard *k, uint32_t format, int32_t fd, uint32_t size) {
    kb.format = (int)format;
    kb.size = (int)size;
    char *map = mmap(NULL, size, PROT_READ, MAP_PRIVATE, fd, 0);
    if (map != MAP_FAILED) {
        kb.matches = size == sizeof(KEYMAP) && memcmp(map, KEYMAP, sizeof(KEYMAP)) == 0;
        munmap(map, size);
    }
    close(fd);
}
static void kb_enter(void *d, struct wl_keyboard *k, uint32_t serial, struct wl_surface *s, struct wl_array *keys) {
    kb.enters++;
}
static void kb_leave(void *d, struct wl_keyboard *k, uint32_t serial, struct wl_surface *s) {}
static void kb_key(void *d, struct wl_keyboard *k, uint32_t serial, uint32_t time, uint32_t key, uint32_t state) {
    kb.key = (int)key;
    kb.key_state = (int)state;
}
static void kb_modifiers(void *d, struct wl_keyboard *k, uint32_t serial, uint32_t depressed, uint32_t latched,
                         uint32_t locked, uint32_t group) {
    kb.mods = depressed;
}
static void kb_repeat(void *d, struct wl_keyboard *k, int32_t rate, int32_t delay) {}
static const struct wl_keyboard_listener kb_listener = {kb_keymap, kb_enter, kb_leave, kb_key, kb_modifiers, kb_repeat};

static void p_enter(void *d, struct wl_pointer *p, uint32_t serial, struct wl_surface *s, wl_fixed_t x, wl_fixed_t y) {
    ptr.enters++;
    ptr.x = wl_fixed_to_double(x);
    ptr.y = wl_fixed_to_double(y);
}
static void p_leave(void *d, struct wl_pointer *p, uint32_t serial, struct wl_surface *s) {}
static void p_motion(void *d, struct wl_pointer *p, uint32_t time, wl_fixed_t x, wl_fixed_t y) {
    ptr.x = wl_fixed_to_double(x);
    ptr.y = wl_fixed_to_double(y);
}
static void p_button(void *d, struct wl_pointer *p, uint32_t serial, uint32_t time, uint32_t button, uint32_t state) {
    if (button == BTN_LEFT && state == WL_POINTER_BUTTON_STATE_PRESSED) ptr.buttons++;
}
static void p_axis(void *d, struct wl_pointer *p, uint32_t time, uint32_t axis, wl_fixed_t value) {}
static void p_frame(void *d, struct wl_pointer *p) {}
static void p_axis_source(void *d, struct wl_pointer *p, uint32_t source) {}
static void p_axis_stop(void *d, struct wl_pointer *p, uint32_t time, uint32_t axis) {}
static void p_axis_discrete(void *d, struct wl_pointer *p, uint32_t axis, int32_t discrete) {}
static void p_axis_value120(void *d, struct wl_pointer *p, uint32_t axis, int32_t value120) {}
static const struct wl_pointer_listener ptr_listener = {
    p_enter, p_leave, p_motion, p_button, p_axis, p_frame, p_axis_source, p_axis_stop, p_axis_discrete,
    p_axis_value120,
};

static void t_down(void *d, struct wl_touch *t, uint32_t serial, uint32_t time, struct wl_surface *s, int32_t id,
                   wl_fixed_t x, wl_fixed_t y) {
    touch.downs++;
    touch.x = wl_fixed_to_double(x);
    touch.y = wl_fixed_to_double(y);
}
static void t_up(void *d, struct wl_touch *t, uint32_t serial, uint32_t time, int32_t id) {}
static void t_motion(void *d, struct wl_touch *t, uint32_t time, int32_t id, wl_fixed_t x, wl_fixed_t y) {}
static void t_frame(void *d, struct wl_touch *t) {}
static void t_cancel(void *d, struct wl_touch *t) {}
static const struct wl_touch_listener touch_listener = {t_down, t_up, t_motion, t_frame, t_cancel};

/* Round trips until cond holds or about two seconds pass: input reaches the compositor through its own queue. */
#define WAIT_FOR(cond)                                                 \
    do {                                                               \
        for (int _i = 0; _i < 400 && !(cond); _i++) {                  \
            wl_display_roundtrip(dpy);                                 \
            if (!(cond)) usleep(5000);                                 \
        }                                                              \
    } while (0)

static struct wl_buffer *make_buffer(int width, int height, uint32_t pixel) {
    int stride = width * 4, size = stride * height;
    FILE *tmp = tmpfile();
    if (!tmp || ftruncate(fileno(tmp), size) != 0) return NULL;
    uint32_t *data = mmap(NULL, (size_t)size, PROT_READ | PROT_WRITE, MAP_SHARED, fileno(tmp), 0);
    if (data == MAP_FAILED) return NULL;
    for (int i = 0; i < width * height; i++) data[i] = pixel;
    munmap(data, (size_t)size);
    struct wl_shm_pool *pool = wl_shm_create_pool(shm, fileno(tmp), size);
    struct wl_buffer *buffer = wl_shm_pool_create_buffer(pool, 0, width, height, stride, WL_SHM_FORMAT_ARGB8888);
    wl_shm_pool_destroy(pool);
    fclose(tmp);
    wl_buffer_add_listener(buffer, &buffer_listener, NULL);
    return buffer;
}

static int draws(void) {
    pthread_mutex_lock(&g_lock);
    int n = g_draws;
    pthread_mutex_unlock(&g_lock);
    return n;
}

int main(int argc, char **argv) {
    if (argc != 2) return 2;
    snprintf(g_runtime, sizeof(g_runtime), "%s", argv[1]);
    char path[4200];
    snprintf(path, sizeof(path), "%s/keymap.xkb", g_runtime);
    FILE *f = fopen(path, "w");
    if (!f) return 2;
    fputs(KEYMAP, f);
    fclose(f);

    int result = -2;
    pthread_t thread;
    pthread_create(&thread, NULL, run_compositor, &result);
    snprintf(path, sizeof(path), "%s/wayland-test", g_runtime);
    for (int i = 0; i < 400 && !atomic_load(&g_ready); i++) usleep(5000);
    if (atomic_load(&g_ready)) dpy = wl_display_connect(path);
    if (!dpy) {
        fprintf(stderr, "FAIL: cannot connect to %s\n", path);
        return 1;
    }
    struct wl_registry *registry = wl_display_get_registry(dpy);
    wl_registry_add_listener(registry, &registry_listener, NULL);
    wl_display_roundtrip(dpy);
    wl_display_roundtrip(dpy);
    CHECK(compositor && shm && seat && output && wm_base && viewporter, "missing globals");
    CHECK(out.width == 800 && out.height == 600 && out.scale == 2 && out.refresh == 60000 && out.done,
          "output %dx%d scale %d refresh %d", out.width, out.height, out.scale, out.refresh);
    CHECK(seat_caps == (WL_SEAT_CAPABILITY_POINTER | WL_SEAT_CAPABILITY_KEYBOARD | WL_SEAT_CAPABILITY_TOUCH),
          "seat capabilities %u", seat_caps);

    struct wl_keyboard *keyboard = wl_seat_get_keyboard(seat);
    wl_keyboard_add_listener(keyboard, &kb_listener, NULL);
    struct wl_pointer *pointer = wl_seat_get_pointer(seat);
    wl_pointer_add_listener(pointer, &ptr_listener, NULL);
    struct wl_touch *touch_res = wl_seat_get_touch(seat);
    wl_touch_add_listener(touch_res, &touch_listener, NULL);
    wl_display_roundtrip(dpy);
    CHECK(kb.format == WL_KEYBOARD_KEYMAP_FORMAT_XKB_V1 && kb.matches, "keymap format %d size %d", kb.format,
          kb.size);

    /* A window: configured to the output in surface units, then mapped by its first buffer. */
    struct wl_surface *surface = wl_compositor_create_surface(compositor);
    struct xdg_surface *xs = xdg_wm_base_get_xdg_surface(wm_base, surface);
    xdg_surface_add_listener(xs, &xdg_surface_listener, NULL);
    struct xdg_toplevel *toplevel = xdg_surface_get_toplevel(xs);
    xdg_toplevel_add_listener(toplevel, &toplevel_listener, NULL);
    wl_surface_commit(surface);
    WAIT_FOR(configure.count > 0);
    CHECK(configure.width == 400 && configure.height == 300 && configure.activated && configure.maximized,
          "configure %dx%d activated %d maximized %d", configure.width, configure.height, configure.activated,
          configure.maximized);

    struct wl_buffer *buffer = make_buffer(800, 600, 0xff112233);
    wl_surface_set_buffer_scale(surface, 2);
    wl_surface_attach(surface, buffer, 0, 0);
    wl_callback_add_listener(wl_surface_frame(surface), &frame_listener, NULL);
    wl_surface_commit(surface);
    WAIT_FOR(frame_done == 1 && released == 1);
    CHECK(frame_done == 1 && released == 1, "frame %d released %d", frame_done, released);
    pthread_mutex_lock(&g_lock);
    CHECK(g_last_count == 1 && g_last_items[0].x == 0 && g_last_items[0].width == 800 &&
              g_last_items[0].height == 600 && g_last_items[0].src_width == 800 && g_last_textures[0].width == 800 &&
              g_last_textures[0].first_pixel == 0xff112233,
          "drawn %d items, first %dx%d from %gx%g, pixel %08x", g_last_count, g_last_items[0].width,
          g_last_items[0].height, g_last_items[0].src_width, g_last_items[0].src_height,
          g_last_textures[0].first_pixel);
    pthread_mutex_unlock(&g_lock);
    WAIT_FOR(kb.enters == 1);
    CHECK(kb.enters == 1, "keyboard enters %d", kb.enters);

    /* Keys: Shift is a modifier, A a key. */
    comp_key(42, 1);
    comp_key(30, 1);
    WAIT_FOR(kb.key == 30 && kb.key_state == WL_KEYBOARD_KEY_STATE_PRESSED);
    CHECK(kb.key == 30 && kb.key_state == WL_KEYBOARD_KEY_STATE_PRESSED && kb.mods == 0x1, "key %d state %d mods %u",
          kb.key, kb.key_state, kb.mods);
    comp_key(30, 0);
    comp_key(42, 0);
    WAIT_FOR(kb.mods == 0);
    CHECK(kb.mods == 0, "mods after release %u", kb.mods);

    /* Pointer and touch: output pixels become surface units (scale 2). */
    comp_pointer_motion(200, 100);
    WAIT_FOR(ptr.enters == 1);
    CHECK(ptr.enters == 1 && ptr.x == 100 && ptr.y == 50, "pointer enters %d at %g,%g", ptr.enters, ptr.x, ptr.y);
    comp_pointer_button(BTN_LEFT, 1);
    comp_pointer_button(BTN_LEFT, 0);
    WAIT_FOR(ptr.buttons == 1);
    CHECK(ptr.buttons == 1, "button presses %d", ptr.buttons);
    comp_touch(COMP_TOUCH_DOWN, 3, 20, 40);
    WAIT_FOR(touch.downs == 1);
    CHECK(touch.downs == 1 && touch.x == 10 && touch.y == 20, "touch downs %d at %g,%g", touch.downs, touch.x,
          touch.y);
    comp_touch(COMP_TOUCH_UP, 3, 20, 40);

    /* A viewport sets the size in surface units. */
    struct wp_viewport *viewport = wp_viewporter_get_viewport(viewporter, surface);
    wp_viewport_set_destination(viewport, 200, 100);
    wl_callback_add_listener(wl_surface_frame(surface), &frame_listener, NULL);
    wl_surface_commit(surface);
    WAIT_FOR(frame_done == 2);
    pthread_mutex_lock(&g_lock);
    CHECK(frame_done == 2 && g_last_items[0].width == 400 && g_last_items[0].height == 200,
          "viewport: frame %d, drawn %dx%d", frame_done, g_last_items[0].width, g_last_items[0].height);
    pthread_mutex_unlock(&g_lock);

    /* Without a window, frame callbacks wait for one. */
    atomic_store(&g_window, 0);
    wl_callback_add_listener(wl_surface_frame(surface), &frame_listener, NULL);
    wl_surface_commit(surface);
    for (int i = 0; i < 10; i++) wl_display_roundtrip(dpy);
    CHECK(frame_done == 2, "frame done without a window");
    atomic_store(&g_window, 1);
    comp_redraw();
    WAIT_FOR(frame_done == 3);
    CHECK(frame_done == 3, "frame after the window came back: %d", frame_done);

    /* A resize reaches outputs and toplevels. */
    int configures = configure.count, before = draws();
    comp_resize(1000, 800, 1);
    WAIT_FOR(configure.count > configures && out.width == 1000);
    CHECK(out.width == 1000 && out.height == 800 && out.scale == 1 && configure.width == 1000 &&
              configure.height == 800,
          "resize: output %dx%d scale %d, configure %dx%d", out.width, out.height, out.scale, configure.width,
          configure.height);
    WAIT_FOR(draws() > before);
    CHECK(draws() > before, "no draw after resize");

    wl_keyboard_release(keyboard);
    wl_pointer_release(pointer);
    wl_touch_release(touch_res);
    wp_viewport_destroy(viewport);
    xdg_toplevel_destroy(toplevel);
    xdg_surface_destroy(xs);
    wl_surface_destroy(surface);
    wl_buffer_destroy(buffer);
    wl_display_roundtrip(dpy);
    wl_registry_destroy(registry);
    wl_display_disconnect(dpy);

    comp_stop();
    pthread_join(thread, NULL);
    CHECK(result == 0, "comp_run returned %d", result);
    if (failures) return 1;
    printf("compositor ok\n");
    return 0;
}
