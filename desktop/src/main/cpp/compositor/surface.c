// SPDX-License-Identifier: GPL-3.0-only
// Surfaces and what gives them a role or a size: wl_compositor, wl_subcompositor, wp_viewporter, xdg-shell,
// wp_single_pixel_buffer and wp_presentation; and the list of what to draw.
// Derived from DroidDeck's waylandcomp (https://github.com/Droid-Deck/DroidDeck, compositor.c and
// wl_single_pixel.c at dc71f4b6b).
#define _GNU_SOURCE
#include <stdlib.h>
#include <string.h>
#include <time.h>

#include "internal.h"
#include "presentation-time-server-protocol.h"
#include "single-pixel-buffer-v1-server-protocol.h"
#include "viewporter-server-protocol.h"
#include "xdg-shell-server-protocol.h"

static const struct wl_surface_interface surface_impl;

struct surface *surface_from_resource(struct wl_resource *resource) {
    if (!resource || !wl_resource_instance_of(resource, &wl_surface_interface, &surface_impl)) return NULL;
    return wl_resource_get_user_data(resource);
}

/* ---- pending state */

static void on_pending_buffer_destroyed(struct wl_listener *l, void *data) {
    struct surface_state *st = wl_container_of(l, st, buffer_destroy);
    st->buffer = NULL;
    wl_list_remove(&st->buffer_destroy.link);
    wl_list_init(&st->buffer_destroy.link);
}

static void state_init(struct surface_state *st) {
    memset(st, 0, sizeof(*st));
    wl_list_init(&st->buffer_destroy.link);
    st->buffer_destroy.notify = on_pending_buffer_destroyed;
    wl_list_init(&st->frames);
    wl_list_init(&st->feedback);
}

static void destroy_all(struct wl_list *resources) {
    struct wl_resource *r, *tmp;
    wl_resource_for_each_safe(r, tmp, resources) wl_resource_destroy(r);
}

static void discard_feedback(struct wl_list *list) {
    struct wl_resource *r, *tmp;
    wl_resource_for_each_safe(r, tmp, list) {
        wp_presentation_feedback_send_discarded(r);
        wl_resource_destroy(r);
    }
}

/* ---- single-pixel buffers */

static void pixel_buffer_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static const struct wl_buffer_interface pixel_buffer_impl = {.destroy = pixel_buffer_destroy};
static void pixel_buffer_free(struct wl_resource *r) { free(wl_resource_get_user_data(r)); }

/* B, G, R, A, as an ARGB8888 shm pixel is in memory. */
static const uint8_t *pixel_of(struct wl_resource *buffer) {
    if (!wl_resource_instance_of(buffer, &wl_buffer_interface, &pixel_buffer_impl)) return NULL;
    return wl_resource_get_user_data(buffer);
}

static void pixel_manager_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }

static void pixel_manager_create(struct wl_client *c, struct wl_resource *r, uint32_t id, uint32_t red,
                                 uint32_t green, uint32_t blue, uint32_t alpha) {
    uint8_t *px = malloc(4);
    struct wl_resource *buffer = px ? wl_resource_create(c, &wl_buffer_interface, 1, id) : NULL;
    if (!buffer) {
        free(px);
        wl_client_post_no_memory(c);
        return;
    }
    px[0] = (uint8_t)(blue >> 24);
    px[1] = (uint8_t)(green >> 24);
    px[2] = (uint8_t)(red >> 24);
    px[3] = (uint8_t)(alpha >> 24);
    wl_resource_set_implementation(buffer, &pixel_buffer_impl, px, pixel_buffer_free);
}

static const struct wp_single_pixel_buffer_manager_v1_interface pixel_manager_impl = {
    .destroy = pixel_manager_destroy,
    .create_u32_rgba_buffer = pixel_manager_create,
};

static void bind_pixel_manager(struct wl_client *c, void *data, uint32_t version, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wp_single_pixel_buffer_manager_v1_interface, (int)version, id);
    if (!r) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(r, &pixel_manager_impl, NULL, NULL);
}

/* ---- sizes and toplevels */

void surface_size(const struct surface *s, int *width, int *height) {
    if (s->dst[0] > 0) {
        *width = s->dst[0];
        *height = s->dst[1];
    } else if (s->src[2] > 0) {
        *width = (int)s->src[2];
        *height = (int)s->src[3];
    } else {
        *width = s->buffer_width / s->scale;
        *height = s->buffer_height / s->scale;
    }
}

#define MAX_TREE_DEPTH 32

/* The window geometry's corner is at the output's: client-side decorations outside it are not shown. */
static void toplevel_origin(const struct surface *s, int *x, int *y) {
    *x = s->geometry[2] > 0 ? -s->geometry[0] : 0;
    *y = s->geometry[2] > 0 ? -s->geometry[1] : 0;
}

struct surface *surface_root(struct surface *s) {
    for (int depth = 0; s->parent && depth < MAX_TREE_DEPTH; depth++) s = s->parent;
    return s;
}

