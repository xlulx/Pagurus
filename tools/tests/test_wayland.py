# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for third_party/wayland and third_party/libffi on the host: generated/ is up to date, and a client and a
server built from them talk to each other.

Run: python3 -m unittest discover -s tools/tests
"""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

TOOLS = Path(__file__).resolve().parent.parent


def run(*args, env=None):
    result = subprocess.run(args, env=env, text=True, capture_output=True)
    if result.returncode != 0:
        raise AssertionError(f"{args} failed ({result.returncode}):\n{result.stdout}\n{result.stderr}")
    return result


class WaylandTest(unittest.TestCase):
    def test_generated_protocol_is_up_to_date(self):
        run("python3", "-I", str(TOOLS / "wayland-generate"), "--check")

    @unittest.skipUnless(shutil.which("cmake"), "needs cmake")
    def test_client_and_server_round_trip(self):
        with tempfile.TemporaryDirectory() as tmp:
            build = Path(tmp) / "build"
            runtime = Path(tmp) / "run"
            runtime.mkdir(mode=0o700)
            run("cmake", "-S", str(TOOLS / "tests" / "wayland"), "-B", str(build))
            run("cmake", "--build", str(build), "-j", str(os.cpu_count() or 2))
            result = run(str(build / "roundtrip"), env={**os.environ, "XDG_RUNTIME_DIR": str(runtime)})
            self.assertIn("wl_shm 1", result.stdout)


if __name__ == "__main__":
    unittest.main()
