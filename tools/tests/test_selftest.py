# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for bench/guest/pagurus-selftest, run on the host (no proot)."""
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
SCRIPT = ROOT / "bench" / "guest" / "pagurus-selftest"


class SelftestTest(unittest.TestCase):
    def run_selftest(self, *sections):
        with tempfile.TemporaryDirectory() as tmp:
            env = dict(os.environ, PAGURUS_SELFTEST_DIR=str(Path(tmp) / "work"))
            # As the app starts it (see ProotCommand.UMASK_WRAPPER).
            return subprocess.run(["bash", "-c", 'umask 022 && exec "$@"', "sh", "bash", str(SCRIPT), *sections],
                                  env=env, capture_output=True, text=True)

    def test_syntax(self):
        subprocess.run(["bash", "-n", str(SCRIPT)], check=True)

    @unittest.skipUnless(shutil.which("git"), "git is not installed")
    def test_links_and_git_pass_on_a_plain_file_system(self):
        result = self.run_selftest("links", "git")
        failed = [line for line in result.stdout.splitlines() if line.startswith("FAIL")]
        if os.geteuid() == 0:
            self.assertEqual(0, result.returncode, result.stdout + result.stderr)
            self.assertEqual([], failed)
            self.assertIn("All checks passed.", result.stdout)
        else:
            # Without proot's fake root, files are the user's and chown is refused.
            self.assertEqual(["FAIL  env: files look like root's", "FAIL  env: chown succeeds"], failed)
        self.assertIn("PASS  link: both names count 2 links", result.stdout)
        self.assertIn("PASS  git: local clone", result.stdout)

    def test_android_umask_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            env = dict(os.environ, PAGURUS_SELFTEST_DIR=str(Path(tmp) / "work"))
            result = subprocess.run(["bash", "-c", 'umask 077 && exec "$@"', "sh", "bash", str(SCRIPT), "links"],
                                    env=env, capture_output=True, text=True)
        self.assertEqual(1, result.returncode)
        self.assertIn("FAIL  env: umask is 022\n      expected '0022', got '0077'", result.stdout)

    def test_unknown_section(self):
        result = self.run_selftest("nope")
        self.assertEqual(2, result.returncode)
        self.assertIn("unknown test: nope", result.stderr)

    def test_a_failed_check_shows_its_output_and_fails_the_run(self):
        script = SCRIPT.read_text().replace(
            'check "link: the count drops to 1" same "$(links b)" 1',
            'check "link: the count drops to 1" same "$(links b)" 7',
        )
        with tempfile.TemporaryDirectory() as tmp:
            copy = Path(tmp) / "selftest"
            copy.write_text(script)
            env = dict(os.environ, PAGURUS_SELFTEST_DIR=str(Path(tmp) / "work"))
            result = subprocess.run(["bash", "-c", 'umask 022 && exec "$@"', "sh", "bash", str(copy), "links"],
                                    env=env, capture_output=True, text=True)
        self.assertEqual(1, result.returncode)
        self.assertIn("FAIL  link: the count drops to 1\n      expected '7', got '1'", result.stdout)
        self.assertIn("Some checks failed.", result.stdout)


if __name__ == "__main__":
    unittest.main()