void surface_origin(const struct surface *s, double *x, double *y) {
    double ox = 0, oy = 0;
    int depth = 0;
    for (; s->parent && depth < MAX_TREE_DEPTH; depth++) {
        ox += s->sub_x;
        oy += s->sub_y;
        s = s->parent;
    }
    int tx, ty;
    toplevel_origin(s, &tx, &ty);
    *x = ox + tx;
    *y = oy + ty;
}

/* x, y relative to s. Children above s first, then s, then those below it. */
static struct surface *tree_at(struct surface *s, double x, double y, double *sx, double *sy, int depth) {
    struct surface *child, *hit;
    if (depth > MAX_TREE_DEPTH) return NULL;
    wl_list_for_each_reverse(child, &s->children, child_link) {
        if (child->below_parent) continue;
        if ((hit = tree_at(child, x - child->sub_x, y - child->sub_y, sx, sy, depth + 1))) return hit;
    }
    int w, h;
    surface_size(s, &w, &h);
    if (s->has_content && x >= 0 && y >= 0 && x < w && y < h) {
        *sx = x;
        *sy = y;
        return s;
    }
    wl_list_for_each_reverse(child, &s->children, child_link) {
        if (!child->below_parent) continue;
        if ((hit = tree_at(child, x - child->sub_x, y - child->sub_y, sx, sy, depth + 1))) return hit;
    }
    return NULL;
}

struct surface *surface_at(double x, double y, double *sx, double *sy) {
    struct surface *s, *hit;
    wl_list_for_each_reverse(s, &g_comp.toplevels, toplevel_link) {
        if (!s->mapped) continue;
        int ox, oy;
        toplevel_origin(s, &ox, &oy);
        if ((hit = tree_at(s, x - ox, y - oy, sx, sy, 0))) return hit;
    }
    return NULL;
}

struct surface *topmost_toplevel(void) {
    struct surface *s;
    wl_list_for_each_reverse(s, &g_comp.toplevels, toplevel_link) if (s->mapped) return s;
    return NULL;
}

/* Every toplevel fills the output: the desktop runs in one, and other clients are shown one at a time. */
static void send_toplevel_configure(struct surface *s) {
    if (!s->xdg_toplevel || !s->xdg_surface) return;
    struct wl_array states;
    wl_array_init(&states);
    uint32_t *state = wl_array_add(&states, sizeof(uint32_t));
    if (state) *state = XDG_TOPLEVEL_STATE_ACTIVATED;
    state = wl_array_add(&states, sizeof(uint32_t));
    if (state) *state = s->fullscreen ? XDG_TOPLEVEL_STATE_FULLSCREEN : XDG_TOPLEVEL_STATE_MAXIMIZED;
    xdg_toplevel_send_configure(s->xdg_toplevel, g_comp.unit_width, g_comp.unit_height, &states);
    wl_array_release(&states);
    xdg_surface_send_configure(s->xdg_surface, wl_display_next_serial(g_comp.display));
}

void toplevels_configure(void) {
    struct surface *s;
    wl_list_for_each(s, &g_comp.toplevels, toplevel_link)
        if (s->xdg_toplevel && s->xdg_surface && s->initial_commit) send_toplevel_configure(s);
}

static void set_mapped(struct surface *s, int mapped) {
    if (s->mapped == mapped) return;
    s->mapped = mapped;
    if (mapped) {
        wl_list_remove(&s->toplevel_link);
        wl_list_insert(g_comp.toplevels.prev, &s->toplevel_link);
        seat_toplevel_mapped(s);
        /* wlroots' Wayland backend loses the size of a configure that comes while it commits its first frame. */
        int width = s->geometry[2], height = s->geometry[3];
        if (width <= 0) surface_size(s, &width, &height);
        if (width != g_comp.unit_width || height != g_comp.unit_height)
            send_toplevel_configure(s);
    }
    comp_schedule_render();
}

/* ---- commit */

static void release_texture(struct surface *s) {
    if (s->texture) g_comp.renderer.destroy(g_comp.renderer.data, s->texture);
    s->texture = NULL;
    s->has_content = 0;
    s->buffer_width = s->buffer_height = 0;
}

/* The buffer's pixels are copied, so it goes back to the client at once. */
static void take_buffer(struct surface *s, struct wl_resource *buffer) {
    if (!buffer) {
        s->has_content = 0;
        return;
    }
    struct wl_shm_buffer *shm = wl_shm_buffer_get(buffer);
    const uint8_t *pixel = shm ? NULL : pixel_of(buffer);
    int ok = 0;
    if (shm) {
        int w = wl_shm_buffer_get_width(shm), h = wl_shm_buffer_get_height(shm);
        wl_shm_buffer_begin_access(shm);
        ok = g_comp.renderer.upload(g_comp.renderer.data, &s->texture, wl_shm_buffer_get_data(shm), w, h,
                                    wl_shm_buffer_get_stride(shm), wl_shm_buffer_get_format(shm)) == 0;
        wl_shm_buffer_end_access(shm);
        if (ok) {
            s->buffer_width = w;
            s->buffer_height = h;
        }
    } else if (pixel) {
        ok = g_comp.renderer.upload(g_comp.renderer.data, &s->texture, pixel, 1, 1, 4,
                                    WL_SHM_FORMAT_ARGB8888) == 0;
        if (ok) s->buffer_width = s->buffer_height = 1;
    }
    s->has_content = ok;
    wl_buffer_send_release(buffer);
}

