# SPDX-License-Identifier: GPL-3.0-or-later
"""A Wayland window with a text field (text-input-v3), for test_compositor.py: it prints what an input method does
to the field, a line each: "enter", "preedit TEXT", "commit TEXT", "done". It answers each done with a commit.

Usage: python3 text_field_client.py PAGURUS_INPUT PURPOSE (in WAYLAND_DISPLAY; PAGURUS_INPUT, whose Wayland client
it borrows; PURPOSE, text-input-v3's content purpose of the field).
"""
import importlib.machinery
import importlib.util
import os
import struct
import sys

loader = importlib.machinery.SourceFileLoader("pagurus_input", sys.argv[1])
spec = importlib.util.spec_from_loader("pagurus_input", loader)
pagurus_input = importlib.util.module_from_spec(spec)
loader.exec_module(pagurus_input)

SIZE = 64
ARGB8888 = 0


def text(body, at=0):
    """A nullable string argument at at, as text."""
    (length,) = struct.unpack_from("<I", body, at)
    return body[at + 4:at + 4 + length - 1].decode() if length else ""


def main():
    purpose = int(sys.argv[2])
    runtime = os.environ["XDG_RUNTIME_DIR"]
    wayland = pagurus_input.Wayland(os.path.join(runtime, os.environ["WAYLAND_DISPLAY"]))
    wayland.roundtrip()
    compositor = wayland.bind("wl_compositor", 4)
    shm = wayland.bind("wl_shm", 1)
    wm_base = wayland.bind("xdg_wm_base", 1)
    seat = wayland.bind("wl_seat", 1)
    manager = wayland.bind("zwp_text_input_manager_v3", 1)

    def say(line):
        print(line, flush=True)

    wayland.handlers[wm_base] = lambda opcode, body: wayland.send(wm_base, 3, body[:4])
    surface = wayland.new_id()
    wayland.send(compositor, 0, struct.pack("<I", surface))
    xdg_surface = wayland.new_id()
    wayland.send(wm_base, 2, struct.pack("<II", xdg_surface, surface))
    toplevel = wayland.new_id()
    wayland.send(xdg_surface, 1, struct.pack("<I", toplevel))
    wayland.send(toplevel, 2, wayland.string("text field"))
    wayland.send(surface, 6, b"")

    fd = os.memfd_create("text-field", os.MFD_CLOEXEC)
    os.ftruncate(fd, SIZE * SIZE * 4)
    pool = wayland.new_id()
    wayland.send(shm, 0, struct.pack("<II", pool, SIZE * SIZE * 4), [fd])
    buffer = wayland.new_id()
    wayland.send(pool, 0, struct.pack("<IiiiiI", buffer, 0, SIZE, SIZE, SIZE * 4, ARGB8888))

    def configured(opcode, body):
        wayland.send(xdg_surface, 4, body[:4])
        wayland.send(surface, 1, struct.pack("<Iii", buffer, 0, 0))
        wayland.send(surface, 2, struct.pack("<iiii", 0, 0, SIZE, SIZE))
        wayland.send(surface, 6, b"")

    wayland.handlers[xdg_surface] = configured

    field = wayland.new_id()
    wayland.send(manager, 1, struct.pack("<II", field, seat))

    def field_event(opcode, body):
        if opcode == 0:
            say("enter")
            wayland.send(field, 1, b"")
            wayland.send(field, 5, struct.pack("<II", 0, purpose))
            wayland.send(field, 7, b"")
        elif opcode == 2:
            say("preedit " + text(body))
        elif opcode == 3:
            say("commit " + text(body))
        elif opcode == 5:
            say("done")
            # As GTK does, it answers with its state; the compositor then tells the input method (done).
            wayland.send(field, 7, b"")

    wayland.handlers[field] = field_event
    while True:
        wayland.dispatch()


if __name__ == "__main__":
    try:
        main()
    except (ConnectionError, OSError):
        pass
