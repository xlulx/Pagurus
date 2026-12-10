# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for bench/guest/pagurus-bench, run on the host (no proot)."""
import json
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
SCRIPT = ROOT / "bench" / "guest" / "pagurus-bench"
# What the script needs besides the tools the tests leave out.
BASE_TOOLS = ["bash", "cat", "cut", "date", "git", "grep", "mkdir", "sed", "seq", "tee", "true", "uname"]


class BenchTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.tmp = Path(tmp.name)

    def run_bench(self, only, *args, path=None):
        env = dict(os.environ, HOME=str(self.tmp), PAGURUS_BENCH_DIR=str(self.tmp / "work"),
                   PAGURUS_BENCH_ONLY=only)
        if path is not None:
            env["PATH"] = path
        result = subprocess.run([shutil.which("bash"), str(SCRIPT), *args], env=env, capture_output=True, text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        return json.loads(result.stdout), result.stderr

    def make_repo(self):
        repo = self.tmp / "repo"
        repo.mkdir()
        (repo / "a.txt").write_text("nothing to find\n")
        subprocess.run(["git", "init", "-q", str(repo)], check=True)
        return repo

    def test_syntax(self):
        subprocess.run(["bash", "-n", str(SCRIPT)], check=True)

    def test_only_runs_the_named_tests(self):
        data, _ = self.run_bench("spawn_true_x200")
        self.assertEqual(["spawn_true_x200"], list(data["results_ms"]))
        self.assertIsInstance(data["results_ms"]["spawn_true_x200"], int)

    def test_tests_without_their_tool_are_skipped(self):
        bin_dir = self.tmp / "bin"
        bin_dir.mkdir()
        for tool in BASE_TOOLS:
            (bin_dir / tool).symlink_to(shutil.which(tool))
        data, err = self.run_bench("rg_repo,npm_ci,pip_install,gradle_build", "--net", str(self.make_repo()),
                                   path=str(bin_dir))
        self.assertEqual({}, data["results_ms"])
        for line in ["rg_repo", "skipped (no rg)", "npm_ci", "skipped (no npm)", "pip_install",
                     "skipped (no python3-venv)", "gradle_build", "skipped (no gradle or javac)"]:
            self.assertIn(line, err)

    def test_npm_and_pip_need_net(self):
        data, err = self.run_bench("npm_ci,pip_install")
        self.assertEqual({}, data["results_ms"])
        self.assertIn("npm and pip tests skipped (pass --net)", err)

    @unittest.skipUnless(shutil.which("rg"), "rg is not installed")
    def test_rg_without_matches_still_counts(self):
        data, _ = self.run_bench("rg_repo", str(self.make_repo()))
        self.assertIsInstance(data["results_ms"]["rg_repo"], int)


if __name__ == "__main__":
    unittest.main()