static void apply_state(struct surface *s) {
    struct surface_state *st = &s->pending;
    /* KWin's nested output takes a new scale without a new buffer size: it sizes its buffer on the next configure. */
    int rescaled = st->scale_set && st->scale != s->scale && s->xdg_toplevel && s->initial_commit;
    if (st->scale_set) s->scale = st->scale;
    if (st->src_set) memcpy(s->src, st->src, sizeof(s->src));
    if (st->dst_set) memcpy(s->dst, st->dst, sizeof(s->dst));
    if (st->geometry_set) memcpy(s->geometry, st->geometry, sizeof(s->geometry));
    if (st->attach) {
        struct wl_resource *buffer = st->buffer;
        wl_list_remove(&st->buffer_destroy.link);
        wl_list_init(&st->buffer_destroy.link);
        st->buffer = NULL;
        discard_feedback(&s->feedback);
        take_buffer(s, buffer);
    }
    st->attach = st->scale_set = st->src_set = st->dst_set = st->geometry_set = 0;
    wl_list_insert_list(s->frames.prev, &st->frames);
    wl_list_init(&st->frames);
    wl_list_insert_list(s->feedback.prev, &st->feedback);
    wl_list_init(&st->feedback);

    struct surface *child;
    wl_list_for_each(child, &s->children, child_link) {
        if (!child->sub_pending) continue;
        child->sub_x = child->pending_sub_x;
        child->sub_y = child->pending_sub_y;
        child->sub_pending = 0;
    }
    if (s->role == ROLE_TOPLEVEL && s->xdg_toplevel) set_mapped(s, s->has_content);
    if (rescaled) send_toplevel_configure(s);
    comp_schedule_render();
}

/* ---- wl_surface */

static void surface_destroy_req(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }

static void surface_attach(struct wl_client *c, struct wl_resource *r, struct wl_resource *buffer, int32_t x,
                           int32_t y) {
    struct surface *s = wl_resource_get_user_data(r);
    wl_list_remove(&s->pending.buffer_destroy.link);
    wl_list_init(&s->pending.buffer_destroy.link);
    s->pending.buffer = buffer;
    s->pending.attach = 1;
    if (buffer) wl_resource_add_destroy_listener(buffer, &s->pending.buffer_destroy);
}

static void surface_damage(struct wl_client *c, struct wl_resource *r, int32_t x, int32_t y, int32_t w,
                           int32_t h) {}

static void frame_resource_destroy(struct wl_resource *r) { wl_list_remove(wl_resource_get_link(r)); }

static void surface_frame(struct wl_client *c, struct wl_resource *r, uint32_t id) {
    struct surface *s = wl_resource_get_user_data(r);
    struct wl_resource *cb = wl_resource_create(c, &wl_callback_interface, 1, id);
    if (!cb) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(cb, NULL, NULL, frame_resource_destroy);
    wl_list_insert(s->pending.frames.prev, wl_resource_get_link(cb));
}

static void surface_set_region(struct wl_client *c, struct wl_resource *r, struct wl_resource *region) {}

static void surface_commit(struct wl_client *c, struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s->xdg_toplevel && !s->initial_commit) {
        s->initial_commit = 1;
        send_toplevel_configure(s);
    }
    apply_state(s);
}

static void surface_set_buffer_transform(struct wl_client *c, struct wl_resource *r, int32_t transform) {}

static void surface_set_buffer_scale(struct wl_client *c, struct wl_resource *r, int32_t scale) {
    struct surface *s = wl_resource_get_user_data(r);
    if (scale < 1) {
        wl_resource_post_error(r, WL_SURFACE_ERROR_INVALID_SCALE, "scale %d", scale);
        return;
    }
    s->pending.scale = scale;
    s->pending.scale_set = 1;
}

static void surface_offset(struct wl_client *c, struct wl_resource *r, int32_t x, int32_t y) {}

static const struct wl_surface_interface surface_impl = {
    .destroy = surface_destroy_req,
    .attach = surface_attach,
    .damage = surface_damage,
    .frame = surface_frame,
    .set_opaque_region = surface_set_region,
    .set_input_region = surface_set_region,
    .commit = surface_commit,
    .set_buffer_transform = surface_set_buffer_transform,
    .set_buffer_scale = surface_set_buffer_scale,
    .damage_buffer = surface_damage,
    .offset = surface_offset,
};

