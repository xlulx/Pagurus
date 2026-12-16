# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for the desktop compositor (desktop/src/main/cpp/compositor) on the host, with a stub renderer and a
Wayland client: globals, windows, buffers, frame callbacks, keyboard, pointer, touch, viewports, resizing and the
input socket; and with labwc nested in it, when labwc is installed, typing through pagurus-input.

Run: python3 -m unittest discover -s tools/tests
"""
import fcntl
import os
import select
import shutil
import socket
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

TESTS = Path(__file__).resolve().parent
KEYMAP = TESTS.parent.parent / "desktop" / "src" / "main" / "assets" / "keymap.xkb"
INPUT_SCRIPT = TESTS.parent.parent / "guest" / "bin" / "pagurus-input"
# Prints each key a Wayland window gets: what it types and the modifiers held.
XKBCLI_WAYLAND = "/usr/libexec/xkbcommon/xkbcli-interactive-wayland"
TEXT_FIELD_CLIENT = TESTS / "text_field_client.py"
PASSWORD = 8


def labwc_has_input_methods():
    """labwc 0.8 has input-method-v2 and text-input-v3 (Debian trixie's 0.8.3 does)."""
    if not shutil.which("labwc"):
        return False
    version = subprocess.run(["labwc", "--version"], capture_output=True, text=True).stdout.split()
    try:
        return tuple(int(part) for part in version[1].split(".")[:2]) >= (0, 8)
    except (IndexError, ValueError):
        return False


def run(*args, env=None, timeout=300):
    result = subprocess.run(args, env=env, text=True, capture_output=True, timeout=timeout)
    if result.returncode != 0:
        raise AssertionError(f"{args} failed ({result.returncode}):\n{result.stdout}\n{result.stderr}")
    return result


def read_lines_until(proc, wanted, seconds):
    """Lines proc prints until one equals wanted (or, when wanted is a function, one it accepts) or the time runs out.

    Reads proc's output pipe directly: select() does not see what Python's own buffer already holds. What follows
    the wanted line is kept for the next call."""
    lines, deadline = [], time.monotonic() + seconds
    fd = proc.stdout.fileno()
    pending = getattr(proc, "unread", b"")
    while True:
        while b"\n" in pending:
            line, pending = pending.split(b"\n", 1)
            lines.append(line.decode().strip())
            if wanted(lines[-1]) if callable(wanted) else lines[-1] == wanted:
                proc.unread = pending
                return lines
        left = deadline - time.monotonic()
        if left <= 0:
            break
        ready, _, _ = select.select([fd], [], [], min(left, 0.2))
        if ready:
            chunk = os.read(fd, 4096)
            if not chunk:
                break
            pending += chunk
    proc.unread = pending
    return lines


@unittest.skipUnless(shutil.which("cmake"), "needs cmake")
class CompositorTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.TemporaryDirectory()
        cls.build = Path(cls.tmp.name) / "build"
        run("cmake", "-S", str(TESTS / "compositor"), "-B", str(cls.build))
        run("cmake", "--build", str(cls.build), "-j", str(os.cpu_count() or 2))

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def runtime_dir(self, name):
        runtime = Path(self.tmp.name) / name
        runtime.mkdir(mode=0o700)
        return runtime

    def test_client_sees_the_compositor_work(self):
        result = run(str(self.build / "compositor_test"), str(self.runtime_dir("run")), timeout=60)
        self.assertIn("compositor ok", result.stdout)

    @unittest.skipUnless(shutil.which("labwc"), "needs labwc")
    def test_nested_labwc_renders_in_pixels(self):
        runtime = self.runtime_dir("run-labwc")
        shutil.copy(KEYMAP, runtime / "keymap.xkb")
        home = Path(self.tmp.name) / "home"
        home.mkdir()
        serve = subprocess.Popen([str(self.build / "compositor_serve"), str(runtime), "30"], text=True,
                                 stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        labwc = None
        try:
            self.assertIn("ready", read_lines_until(serve, "ready", 10))
            env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": str(home),
                   "XDG_RUNTIME_DIR": str(runtime), "WAYLAND_DISPLAY": "wayland-desktop",
                   "WLR_BACKENDS": "wayland", "WLR_RENDERER": "pixman"}
            labwc = subprocess.Popen(["labwc"], env=env, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            # The output is 800x600 pixels at scale 2: labwc's whole output in pixels, not 400x300 scaled up.
            lines = read_lines_until(serve, "texture 800x600", 20)
            self.assertIn("texture 800x600", lines)
            self.assertNotIn("texture 400x300", lines)
            # labwc's own socket comes next to the compositor's, not over it.
            self.assertTrue((runtime / "wayland-1").is_socket())
        finally:
            if labwc:
                labwc.terminate()
                labwc.wait(10)
            serve.terminate()
            serve.wait(10)
            serve.stdout.close()

    @unittest.skipUnless(shutil.which("labwc") and Path(XKBCLI_WAYLAND).exists(), "needs labwc and xkbcli")
    def test_typing_reaches_a_program_in_labwc(self):
        runtime = self.runtime_dir("run-typing")
        shutil.copy(KEYMAP, runtime / "keymap.xkb")
        home = Path(self.tmp.name) / "home-typing"
        home.mkdir()
        env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": str(home), "XDG_RUNTIME_DIR": str(runtime)}
        serve = subprocess.Popen([str(self.build / "compositor_serve"), str(runtime), "60"], text=True,
                                 stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        started = []
        try:
            self.assertIn("ready", read_lines_until(serve, "ready", 10))
            started.append(subprocess.Popen(["labwc"], env={**env, "WAYLAND_DISPLAY": "wayland-desktop",
                                                            "WLR_BACKENDS": "wayland", "WLR_RENDERER": "pixman"},
                                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL))
            wait_for(lambda: (runtime / "wayland-1").is_socket(), 10)
            desktop = {**env, "WAYLAND_DISPLAY": "wayland-1"}
            client = subprocess.Popen(["stdbuf", "-oL", XKBCLI_WAYLAND], env=desktop, text=True,
                                      stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
            started.append(client)
            started.append(subprocess.Popen(["python3", str(INPUT_SCRIPT)], env=desktop))
            self.assertNotEqual(self.reader_once(serve, lambda reader: reader != "reader 0"), "reader 0")
            # The program has the keyboard focus once it has a window: until then, what is typed goes nowhere.
            deadline = time.monotonic() + 10
            while time.monotonic() < deadline:
                serve.stdin.write("text 0 x\n")
                serve.stdin.flush()
                if any("keysyms" in line for line in read_lines_until(client, lambda line: "keysyms" in line, 0.5)):
                    break
            read_lines_until(client, "never", 1)
            serve.stdin.write("text 0 Hi ğ😀\nkey 0 28\ntext 4 c\n")
            serve.stdin.flush()
            lines = [line for line in read_lines_until(client, "never", 10) if "keysyms" in line]
            typed = [line.split("unicode [ ")[1].split(" ]")[0] for line in lines]
            self.assertEqual(typed[:6], ["H", "i", " ", "ğ", "😀", "U+000D"], lines)
            self.assertIn("mods [ Control ]", lines[6])
        finally:
            for process in reversed(started):
                process.terminate()
                process.wait(10)
                if process.stdout:
                    process.stdout.close()
            serve.terminate()
            serve.wait(10)
            serve.stdin.close()
            serve.stdout.close()


    @unittest.skipUnless(labwc_has_input_methods(), "needs labwc 0.8 or later")
    def test_a_text_field_in_labwc_gets_what_is_composed_and_committed(self):
        runtime = self.runtime_dir("run-field")
        shutil.copy(KEYMAP, runtime / "keymap.xkb")
        home = Path(self.tmp.name) / "home-field"
        home.mkdir()
        env = {"PATH": os.environ.get("PATH", "/usr/bin:/bin"), "HOME": str(home), "XDG_RUNTIME_DIR": str(runtime)}
        serve = subprocess.Popen([str(self.build / "compositor_serve"), str(runtime), "60"], text=True,
                                 stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        started = []
        try:
            self.assertIn("ready", read_lines_until(serve, "ready", 10))
            started.append(subprocess.Popen(["labwc"], env={**env, "WAYLAND_DISPLAY": "wayland-desktop",
                                                            "WLR_BACKENDS": "wayland", "WLR_RENDERER": "pixman"},
                                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL))
            wait_for(lambda: (runtime / "wayland-1").is_socket(), 10)
            desktop = {**env, "WAYLAND_DISPLAY": "wayland-1"}
            started.append(subprocess.Popen(["python3", str(INPUT_SCRIPT)], env=desktop))
            reader = self.reader_once(serve, lambda line: line != "reader 0").split()[1]
            field = subprocess.Popen(["python3", "-u", str(TEXT_FIELD_CLIENT), str(INPUT_SCRIPT), str(PASSWORD)],
                                     env=desktop, text=True, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
            started.append(field)
            focused = lambda line: line.startswith(f"field {reader} 1 ") and line.endswith(f" 0 {PASSWORD}")
            number = read_lines_until(serve, focused, 10)[-1].split()[3]
            self.assertIn("enter", read_lines_until(field, "enter", 10))
            serve.stdin.write(f"compose {number} héllo\n")
            serve.stdin.flush()
            self.assertIn("preedit héllo", read_lines_until(field, "preedit héllo", 10))
            # Text for a field that no longer has the focus is dropped.
            serve.stdin.write(f"commit {int(number) + 1} stale\ncommit {number} héllo 😀\n")
            serve.stdin.flush()
            committed = read_lines_until(field, lambda line: line.startswith("commit "), 10)
            self.assertEqual(committed[-1], "commit héllo 😀")
            # Text too long for one request goes in pieces, each after the program has taken the last one.
            long = "x" * 9000 + "é" * 3000
            serve.stdin.write(f"commit {number} {long[:5000]}\ncommit {number} {long[5000:]}\n")
            serve.stdin.flush()
            pieces = []
            while "".join(pieces) != long:
                line = read_lines_until(field, lambda line: line.startswith("commit "), 5)[-1]
                pieces.append(line[len("commit "):])
            self.assertGreater(len(pieces), 1)
            field.terminate()
            field.wait(10)
            gone = f"field {reader} 0 0 0 0"
            self.assertIn(gone, read_lines_until(serve, gone, 10))
        finally:
            for process in reversed(started):
                if process.poll() is None:
                    process.terminate()
                    process.wait(10)
                if process.stdout:
                    process.stdout.close()
            serve.terminate()
            serve.wait(10)
            serve.stdin.close()
            serve.stdout.close()

    def test_a_reader_that_stops_reading_is_dropped_with_what_was_typed(self):
        runtime = self.runtime_dir("run-stuck")
        serve = subprocess.Popen([str(self.build / "compositor_serve"), str(runtime), "60"], text=True,
                                 stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        stuck = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        try:
            self.assertIn("ready", read_lines_until(serve, "ready", 10))
            stuck.connect(str(runtime / "pagurus-input"))
            self.assertNotEqual(self.reader_once(serve, lambda reader: reader != "reader 0"), "reader 0")
            # More than the compositor keeps for a reader, and more than the socket holds.
            serve.stdin.write(f"text 0 {'a' * 4000}\n" * 600)
            serve.stdin.flush()
            self.assertEqual(self.reader_once(serve, lambda reader: reader == "reader 0"), "reader 0")
        finally:
            stuck.close()
            serve.terminate()
            serve.wait(10)
            serve.stdin.close()
            serve.stdout.close()

    def test_the_compositor_starts_without_its_typing_socket(self):
        runtime = self.runtime_dir("run-no-typing")
        # Another compositor's lock on the typing socket.
        lock = open(runtime / "pagurus-input.lock", "w")
        fcntl.flock(lock, fcntl.LOCK_EX)
        serve = subprocess.Popen([str(self.build / "compositor_serve"), str(runtime), "60"], text=True,
                                 stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        try:
            self.assertIn("ready", read_lines_until(serve, "ready", 10))
            self.assertEqual(self.reader_once(serve, lambda reader: True), "reader 0")
        finally:
            lock.close()
            serve.terminate()
            serve.wait(10)
            serve.stdin.close()
            serve.stdout.close()

    def reader_once(self, serve, wanted):
        """The compositor's reader once wanted accepts it, or the last one it had within 10 seconds."""
        deadline = time.monotonic() + 10
        while True:
            serve.stdin.write("reader\n")
            serve.stdin.flush()
            reader = read_lines_until(serve, lambda line: line.startswith("reader "), 5)[-1]
            if wanted(reader) or time.monotonic() > deadline:
                return reader
            time.sleep(0.1)

def wait_for(condition, seconds):
    deadline = time.monotonic() + seconds
    while not condition() and time.monotonic() < deadline:
        time.sleep(0.1)


if __name__ == "__main__":
    unittest.main()
