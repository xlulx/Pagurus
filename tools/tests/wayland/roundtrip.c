// SPDX-License-Identifier: GPL-3.0-or-later
// A server with wl_shm in one thread, a client in another: the client must see wl_shm and its formats. Requests
// and events both go through libffi (wl_closure_invoke). Expects XDG_RUNTIME_DIR to be set.
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <string.h>
#include <wayland-client.h>
#include <wayland-server.h>

static struct wl_display *server;
static atomic_bool stop;

static void *serve(void *arg) {
    struct wl_event_loop *loop = wl_display_get_event_loop(server);
    while (!atomic_load(&stop)) {
        wl_event_loop_dispatch(loop, 50);
        wl_display_flush_clients(server);
    }
    return NULL;
}

struct seen {
    int shm;
    int formats;
    struct wl_shm *bound;
};

static void shm_format(void *data, struct wl_shm *shm, uint32_t format) {
    ((struct seen *)data)->formats++;
}

static const struct wl_shm_listener shm_listener = {.format = shm_format};

static void global(void *data, struct wl_registry *registry, uint32_t name, const char *interface,
                   uint32_t version) {
    struct seen *seen = data;
    if (strcmp(interface, wl_shm_interface.name) == 0) {
        seen->shm++;
        seen->bound = wl_registry_bind(registry, name, &wl_shm_interface, 1);
        wl_shm_add_listener(seen->bound, &shm_listener, seen);
    }
}

static void global_remove(void *data, struct wl_registry *registry, uint32_t name) {}

static const struct wl_registry_listener registry_listener = {.global = global, .global_remove = global_remove};

int main(void) {
    server = wl_display_create();
    if (!server || wl_display_init_shm(server) != 0) return fprintf(stderr, "server setup failed\n"), 1;
    const char *socket = wl_display_add_socket_auto(server);
    if (!socket) return fprintf(stderr, "add_socket failed\n"), 1;
    pthread_t thread;
    pthread_create(&thread, NULL, serve, NULL);

    struct wl_display *client = wl_display_connect(socket);
    if (!client) return fprintf(stderr, "connect failed\n"), 1;
    struct seen seen = {0};
    struct wl_registry *registry = wl_display_get_registry(client);
    wl_registry_add_listener(registry, &registry_listener, &seen);
    wl_display_roundtrip(client);
    wl_display_roundtrip(client);
    if (seen.bound) wl_shm_destroy(seen.bound);
    wl_registry_destroy(registry);
    wl_display_disconnect(client);

    atomic_store(&stop, true);
    pthread_join(thread, NULL);
    wl_display_destroy(server);
    printf("wl_shm %d formats %d\n", seen.shm, seen.formats);
    return seen.shm == 1 && seen.formats >= 2 ? 0 : 1;
}