static void detach_from_parent(struct surface *s) {
    if (!s->parent) return;
    wl_list_remove(&s->child_link);
    wl_list_init(&s->child_link);
    s->parent = NULL;
}

static void surface_resource_destroy(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    seat_surface_gone(s);
    struct surface *child, *tmp;
    wl_list_for_each_safe(child, tmp, &s->children, child_link) detach_from_parent(child);
    detach_from_parent(s);
    if (s->xdg_toplevel) wl_resource_set_user_data(s->xdg_toplevel, NULL);
    if (s->xdg_surface) wl_resource_set_user_data(s->xdg_surface, NULL);
    if (s->subsurface) wl_resource_set_user_data(s->subsurface, NULL);
    if (s->viewport) wl_resource_set_user_data(s->viewport, NULL);
    wl_list_remove(&s->toplevel_link);
    wl_list_remove(&s->link);
    wl_list_remove(&s->pending.buffer_destroy.link);
    destroy_all(&s->pending.frames);
    destroy_all(&s->frames);
    discard_feedback(&s->pending.feedback);
    discard_feedback(&s->feedback);
    release_texture(s);
    free(s);
    comp_schedule_render();
}

/* ---- wl_region: input and opaque regions are not used */

static void region_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void region_rect(struct wl_client *c, struct wl_resource *r, int32_t x, int32_t y, int32_t w, int32_t h) {}
static const struct wl_region_interface region_impl = {
    .destroy = region_destroy, .add = region_rect, .subtract = region_rect,
};

/* ---- wl_compositor */

static void compositor_create_surface(struct wl_client *c, struct wl_resource *r, uint32_t id) {
    struct surface *s = calloc(1, sizeof(*s));
    if (s) s->resource = wl_resource_create(c, &wl_surface_interface, wl_resource_get_version(r), id);
    if (!s || !s->resource) {
        free(s);
        wl_client_post_no_memory(c);
        return;
    }
    state_init(&s->pending);
    s->scale = 1;
    s->src[2] = -1;
    s->dst[0] = -1;
    wl_list_init(&s->frames);
    wl_list_init(&s->feedback);
    wl_list_init(&s->toplevel_link);
    wl_list_init(&s->children);
    wl_list_init(&s->child_link);
    wl_list_insert(&g_comp.surfaces, &s->link);
    wl_resource_set_implementation(s->resource, &surface_impl, s, surface_resource_destroy);
}

static void compositor_create_region(struct wl_client *c, struct wl_resource *r, uint32_t id) {
    struct wl_resource *region = wl_resource_create(c, &wl_region_interface, 1, id);
    if (!region) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(region, &region_impl, NULL, NULL);
}

static const struct wl_compositor_interface compositor_impl = {
    .create_surface = compositor_create_surface,
    .create_region = compositor_create_region,
};

static void bind_compositor(struct wl_client *c, void *data, uint32_t version, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wl_compositor_interface, (int)version, id);
    if (!r) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(r, &compositor_impl, NULL, NULL);
}

/* ---- wl_subcompositor */

static void subsurface_destroy_req(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }

static void subsurface_set_position(struct wl_client *c, struct wl_resource *r, int32_t x, int32_t y) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    s->pending_sub_x = x;
    s->pending_sub_y = y;
    s->sub_pending = 1;
}

static void restack(struct wl_resource *r, struct surface *sibling, int above) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s || !s->parent) return;
    if (!sibling || sibling == s || (sibling != s->parent && sibling->parent != s->parent)) {
        wl_resource_post_error(r, WL_SUBSURFACE_ERROR_BAD_SURFACE, "not the parent or a sibling");
        return;
    }
    if (sibling == s->parent) {
        s->below_parent = !above;
        wl_list_remove(&s->child_link);
        if (above) wl_list_insert(&s->parent->children, &s->child_link);
        else wl_list_insert(s->parent->children.prev, &s->child_link);
    } else {
        s->below_parent = sibling->below_parent;
        wl_list_remove(&s->child_link);
        if (above) wl_list_insert(&sibling->child_link, &s->child_link);
        else wl_list_insert(sibling->child_link.prev, &s->child_link);
    }
}

static void subsurface_place_above(struct wl_client *c, struct wl_resource *r, struct wl_resource *sibling) {
    restack(r, surface_from_resource(sibling), 1);
}

static void subsurface_place_below(struct wl_client *c, struct wl_resource *r, struct wl_resource *sibling) {
    restack(r, surface_from_resource(sibling), 0);
}

/* Sub-surfaces always take their state at their own commit, as if desynchronized. */
static void subsurface_set_sync(struct wl_client *c, struct wl_resource *r) {}

static const struct wl_subsurface_interface subsurface_impl = {
    .destroy = subsurface_destroy_req,
    .set_position = subsurface_set_position,
    .place_above = subsurface_place_above,
    .place_below = subsurface_place_below,
    .set_sync = subsurface_set_sync,
    .set_desync = subsurface_set_sync,
};

