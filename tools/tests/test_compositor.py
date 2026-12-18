# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for the desktop compositor (desktop/src/main/cpp/compositor) on the host, with a stub renderer and a
Wayland client: globals, windows, buffers, frame callbacks, keyboard, pointer, touch, viewports, the clipboard,
presentation feedback, clients that break the protocol, resizing and the input socket.

Run: python3 -m unittest discover -s tools/tests
"""
import fcntl
import os
import select
import shutil
import socket
import struct
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

TESTS = Path(__file__).resolve().parent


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

    def test_a_reader_tells_of_text_fields_and_their_text(self):
        runtime = self.runtime_dir("run-fields")
        serve = subprocess.Popen([str(self.build / "compositor_serve"), str(runtime), "60"], text=True,
                                 stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        reader = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        try:
            self.assertIn("ready", read_lines_until(serve, "ready", 10))
            reader.connect(str(runtime / "pagurus-input"))
            number = self.reader_once(serve, lambda line: line != "reader 0").split()[1]
            text = "merhaba dünya".encode()
            reader.sendall(frame(b"F", struct.pack("<III", 7, 0x80, 8)) +
                           frame(b"S", struct.pack("<III", 7, 14, 8) + text) + frame(b"N"))
            lines = read_lines_until(serve, f"field {number} 0 0 0 0", 10)
            self.assertIn(f"field {number} 1 7 128 8", lines)
            self.assertIn(f"surrounding {number} 7 14 8 merhaba dünya", lines)
            # Longer text than the compositor takes: the reader is dropped.
            reader.sendall(frame(b"S", struct.pack("<III", 7, 0, 0) + b"a" * 4001))
            self.assertEqual(self.reader_once(serve, lambda line: line == "reader 0"), "reader 0")
        finally:
            reader.close()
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


def frame(kind, payload=b""):
    return kind + struct.pack("<I", len(payload)) + payload


if __name__ == "__main__":
    unittest.main()
