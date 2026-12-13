# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for tools/upstream-sync, against a throwaway local "upstream" repository.

Run: python3 -m unittest discover -s tools/tests
"""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent.parent / "upstream-sync"


def run(*args, cwd=None, env=None, check=True):
    result = subprocess.run(args, cwd=cwd, env=env, text=True, capture_output=True)
    if check and result.returncode != 0:
        raise AssertionError(f"{args} failed ({result.returncode}):\n{result.stdout}\n{result.stderr}")
    return result


class UpstreamSyncTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        base = Path(self.tmp.name)
        self.root = base / "project"
        self.upstream = base / "upstream"
        self.root.mkdir()
        self.upstream.mkdir()
        self.env = {**os.environ, "PAGURUS_ROOT": str(self.root),
                    "PAGURUS_UPSTREAM_CACHE": str(base / "cache"),
                    "GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@example.com",
                    "GIT_COMMITTER_NAME": "t", "GIT_COMMITTER_EMAIL": "t@example.com",
                    "GIT_CEILING_DIRECTORIES": str(base)}
        run("git", "init", "-q", "-b", "main", cwd=self.upstream, env=self.env)
        self.write_upstream("tools/proot/build.sh", "echo build\nNDK=27\n")
        self.write_upstream("tools/proot/patches/0001-a.patch", "x\n")
        self.write_upstream("app/Agent.kt", "class Agent\n")
        self.write_upstream("game/Steam.kt", "class Steam\n")
        self.first = self.commit("first")

    def tearDown(self):
        self.tmp.cleanup()

    def write_upstream(self, path, text):
        f = self.upstream / path
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_text(text)

    def commit(self, message):
        run("git", "add", "-A", cwd=self.upstream, env=self.env)
        run("git", "commit", "-q", "-m", message, cwd=self.upstream, env=self.env)
        return run("git", "rev-parse", "HEAD", cwd=self.upstream, env=self.env).stdout.strip()

    def sync(self, *args, check=True):
        return run("python3", "-I", str(SCRIPT), *args, cwd=self.root, env=self.env, check=check)

    def add(self):
        self.sync("add", "dd", "--url", str(self.upstream), "--license", "GPL-3.0-only",
                  "--file", "tools/proot", "--watch", "app")

    def make_patch(self, old, new):
        """A patch against third_party/dd/src changing build.sh's NDK line."""
        patches = self.root / "third_party" / "dd" / "patches"
        patches.mkdir(parents=True, exist_ok=True)
        (patches / "0001-ndk.patch").write_text(
            "--- a/tools/proot/build.sh\n+++ b/tools/proot/build.sh\n"
            f"@@ -1,2 +1,2 @@\n echo build\n-{old}\n+{new}\n")

    def test_add_takes_only_the_listed_paths_and_records_the_commit(self):
        self.add()
        src = self.root / "third_party" / "dd" / "src"
        self.assertEqual((src / "tools/proot/build.sh").read_text(), "echo build\nNDK=27\n")
        self.assertFalse((src / "app").exists())
        self.assertFalse((src / "game").exists())
        upstream = (self.root / "third_party" / "dd" / "UPSTREAM").read_text()
        self.assertIn(f"commit: {self.first}", upstream)
        self.assertIn("  - tools/proot", upstream)
        self.assertIn("watch:\n  - app", upstream)

    def test_apply_writes_patched_copy_and_leaves_src_untouched(self):
        self.add()
        self.make_patch("NDK=27", "NDK=30")
        out = self.root / "build" / "dd"  # inside the project on purpose
        self.sync("apply", "dd", str(out))
        self.assertEqual((out / "tools/proot/build.sh").read_text(), "echo build\nNDK=30\n")
        src = self.root / "third_party/dd/src/tools/proot/build.sh"
        self.assertEqual(src.read_text(), "echo build\nNDK=27\n")

    def test_status_lists_changes_to_taken_and_watched_paths_only(self):
        self.add()
        self.write_upstream("app/Agent.kt", "class Agent2\n")
        self.commit("change agent")
        self.write_upstream("game/Steam.kt", "class Steam2\n")
        self.commit("change steam")
        out = self.sync("status").stdout
        self.assertIn("change agent", out)
        self.assertNotIn("change steam", out)

    def test_update_moves_to_new_commit_and_keeps_modifications_text(self):
        self.add()
        upstream_file = self.root / "third_party/dd/UPSTREAM"
        upstream_file.write_text(upstream_file.read_text().replace("None yet", "Dropped Steam"))
        self.write_upstream("tools/proot/fastpath.c", "int x;\n")
        second = self.commit("add fastpath")
        self.sync("update", "dd")
        self.assertTrue((self.root / "third_party/dd/src/tools/proot/fastpath.c").is_file())
        text = upstream_file.read_text()
        self.assertIn(f"commit: {second}", text)
        self.assertIn("Dropped Steam", text)

    def test_update_reports_a_patch_that_no_longer_applies(self):
        self.add()
        self.make_patch("NDK=27", "NDK=30")
        self.write_upstream("tools/proot/build.sh", "echo build\nNDK=28\n")
        self.commit("bump ndk")
        result = self.sync("update", "dd", check=False)
        self.assertEqual(result.returncode, 1)
        self.assertIn("0001-ndk.patch does not apply", result.stdout)
        self.assertEqual(self.sync("check", check=False).returncode, 1)

    def test_check_with_no_projects_succeeds(self):
        self.assertIn("No third_party projects yet.", self.sync("check").stdout)


if __name__ == "__main__":
    unittest.main()