static void subsurface_resource_destroy(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s || s->subsurface != r) return;
    detach_from_parent(s);
    s->subsurface = NULL;
    s->role = ROLE_NONE;
    comp_schedule_render();
}

static void subcompositor_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }

static int is_ancestor(const struct surface *maybe, const struct surface *of) {
    for (const struct surface *p = of; p; p = p->parent) if (p == maybe) return 1;
    return 0;
}

static void subcompositor_get_subsurface(struct wl_client *c, struct wl_resource *r, uint32_t id,
                                         struct wl_resource *surface, struct wl_resource *parent) {
    struct surface *s = wl_resource_get_user_data(surface);
    struct surface *p = wl_resource_get_user_data(parent);
    if (s->role != ROLE_NONE && s->role != ROLE_SUBSURFACE) {
        wl_resource_post_error(r, WL_SUBCOMPOSITOR_ERROR_BAD_SURFACE, "surface has another role");
        return;
    }
    if (s->subsurface) {
        wl_resource_post_error(r, WL_SUBCOMPOSITOR_ERROR_BAD_SURFACE, "surface is a sub-surface already");
        return;
    }
    if (is_ancestor(s, p)) {
        wl_resource_post_error(r, WL_SUBCOMPOSITOR_ERROR_BAD_PARENT, "parent is the surface or its child");
        return;
    }
    struct wl_resource *sub = wl_resource_create(c, &wl_subsurface_interface, wl_resource_get_version(r), id);
    if (!sub) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(sub, &subsurface_impl, s, subsurface_resource_destroy);
    detach_from_parent(s);
    s->role = ROLE_SUBSURFACE;
    s->subsurface = sub;
    s->parent = p;
    s->below_parent = 0;
    s->sub_x = s->sub_y = 0;
    wl_list_insert(p->children.prev, &s->child_link);
}

static const struct wl_subcompositor_interface subcompositor_impl = {
    .destroy = subcompositor_destroy,
    .get_subsurface = subcompositor_get_subsurface,
};

static void bind_subcompositor(struct wl_client *c, void *data, uint32_t version, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wl_subcompositor_interface, (int)version, id);
    if (!r) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(r, &subcompositor_impl, NULL, NULL);
}

/* ---- wp_viewporter */

static void viewport_destroy_req(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }

static void viewport_set_source(struct wl_client *c, struct wl_resource *r, wl_fixed_t x, wl_fixed_t y,
                                wl_fixed_t w, wl_fixed_t h) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) {
        wl_resource_post_error(r, WP_VIEWPORT_ERROR_NO_SURFACE, "surface is gone");
        return;
    }
    float v[4] = {(float)wl_fixed_to_double(x), (float)wl_fixed_to_double(y), (float)wl_fixed_to_double(w),
                  (float)wl_fixed_to_double(h)};
    int unset = v[0] == -1 && v[1] == -1 && v[2] == -1 && v[3] == -1;
    if (!unset && (v[0] < 0 || v[1] < 0 || v[2] <= 0 || v[3] <= 0)) {
        wl_resource_post_error(r, WP_VIEWPORT_ERROR_BAD_VALUE, "bad source rectangle");
        return;
    }
    memcpy(s->pending.src, v, sizeof(v));
    s->pending.src_set = 1;
}

static void viewport_set_destination(struct wl_client *c, struct wl_resource *r, int32_t w, int32_t h) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) {
        wl_resource_post_error(r, WP_VIEWPORT_ERROR_NO_SURFACE, "surface is gone");
        return;
    }
    if (!(w == -1 && h == -1) && (w <= 0 || h <= 0)) {
        wl_resource_post_error(r, WP_VIEWPORT_ERROR_BAD_VALUE, "bad destination size");
        return;
    }
    s->pending.dst[0] = w;
    s->pending.dst[1] = h;
    s->pending.dst_set = 1;
}

static const struct wp_viewport_interface viewport_impl = {
    .destroy = viewport_destroy_req,
    .set_source = viewport_set_source,
    .set_destination = viewport_set_destination,
};

static void viewport_resource_destroy(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    s->viewport = NULL;
    s->pending.src[0] = s->pending.src[1] = s->pending.src[2] = s->pending.src[3] = -1;
    s->pending.dst[0] = s->pending.dst[1] = -1;
    s->pending.src_set = s->pending.dst_set = 1;
}

static void viewporter_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }

static void viewporter_get_viewport(struct wl_client *c, struct wl_resource *r, uint32_t id,
                                    struct wl_resource *surface) {
    struct surface *s = wl_resource_get_user_data(surface);
    if (s->viewport) {
        wl_resource_post_error(r, WP_VIEWPORTER_ERROR_VIEWPORT_EXISTS, "surface has a viewport");
        return;
    }
    struct wl_resource *vp = wl_resource_create(c, &wp_viewport_interface, 1, id);
    if (!vp) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(vp, &viewport_impl, s, viewport_resource_destroy);
    s->viewport = vp;
}

