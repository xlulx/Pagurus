# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for guest/bin/pagurus-input, run on the host with a stand-in for KWin: its messages, keys and input method
(it was tried with KWin itself by hand)."""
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
Wayland = pagurus_input.Wayland


def message(kind, modifiers, body):
    payload = struct.pack("<I", modifiers) + body
    return kind + struct.pack("<I", len(payload)) + payload


def frame(kind, payload=b""):
    return kind + struct.pack("<I", len(payload)) + payload


class FakeWayland:
    """Takes what is sent; a context's events are given by calling its handler."""

    string = staticmethod(Wayland.string)

    def __init__(self):
        self.sent = []
        self.handlers = {}

    def bind(self, interface, version):
        return {"zwp_input_method_v1": 10, "org_kde_kwin_fake_input": 20}[interface]

    def send(self, obj, opcode, payload, fds=()):
        self.sent.append((obj, opcode, payload))


CONTEXT = 0xFF000001


class InputScriptTest(unittest.TestCase):
    def setUp(self):
        self.wayland = FakeWayland()
        self.told = []
        self.method = pagurus_input.InputMethod(self.wayland, self.told.append)
        self.keyboard = pagurus_input.Keyboard(self.wayland)
        self.wayland.sent.clear()

    def activate(self, hint=0, purpose=0, text=None, context=CONTEXT):
        """KWin's events as a text field gets the focus: the context, its text and kind, then the state's serial."""
        self.wayland.handlers[10](self.method.ACTIVATE, struct.pack("<I", context))
        if text is not None:
            self.surrounding(*text, context=context)
        self.event(self.method.CONTENT_TYPE, struct.pack("<II", hint, purpose), context)
        self.event(self.method.COMMIT_STATE, struct.pack("<I", 5), context)
        self.method.flush()

    def event(self, opcode, body, context=CONTEXT):
        self.wayland.handlers[context](opcode, body)

    def surrounding(self, text, cursor, anchor, context=CONTEXT, flush=False):
        self.event(self.method.SURROUNDING_TEXT, Wayland.string(text) + struct.pack("<II", cursor, anchor), context)
        if flush:
            self.method.flush()

    def test_syntax(self):
        subprocess.run(["python3", "-m", "py_compile", str(SCRIPT)], check=True)

    def test_messages_are_read_whole(self):
        data = message(b"T", 0, "ğ".encode()) + message(b"K", 4, struct.pack("<I", 28))
        messages, rest = pagurus_input.read_messages(data[:-3])
        self.assertEqual(messages, [(b"T", struct.pack("<I", 0) + "ğ".encode())])
        messages, rest = pagurus_input.read_messages(rest + data[-3:])
        self.assertEqual(messages, [(b"K", struct.pack("<II", 4, 28))])
        self.assertEqual(rest, b"")

    def test_text_is_typed_on_a_us_keyboard_with_its_modifiers(self):
        strokes = pagurus_input.strokes(b"T", struct.pack("<I", 4) + b"aA!\n")
        self.assertEqual(strokes, [(4, 30), (5, 30), (5, 2), (4, 28)])

    def test_a_key_is_typed_by_code(self):
        self.assertEqual(pagurus_input.strokes(b"K", struct.pack("<II", 1, 103)), [(1, 103)])

    def test_bad_messages_are_refused(self):
        for kind, payload in [(b"K", struct.pack("<II", 0, 30)), (b"K", b"\0\0"), (b"X", struct.pack("<I", 0)),
                              (b"T", struct.pack("<I", 0) + b"\xff"), (b"T", struct.pack("<I", 0) + "ğ".encode())]:
            with self.assertRaises(ValueError, msg=(kind, payload)):
                pagurus_input.strokes(kind, payload)

    def test_keys_are_pressed_with_their_modifiers_around_them(self):
        # Shift and Control.
        self.keyboard.type([(5, 30)])
        keys = [struct.unpack("<II", payload) for _, _, payload in self.wayland.sent]
        self.assertEqual(keys, [(42, 1), (29, 1), (30, 1), (30, 0), (29, 0), (42, 0)])
        self.assertTrue(all(obj == 20 and opcode == 10 for obj, opcode, _ in self.wayland.sent))

    def test_the_app_hears_of_a_text_field_once_kwin_has_told_all_of_it(self):
        self.wayland.handlers[10](self.method.ACTIVATE, struct.pack("<I", CONTEXT))
        self.surrounding("merhaba", 7, 7)
        self.event(self.method.CONTENT_TYPE, struct.pack("<II", 0x200, 5))
        self.method.flush()
        self.assertEqual(self.told, [])
        self.event(self.method.COMMIT_STATE, struct.pack("<I", 3))
        self.assertEqual(self.told, [])
        self.method.flush()
        self.assertEqual(self.told, [frame(b"F", struct.pack("<III", 1, 0x200, 5)),
                                     frame(b"S", struct.pack("<III", 1, 7, 7) + b"merhaba")])
        # New text arrives on its own; the same text is not told again.
        self.surrounding("merhaba dünya", 14, 8, flush=True)
        self.surrounding("merhaba dünya", 14, 8, flush=True)
        self.assertEqual(self.told[2:], [frame(b"S", struct.pack("<III", 1, 14, 8) + "merhaba dünya".encode())])
        self.wayland.handlers[10](self.method.DEACTIVATE, struct.pack("<I", CONTEXT))
        self.method.flush()
        self.assertEqual(self.told[-1], frame(b"N"))
        self.assertFalse(self.method.active)

    def test_each_field_is_new_and_a_late_deactivate_of_the_last_one_changes_nothing(self):
        self.activate()
        self.activate(context=CONTEXT + 1)
        self.wayland.handlers[10](self.method.DEACTIVATE, struct.pack("<I", CONTEXT))
        self.method.flush()
        self.assertEqual(self.told, [frame(b"F", struct.pack("<III", 1, 0, 0)),
                                     frame(b"F", struct.pack("<III", 2, 0, 0))])
        self.assertTrue(self.method.takes(2))

    def test_a_private_field_s_text_is_never_told(self):
        for hint, purpose in [(0, 8), (0x40, 0), (0x80, 0)]:
            self.told.clear()
            self.activate(hint, purpose, text=("secret", 6, 6))
            self.surrounding("secrets", 7, 7, flush=True)
            self.assertEqual([told[:1] for told in self.told], [b"F"], (hint, purpose))

    def test_a_field_s_text_waits_for_its_kind_and_kwin_s_old_field_is_not_told(self):
        # As KWin tells of a password field after a search field had the focus: the old field's text and kind first.
        self.activate(4, 0, text=("search", 6, 6))
        self.told.clear()
        self.wayland.handlers[10](self.method.ACTIVATE, struct.pack("<I", CONTEXT + 1))
        for hint, text in [(4, "search"), (0x48, "secret")]:
            self.surrounding(text, 6, 6, context=CONTEXT + 1)
            self.event(self.method.CONTENT_TYPE, struct.pack("<II", hint, 0), CONTEXT + 1)
            self.event(self.method.COMMIT_STATE, struct.pack("<I", 6), CONTEXT + 1)
        self.method.flush()
        self.assertEqual(self.told, [frame(b"F", struct.pack("<III", 2, 0x48, 0))])

    def test_kwin_s_purposes_are_told_as_text_input_v3_s(self):
        # input-method-v1 has no PIN: its date is v3's 10, after v3's PIN (9).
        self.assertEqual([pagurus_input.v3_purpose(p) for p in (0, 8, 9, 12)], [0, 8, 10, 13])
        self.activate(0, 9, text=("1.1.2026", 0, 0))
        self.assertEqual(self.told[0], frame(b"F", struct.pack("<III", 1, 0, 10)))
        self.assertEqual(len(self.told), 2)

    def test_the_app_connecting_again_hears_all_of_it(self):
        self.activate(text=("a", 1, 1))
        self.told.clear()
        self.method.tell_state(again=True)
        self.assertEqual(self.told, [frame(b"F", struct.pack("<III", 1, 0, 0)),
                                     frame(b"S", struct.pack("<III", 1, 1, 1) + b"a")])
        self.wayland.handlers[10](self.method.DEACTIVATE, struct.pack("<I", CONTEXT))
        self.method.flush()
        self.told.clear()
        self.method.tell_state(again=True)
        self.assertEqual(self.told, [frame(b"N")])

    def test_text_goes_only_into_the_text_field_it_was_for_with_kwin_s_serial(self):
        self.activate()
        pagurus_input.handle(b"C", struct.pack("<I", 1) + "ağaç".encode(), self.keyboard, self.method)
        pagurus_input.handle(b"C", struct.pack("<I", 2) + b"lost", self.keyboard, self.method)
        self.assertEqual(self.wayland.sent, [(CONTEXT, 1, struct.pack("<I", 5) + Wayland.string("ağaç"))])

    def test_a_composed_word_is_shown_with_the_cursor_at_its_end(self):
        self.activate()
        pagurus_input.handle(b"P", struct.pack("<I", 1) + "dü".encode(), self.keyboard, self.method)
        self.assertEqual(self.wayland.sent, [
            (CONTEXT, 4, struct.pack("<i", 3)),
            (CONTEXT, 2, struct.pack("<I", 5) + Wayland.string("dü") + Wayland.string("dü"))])

    def test_text_too_long_for_one_request_is_split_or_cut_short(self):
        self.activate()
        self.method.commit("ü" * 2500, 1)
        self.assertEqual([len(payload) for _, opcode, payload in self.wayland.sent if opcode == 1], [4012, 1012])
        self.wayland.sent.clear()
        self.method.compose("a" * 5000, 1)
        self.assertEqual(self.wayland.sent[0], (CONTEXT, 4, struct.pack("<i", 2000)))

    def test_a_key_for_a_text_field_is_pressed_only_while_it_has_the_focus(self):
        key = struct.pack("<III", 0, 14, 1)
        pagurus_input.handle(b"K", key, self.keyboard, self.method)
        self.activate()
        pagurus_input.handle(b"K", key, self.keyboard, self.method)
        pagurus_input.handle(b"K", struct.pack("<III", 0, 14, 2), self.keyboard, self.method)
        self.assertEqual([struct.unpack("<II", payload) for _, _, payload in self.wayland.sent], [(14, 1), (14, 0)])

    def test_text_around_the_cursor_is_cut_to_fit_between_characters(self):
        around = pagurus_input.around
        self.assertEqual(around("merhaba dünya", 14, 14, 4000), ("merhaba dünya", 14, 14))
        self.assertEqual(around("abcdefgh", 4, 4, 4), ("cdef", 2, 2))
        self.assertEqual(around("abcdefgh", 8, 8, 4), ("efgh", 4, 4))
        self.assertEqual(around("abcdef", 1, 5, 3), ("bcd", 0, 3))
        self.assertEqual(around("abcdef", 5, 1, 3), ("cde", 3, 0))
        self.assertEqual(around("üüüü", 4, 4, 5), ("üü", 2, 2))
        self.assertIsNone(around("ü", 1, 1, 10))
        self.assertIsNone(around("a", 2, 0, 10))

    def test_it_knows_every_key_the_app_sends(self):
        source = DESKTOP_INPUT.read_text()
        block = source[source.index("fun softKeyCode"):source.index("else -> 0")]
        codes = {int(code) for code in re.findall(r"-> (\d+)", block)}
        codes |= set(range(59, 69))
        self.assertTrue(codes)
        self.assertLessEqual(codes, pagurus_input.KEYS)

    @unittest.skipUnless(ctypes.util.find_library("xkbcommon"), "needs libxkbcommon")
    def test_us_keys_type_their_characters(self):
        xkb = ctypes.CDLL(ctypes.util.find_library("xkbcommon"))

        class Names(ctypes.Structure):
            _fields_ = [(name, ctypes.c_char_p) for name in ("rules", "model", "layout", "variant", "options")]

        xkb.xkb_context_new.restype = ctypes.c_void_p
        xkb.xkb_keymap_new_from_names.restype = ctypes.c_void_p
        xkb.xkb_keymap_new_from_names.argtypes = [ctypes.c_void_p, ctypes.POINTER(Names), ctypes.c_int]
        xkb.xkb_state_new.restype = ctypes.c_void_p
        xkb.xkb_state_new.argtypes = [ctypes.c_void_p]
        xkb.xkb_state_update_key.argtypes = [ctypes.c_void_p, ctypes.c_uint32, ctypes.c_int]
        xkb.xkb_state_key_get_utf8.argtypes = [ctypes.c_void_p, ctypes.c_uint32, ctypes.c_char_p, ctypes.c_size_t]
        names = Names(b"evdev", b"pc105", b"us", b"", b"")
        keymap = xkb.xkb_keymap_new_from_names(xkb.xkb_context_new(0), ctypes.byref(names), 0)
        if not keymap:
            self.skipTest("no xkb data")
        typed = ctypes.create_string_buffer(16)
        for character, (code, shift) in pagurus_input.US_KEYS.items():
            if character in "\n\r\t\b":
                continue
            state = xkb.xkb_state_new(keymap)
            if shift:
                xkb.xkb_state_update_key(state, 42 + 8, 1)  # XKB_KEY_DOWN
            xkb.xkb_state_key_get_utf8(state, code + 8, typed, len(typed))
            self.assertEqual(typed.value.decode(), character)


if __name__ == "__main__":
    unittest.main()
