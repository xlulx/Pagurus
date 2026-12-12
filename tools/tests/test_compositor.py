# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for the desktop compositor (desktop/src/main/cpp/compositor) on the host, with a stub renderer and a
Wayland client: globals, windows, buffers, frame callbacks, keyboard, pointer, touch, viewports and resizing; and
with labwc nested in it, when labwc is installed.

Run: python3 -m unittest discover -s tools/tests
"""
import os
import select
import shutil
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

TESTS = Path(__file__).resolve().parent
KEYMAP = TESTS.parent.parent / "desktop" / "src" / "main" / "assets" / "keymap.xkb"


def run(*args, env=None, timeout=300):
    result = subprocess.run(args, env=env, text=True, capture_output=True, timeout=timeout)
    if result.returncode != 0:
        raise AssertionError(f"{args} failed ({result.returncode}):\n{result.stdout}\n{result.stderr}")
    return result


def read_lines_until(proc, wanted, seconds):
    """Lines proc prints until one equals wanted or the time runs out."""
    lines, deadline = [], time.monotonic() + seconds
    while time.monotonic() < deadline:
        ready, _, _ = select.select([proc.stdout], [], [], 0.2)
        if ready:
            line = proc.stdout.readline()
            if not line:
                break
            lines.append(line.strip())
            if lines[-1] == wanted:
                break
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


if __name__ == "__main__":
    unittest.main()