static const struct wp_viewporter_interface viewporter_impl = {
    .destroy = viewporter_destroy,
    .get_viewport = viewporter_get_viewport,
};

static void bind_viewporter(struct wl_client *c, void *data, uint32_t version, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wp_viewporter_interface, (int)version, id);
    if (!r) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(r, &viewporter_impl, NULL, NULL);
}

/* ---- wp_presentation */

static void presentation_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }

static void presentation_feedback(struct wl_client *c, struct wl_resource *r, struct wl_resource *surface,
                                  uint32_t id) {
    struct surface *s = wl_resource_get_user_data(surface);
    struct wl_resource *fb = wl_resource_create(c, &wp_presentation_feedback_interface, 1, id);
    if (!fb) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(fb, NULL, NULL, frame_resource_destroy);
    wl_list_insert(s->pending.feedback.prev, wl_resource_get_link(fb));
}

static const struct wp_presentation_interface presentation_impl = {
    .destroy = presentation_destroy,
    .feedback = presentation_feedback,
};

static void bind_presentation(struct wl_client *c, void *data, uint32_t version, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wp_presentation_interface, (int)version, id);
    if (!r) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(r, &presentation_impl, NULL, NULL);
    wp_presentation_send_clock_id(r, CLOCK_MONOTONIC);
}

/* ---- xdg-shell. Popups are dismissed at once: menus are drawn inside the desktop's own compositor. */

static void xdg_toplevel_destroy_req(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void xdg_toplevel_set_parent(struct wl_client *c, struct wl_resource *r, struct wl_resource *parent) {}
static void xdg_toplevel_set_string(struct wl_client *c, struct wl_resource *r, const char *value) {}
static void xdg_toplevel_show_menu(struct wl_client *c, struct wl_resource *r, struct wl_resource *seat,
                                   uint32_t serial, int32_t x, int32_t y) {}
static void xdg_toplevel_move(struct wl_client *c, struct wl_resource *r, struct wl_resource *seat,
                              uint32_t serial) {}
static void xdg_toplevel_resize(struct wl_client *c, struct wl_resource *r, struct wl_resource *seat,
                                uint32_t serial, uint32_t edges) {}
static void xdg_toplevel_set_size(struct wl_client *c, struct wl_resource *r, int32_t w, int32_t h) {}
static void xdg_toplevel_noop(struct wl_client *c, struct wl_resource *r) {}

static void set_fullscreen(struct wl_resource *r, int on) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s || s->fullscreen == on) return;
    s->fullscreen = on;
    if (s->initial_commit) send_toplevel_configure(s);
}

static void xdg_toplevel_set_fullscreen(struct wl_client *c, struct wl_resource *r, struct wl_resource *output) {
    set_fullscreen(r, 1);
}

static void xdg_toplevel_unset_fullscreen(struct wl_client *c, struct wl_resource *r) { set_fullscreen(r, 0); }

static const struct xdg_toplevel_interface xdg_toplevel_impl = {
    .destroy = xdg_toplevel_destroy_req,
    .set_parent = xdg_toplevel_set_parent,
    .set_title = xdg_toplevel_set_string,
    .set_app_id = xdg_toplevel_set_string,
    .show_window_menu = xdg_toplevel_show_menu,
    .move = xdg_toplevel_move,
    .resize = xdg_toplevel_resize,
    .set_max_size = xdg_toplevel_set_size,
    .set_min_size = xdg_toplevel_set_size,
    .set_maximized = xdg_toplevel_noop,
    .unset_maximized = xdg_toplevel_noop,
    .set_fullscreen = xdg_toplevel_set_fullscreen,
    .unset_fullscreen = xdg_toplevel_unset_fullscreen,
    .set_minimized = xdg_toplevel_noop,
};

static void xdg_toplevel_resource_destroy(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s || s->xdg_toplevel != r) return;
    set_mapped(s, 0);
    seat_surface_gone(s);
    wl_list_remove(&s->toplevel_link);
    wl_list_init(&s->toplevel_link);
    s->xdg_toplevel = NULL;
    s->initial_commit = 0;
}

static void xdg_surface_destroy_req(struct wl_client *c, struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s && s->xdg_toplevel) {
        wl_resource_post_error(r, XDG_SURFACE_ERROR_DEFUNCT_ROLE_OBJECT, "the toplevel is still there");
        return;
    }
    wl_resource_destroy(r);
}

