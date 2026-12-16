# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for guest/bin/pagurus-input, run on the host: its messages and keymaps (typing into labwc is tested in
test_compositor.py)."""
import ctypes
import ctypes.util
import importlib.machinery
import importlib.util
import re
import struct
import subprocess
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
SCRIPT = ROOT / "guest" / "bin" / "pagurus-input"
DESKTOP_INPUT = ROOT / "desktop" / "src" / "main" / "kotlin" / "DesktopInput.kt"
loader = importlib.machinery.SourceFileLoader("pagurus_input", str(SCRIPT))
spec = importlib.util.spec_from_loader("pagurus_input", loader)
pagurus_input = importlib.util.module_from_spec(spec)
loader.exec_module(pagurus_input)


def message(kind, modifiers, body):
    payload = struct.pack("<I", modifiers) + body
    return kind + struct.pack("<I", len(payload)) + payload


class InputScriptTest(unittest.TestCase):
    def test_syntax(self):
        subprocess.run(["python3", "-m", "py_compile", str(SCRIPT)], check=True)

    def test_messages_are_read_whole(self):
        data = message(b"T", 0, "ğ".encode()) + message(b"K", 4, struct.pack("<I", 28))
        messages, rest = pagurus_input.read_messages(data[:-3])
        self.assertEqual(messages, [(b"T", struct.pack("<I", 0) + "ğ".encode())])
        messages, rest = pagurus_input.read_messages(rest + data[-3:])
        self.assertEqual(messages, [(b"K", struct.pack("<II", 4, 28))])
        self.assertEqual(rest, b"")

    def test_text_is_typed_character_by_character_with_its_modifiers(self):
        strokes = pagurus_input.strokes(b"T", struct.pack("<I", 4) + "a\nü😀".encode())
        self.assertEqual(strokes, [(4, "a"), (4, 28), (4, "ü"), (4, "😀")])

    def test_a_key_is_typed_by_code(self):
        self.assertEqual(pagurus_input.strokes(b"K", struct.pack("<II", 1, 103)), [(1, 103)])

    def test_bad_messages_are_refused(self):
        for kind, payload in [(b"K", struct.pack("<II", 0, 30)), (b"K", b"\0\0"), (b"X", struct.pack("<I", 0)),
                              (b"T", struct.pack("<I", 0) + b"\xff")]:
            with self.assertRaises(ValueError, msg=(kind, payload)):
                pagurus_input.strokes(kind, payload)

    def test_the_keyboard_reuses_and_replaces_character_keys(self):
        uploads = []
        keyboard = pagurus_input.Keyboard.__new__(pagurus_input.Keyboard)
        keyboard.characters = []
        keyboard.upload = lambda characters: (uploads.append(list(characters)),
                                              setattr(keyboard, "characters", list(characters)))
        first = keyboard.code_of("a")
        self.assertEqual((first, keyboard.code_of("a"), keyboard.code_of(28)), (192, 192, 28))
        self.assertEqual(len(uploads), 1)
        slots = pagurus_input.LAST_CHAR_KEY - pagurus_input.FIRST_CHAR_KEY + 1
        for index in range(slots - 1):
            keyboard.code_of(chr(0x100 + index))
        self.assertEqual(len(keyboard.characters), slots)
        self.assertEqual(keyboard.code_of("z"), 192)
        self.assertEqual(keyboard.characters, ["z"])

    def input_method(self):
        """An input method on a fake Wayland: what it sends, and what it tells the app."""
        sent, told = [], []

        class FakeWayland:
            handlers = {}
            string = staticmethod(pagurus_input.Wayland.string)

            def bind(self, interface, version):
                return 10

            def new_id(self):
                return 11

            def send(self, obj, opcode, payload, fds=()):
                sent.append((obj, opcode, payload))

        method = pagurus_input.InputMethod(FakeWayland(), 3, told.append)
        sent.clear()
        return method, sent, told

    def test_the_input_method_tells_the_app_of_text_fields_once_done(self):
        method, sent, told = self.input_method()
        method.event(method.ACTIVATE, b"")
        method.event(method.CONTENT_TYPE, struct.pack("<II", 2, 8))
        self.assertEqual(told, [])
        method.event(method.DONE, b"")
        self.assertEqual(told, [b"F" + struct.pack("<IIII", 12, 1, 2, 8)])
        self.assertTrue(method.active)
        method.event(method.DONE, b"")
        self.assertEqual(len(told), 1)
        method.event(method.DEACTIVATE, b"")
        method.event(method.ACTIVATE, b"")
        method.event(method.CONTENT_TYPE, struct.pack("<II", 2, 8))
        method.event(method.DONE, b"")
        self.assertEqual(told[-1], b"F" + struct.pack("<IIII", 12, 2, 2, 8))
        method.event(method.DEACTIVATE, b"")
        method.event(method.DONE, b"")
        self.assertEqual(told[-1], b"N" + struct.pack("<I", 0))
        self.assertFalse(method.active)

    def test_text_goes_only_into_the_text_field_it_was_for_with_the_last_serial(self):
        method, sent, _ = self.input_method()
        keyboard = type("Keyboard", (), {"typed": [], "type": lambda self, strokes: self.typed.extend(strokes)})()
        field = lambda number, text: struct.pack("<I", number) + text.encode()
        pagurus_input.handle(b"C", field(0, "hi"), keyboard, method)
        method.event(method.ACTIVATE, b"")
        method.event(method.DONE, b"")
        method.event(method.DONE, b"")
        pagurus_input.handle(b"P", field(1, "é"), keyboard, method)
        pagurus_input.handle(b"C", field(1, "hi"), keyboard, method)
        pagurus_input.handle(b"C", field(2, "no"), keyboard, method)
        self.assertEqual(sent, [
            (11, 1, pagurus_input.Wayland.string("é") + struct.pack("<ii", 2, 2)), (11, 3, struct.pack("<I", 2)),
            (11, 0, pagurus_input.Wayland.string("hi")), (11, 3, struct.pack("<I", 2))])
        method.event(method.DEACTIVATE, b"")
        method.event(method.DONE, b"")
        pagurus_input.handle(b"C", field(1, "late"), keyboard, method)
        self.assertEqual((len(sent), keyboard.typed), (4, []))

    def test_text_too_long_for_one_request_is_split_or_cut_short(self):
        method, sent, _ = self.input_method()
        method.event(method.ACTIVATE, b"")
        method.event(method.DONE, b"")
        method.commit("a" * 3999 + "é" + "b")
        method.compose("é" * 2001)
        strings = [body for _, opcode, body in sent if opcode in (0, 1)]
        self.assertEqual(strings[:2], [pagurus_input.Wayland.string("a" * 3999), pagurus_input.Wayland.string("éb")])
        self.assertEqual(strings[2], pagurus_input.Wayland.string("é" * 2000) + struct.pack("<ii", 4000, 4000))
        self.assertTrue(all(len(body) + 8 <= 4096 for _, _, body in sent))

    def test_an_unavailable_input_method_leaves_text_to_the_keyboard(self):
        method, sent, told = self.input_method()
        method.event(method.ACTIVATE, b"")
        method.event(method.DONE, b"")
        method.event(method.UNAVAILABLE, b"")
        self.assertFalse(method.active)
        self.assertEqual(told[-1], b"N" + struct.pack("<I", 0))

    def test_it_knows_every_key_the_app_sends(self):
        source = DESKTOP_INPUT.read_text()
        block = source[source.index("fun softKeyCode"):source.index("else -> 0")]
        codes = {int(code) for code in re.findall(r"-> (\d+)", block)}
        codes |= set(range(59, 69))
        self.assertTrue(codes)
        self.assertLessEqual(codes, set(pagurus_input.KEYS))

    @unittest.skipUnless(ctypes.util.find_library("xkbcommon"), "needs libxkbcommon")
    def test_the_keymap_types_its_characters_and_keys(self):
        xkb = ctypes.CDLL(ctypes.util.find_library("xkbcommon"))
        xkb.xkb_context_new.restype = ctypes.c_void_p
        xkb.xkb_keymap_new_from_string.restype = ctypes.c_void_p
        xkb.xkb_keymap_new_from_string.argtypes = [ctypes.c_void_p, ctypes.c_char_p, ctypes.c_int, ctypes.c_int]
        xkb.xkb_state_new.restype = ctypes.c_void_p
        xkb.xkb_state_new.argtypes = [ctypes.c_void_p]
        xkb.xkb_state_key_get_utf8.argtypes = [ctypes.c_void_p, ctypes.c_uint32, ctypes.c_char_p, ctypes.c_size_t]
        xkb.xkb_state_key_get_one_sym.argtypes = [ctypes.c_void_p, ctypes.c_uint32]
        characters = list("aZ ğü€😀")
        keymap = xkb.xkb_keymap_new_from_string(xkb.xkb_context_new(0), pagurus_input.keymap(characters), 1, 0)
        self.assertTrue(keymap)
        state = xkb.xkb_state_new(keymap)
        typed = ctypes.create_string_buffer(16)
        for index, character in enumerate(characters):
            xkb.xkb_state_key_get_utf8(state, pagurus_input.FIRST_CHAR_KEY + index + 8, typed, len(typed))
            self.assertEqual(typed.value.decode(), character)
        # BackSpace, Return, Up.
        self.assertEqual([xkb.xkb_state_key_get_one_sym(state, code + 8) for code in (14, 28, 103)],
                         [0xFF08, 0xFF0D, 0xFF52])


if __name__ == "__main__":
    unittest.main()
