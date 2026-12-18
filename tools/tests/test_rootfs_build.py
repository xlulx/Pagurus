# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for the input checks of guest/rootfs/build.sh, which stop before anything is built."""
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
SCRIPT = ROOT / "guest" / "rootfs" / "build.sh"


class RootfsBuildInputTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)

    def tearDown(self):
        self.tmp.cleanup()

    def build(self, script, out, version):
        return subprocess.run(["bash", str(script), str(out), version], capture_output=True, text=True, timeout=30)

    def test_rejects_a_version_that_is_not_a_plain_word(self):
        for version in ["1'; touch pwned; '", "1 2", "-1", "1/2", "1$(id)"]:
            with self.subTest(version=version):
                result = self.build(SCRIPT, self.root / "out", version)
                self.assertEqual(1, result.returncode)
                self.assertIn("VERSION may only have", result.stderr)
        self.assertFalse((self.root / "out").exists())

    def test_rejects_an_output_path_with_a_quote_or_line_break(self):
        for name in ["it's", "two\nlines", "trailing\n"]:
            with self.subTest(name=name):
                result = self.build(SCRIPT, self.root / name, "7")
                self.assertEqual(1, result.returncode)
                self.assertIn("Paths may not have", result.stderr)
                self.assertFalse((self.root / name).exists())

    def test_rejects_a_checkout_path_with_a_quote_or_line_break(self):
        for name in ["it's", "trailing\n"]:
            with self.subTest(name=name):
                here = self.root / name
                here.mkdir()
                shutil.copy(SCRIPT, here / "build.sh")
                result = self.build(here / "build.sh", self.root / "out", "7")
                self.assertEqual(1, result.returncode)
                self.assertIn("Paths may not have", result.stderr)

    def test_rejects_an_output_path_that_resolves_to_one_with_a_quote(self):
        (self.root / "it's").mkdir()
        (self.root / "link").symlink_to(self.root / "it's")
        result = self.build(SCRIPT, self.root / "link" / "out", "7")
        self.assertEqual(1, result.returncode)
        self.assertIn("Paths may not have", result.stderr)


if __name__ == "__main__":
    unittest.main()