static void xdg_surface_get_toplevel(struct wl_client *c, struct wl_resource *r, uint32_t id) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s && s->role != ROLE_NONE && s->role != ROLE_TOPLEVEL) {
        wl_resource_post_error(r, XDG_WM_BASE_ERROR_ROLE, "surface has another role");
        return;
    }
    if (s && s->xdg_toplevel) {
        wl_resource_post_error(r, XDG_SURFACE_ERROR_ALREADY_CONSTRUCTED, "surface has a toplevel already");
        return;
    }
    struct wl_resource *tl = wl_resource_create(c, &xdg_toplevel_interface, wl_resource_get_version(r), id);
    if (!tl) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(tl, &xdg_toplevel_impl, s, xdg_toplevel_resource_destroy);
    if (!s) return;
    s->role = ROLE_TOPLEVEL;
    s->xdg_toplevel = tl;
    s->initial_commit = 0;
    wl_list_remove(&s->toplevel_link);
    wl_list_insert(g_comp.toplevels.prev, &s->toplevel_link);
}

static void popup_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void popup_grab(struct wl_client *c, struct wl_resource *r, struct wl_resource *seat, uint32_t serial) {}
static void popup_reposition(struct wl_client *c, struct wl_resource *r, struct wl_resource *positioner,
                             uint32_t token) {}
static const struct xdg_popup_interface popup_impl = {
    .destroy = popup_destroy, .grab = popup_grab, .reposition = popup_reposition,
};

static void xdg_surface_get_popup(struct wl_client *c, struct wl_resource *r, uint32_t id,
                                  struct wl_resource *parent, struct wl_resource *positioner) {
    struct wl_resource *p = wl_resource_create(c, &xdg_popup_interface, wl_resource_get_version(r), id);
    if (!p) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(p, &popup_impl, NULL, NULL);
    xdg_popup_send_popup_done(p);
}

static void xdg_surface_set_geometry(struct wl_client *c, struct wl_resource *r, int32_t x, int32_t y,
                                     int32_t w, int32_t h) {
    if (w <= 0 || h <= 0) {
        wl_resource_post_error(r, XDG_SURFACE_ERROR_INVALID_SIZE, "geometry %dx%d", w, h);
        return;
    }
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    s->pending.geometry[0] = x;
    s->pending.geometry[1] = y;
    s->pending.geometry[2] = w;
    s->pending.geometry[3] = h;
    s->pending.geometry_set = 1;
}
static void xdg_surface_ack_configure(struct wl_client *c, struct wl_resource *r, uint32_t serial) {}

static const struct xdg_surface_interface xdg_surface_impl = {
    .destroy = xdg_surface_destroy_req,
    .get_toplevel = xdg_surface_get_toplevel,
    .get_popup = xdg_surface_get_popup,
    .set_window_geometry = xdg_surface_set_geometry,
    .ack_configure = xdg_surface_ack_configure,
};

static void xdg_surface_resource_destroy(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s) s->xdg_surface = NULL;
}

static void positioner_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void positioner_i32x2(struct wl_client *c, struct wl_resource *r, int32_t a, int32_t b) {}
static void positioner_rect(struct wl_client *c, struct wl_resource *r, int32_t x, int32_t y, int32_t w,
                            int32_t h) {}
static void positioner_u32(struct wl_client *c, struct wl_resource *r, uint32_t v) {}
static void positioner_noop(struct wl_client *c, struct wl_resource *r) {}
static const struct xdg_positioner_interface positioner_impl = {
    .destroy = positioner_destroy,
    .set_size = positioner_i32x2,
    .set_anchor_rect = positioner_rect,
    .set_anchor = positioner_u32,
    .set_gravity = positioner_u32,
    .set_constraint_adjustment = positioner_u32,
    .set_offset = positioner_i32x2,
    .set_reactive = positioner_noop,
    .set_parent_size = positioner_i32x2,
    .set_parent_configure = positioner_u32,
};

static void wm_base_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }

static void wm_base_create_positioner(struct wl_client *c, struct wl_resource *r, uint32_t id) {
    struct wl_resource *p = wl_resource_create(c, &xdg_positioner_interface, wl_resource_get_version(r), id);
    if (!p) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(p, &positioner_impl, NULL, NULL);
}

static void wm_base_get_xdg_surface(struct wl_client *c, struct wl_resource *r, uint32_t id,
                                    struct wl_resource *surface) {
    struct surface *s = wl_resource_get_user_data(surface);
    if (s->xdg_surface) {
        wl_resource_post_error(r, XDG_WM_BASE_ERROR_ROLE, "surface has an xdg_surface");
        return;
    }
    struct wl_resource *xs = wl_resource_create(c, &xdg_surface_interface, wl_resource_get_version(r), id);
    if (!xs) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(xs, &xdg_surface_impl, s, xdg_surface_resource_destroy);
    s->xdg_surface = xs;
}

static void wm_base_pong(struct wl_client *c, struct wl_resource *r, uint32_t serial) {}

static const struct xdg_wm_base_interface wm_base_impl = {
    .destroy = wm_base_destroy,
    .create_positioner = wm_base_create_positioner,
    .get_xdg_surface = wm_base_get_xdg_surface,
    .pong = wm_base_pong,
};

