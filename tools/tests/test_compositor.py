# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for the desktop compositor (desktop/src/main/cpp/compositor) on the host, with a stub renderer and a
Wayland client: globals, windows, buffers, frame callbacks, keyboard, pointer, touch, viewports and resizing.

Run: python3 -m unittest discover -s tools/tests
"""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

TESTS = Path(__file__).resolve().parent


def run(*args, env=None, timeout=300):
    result = subprocess.run(args, env=env, text=True, capture_output=True, timeout=timeout)
    if result.returncode != 0:
        raise AssertionError(f"{args} failed ({result.returncode}):\n{result.stdout}\n{result.stderr}")
    return result


class CompositorTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("cmake"), "needs cmake")
    def test_client_sees_the_compositor_work(self):
        with tempfile.TemporaryDirectory() as tmp:
            build = Path(tmp) / "build"
            runtime = Path(tmp) / "run"
            runtime.mkdir(mode=0o700)
            run("cmake", "-S", str(TESTS / "compositor"), "-B", str(build))
            run("cmake", "--build", str(build), "-j", str(os.cpu_count() or 2))
            result = run(str(build / "compositor_test"), str(runtime), timeout=60)
            self.assertIn("compositor ok", result.stdout)


if __name__ == "__main__":
    unittest.main()