static void bind_wm_base(struct wl_client *c, void *data, uint32_t version, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &xdg_wm_base_interface, (int)version, id);
    if (!r) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(r, &wm_base_impl, NULL, NULL);
}

void surface_globals_init(struct wl_display *display) {
    wl_global_create(display, &wl_compositor_interface, 6, NULL, bind_compositor);
    wl_global_create(display, &wl_subcompositor_interface, 1, NULL, bind_subcompositor);
    wl_global_create(display, &wp_viewporter_interface, 1, NULL, bind_viewporter);
    wl_global_create(display, &wp_presentation_interface, 1, NULL, bind_presentation);
    wl_global_create(display, &xdg_wm_base_interface, 3, NULL, bind_wm_base);
    wl_global_create(display, &wp_single_pixel_buffer_manager_v1_interface, 1, NULL, bind_pixel_manager);
}

/* ---- drawing */

struct draw_list {
    struct comp_draw_item *items;
    int count, capacity;
};

static void add_item(struct draw_list *dl, struct surface *s, int x, int y) {
    if (!s->has_content || !s->texture) return;
    if (dl->count == dl->capacity) {
        int capacity = dl->capacity ? dl->capacity * 2 : 16;
        struct comp_draw_item *items = realloc(dl->items, (size_t)capacity * sizeof(*items));
        if (!items) return;
        dl->items = items;
        dl->capacity = capacity;
    }
    int w, h;
    surface_size(s, &w, &h);
    struct comp_draw_item *it = &dl->items[dl->count++];
    it->texture = s->texture;
    it->x = comp_pixels(x);
    it->y = comp_pixels(y);
    /* From the far edge, so that neighbours meet without a gap. */
    it->width = comp_pixels(x + w) - it->x;
    it->height = comp_pixels(y + h) - it->y;
    if (s->src[2] > 0) {
        it->src_x = s->src[0] * (float)s->scale;
        it->src_y = s->src[1] * (float)s->scale;
        it->src_width = s->src[2] * (float)s->scale;
        it->src_height = s->src[3] * (float)s->scale;
    } else {
        it->src_x = it->src_y = 0;
        it->src_width = (float)s->buffer_width;
        it->src_height = (float)s->buffer_height;
    }
}

static void add_tree(struct draw_list *dl, struct surface *s, int x, int y, int depth) {
    struct surface *child;
    if (depth > 32) return;
    wl_list_for_each(child, &s->children, child_link)
        if (child->below_parent) add_tree(dl, child, x + child->sub_x, y + child->sub_y, depth + 1);
    add_item(dl, s, x, y);
    wl_list_for_each(child, &s->children, child_link)
        if (!child->below_parent) add_tree(dl, child, x + child->sub_x, y + child->sub_y, depth + 1);
}

static void send_presented(struct wl_resource *fb, const struct timespec *t) {
    struct wl_client *client = wl_resource_get_client(fb);
    struct wl_list *outputs = comp_client_outputs(client);
    struct wl_resource *output;
    if (outputs) wl_resource_for_each(output, outputs) wp_presentation_feedback_send_sync_output(fb, output);
    uint64_t sec = (uint64_t)t->tv_sec;
    wp_presentation_feedback_send_presented(fb, (uint32_t)(sec >> 32), (uint32_t)sec, (uint32_t)t->tv_nsec,
                                            (uint32_t)(1000000000000ull / (uint64_t)g_comp.refresh_mhz), 0, 0, 0);
    wl_resource_destroy(fb);
}

void surfaces_render(void) {
    struct draw_list dl = {0};
    struct surface *s;
    wl_list_for_each(s, &g_comp.toplevels, toplevel_link) {
        if (!s->mapped) continue;
        int x, y;
        toplevel_origin(s, &x, &y);
        add_tree(&dl, s, x, y, 0);
    }
    struct comp_draw_item cursor;
    int items = dl.count;
    if (seat_cursor_item(&cursor)) {
        struct comp_draw_item *grown = realloc(dl.items, (size_t)(dl.count + 1) * sizeof(*grown));
        if (grown) {
            dl.items = grown;
            dl.items[items++] = cursor;
        }
    }
    int shown = g_comp.renderer.draw(g_comp.renderer.data, dl.items, items);
    free(dl.items);
    /* Without a window nothing is shown: holding frame callbacks back pauses clients until there is one. */
    if (!shown) return;

    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    uint32_t ms = (uint32_t)((int64_t)now.tv_sec * 1000 + now.tv_nsec / 1000000);
    wl_list_for_each(s, &g_comp.surfaces, link) {
        struct wl_resource *r, *tmp;
        wl_resource_for_each_safe(r, tmp, &s->frames) {
            wl_callback_send_done(r, ms);
            wl_resource_destroy(r);
        }
        wl_resource_for_each_safe(r, tmp, &s->feedback) {
            if (s->has_content) send_presented(r, &now);
            else {
                wp_presentation_feedback_send_discarded(r);
                wl_resource_destroy(r);
            }
        }
    }
}
