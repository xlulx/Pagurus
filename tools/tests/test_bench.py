# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for bench/guest/pagurus-bench, run on the host (no proot)."""
import hashlib
import json
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
SCRIPT = ROOT / "bench" / "guest" / "pagurus-bench"
# What the script needs besides the tools the tests leave out.
BASE_TOOLS = ["bash", "cat", "cut", "date", "env", "git", "grep", "id", "mkdir", "rm", "sed", "seq", "sha256sum", "sort",
              "tee", "true", "uname"]
GRADLE_VERSION = re.search(r"^gradle_version=(\S+)$", SCRIPT.read_text(), re.M).group(1)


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

    def make_bin(self, tools, stubs=()):
        """A PATH with the real tools plus stubs that log their arguments to stub.log and exit 0."""
        bin_dir = self.tmp / "bin"
        bin_dir.mkdir(exist_ok=True)
        for tool in tools:
            (bin_dir / tool).symlink_to(shutil.which(tool, path="/usr/bin:/bin") or shutil.which(tool))
        for stub in stubs:
            self.write_script(bin_dir / stub, f'echo "{stub} $*" >>"{self.tmp}/stub.log"')
        return str(bin_dir)

    @staticmethod
    def write_script(path, body):
        path.write_text(f"#!/bin/bash\n{body}\n")
        path.chmod(0o755)

    def stub_log(self):
        log = self.tmp / "stub.log"
        return log.read_text() if log.exists() else ""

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

    def test_repeat_keeps_every_run_and_the_median(self):
        data, err = self.run_bench("spawn_true_x200", "--repeat", "3")
        self.assertEqual(3, data["repeat"])
        runs = data["runs_ms"]["spawn_true_x200"]
        self.assertEqual(3, len(runs))
        self.assertEqual(sorted(runs)[1], data["results_ms"]["spawn_true_x200"])
        self.assertIn("(" + " ".join(map(str, runs)) + ")", err)

    def test_repeat_needs_a_number(self):
        result = subprocess.run(["bash", str(SCRIPT), "--repeat", "x"], capture_output=True, text=True)
        self.assertEqual(2, result.returncode)
        self.assertIn("--repeat needs a number", result.stderr)

    def test_parallel_spawn_runs(self):
        data, _ = self.run_bench("spawn_true_par4_x200", "--repeat", "1")
        self.assertIsInstance(data["results_ms"]["spawn_true_par4_x200"], int)

    def test_spawn_on_any_cpu_needs_taskset(self):
        data, err = self.run_bench("spawn_true_any_cpu_x200", "--repeat", "1", path=self.make_bin(BASE_TOOLS))
        self.assertEqual({}, data["results_ms"])
        self.assertIn("spawn_true_any_cpu_x200      skipped (no taskset)", err)
        data, _ = self.run_bench("spawn_true_any_cpu_x200", "--repeat", "1",
                                 path=self.make_bin(["awk", "taskset"]))
        self.assertIsInstance(data["results_ms"]["spawn_true_any_cpu_x200"], int)

    def test_fast_path_spawn_variants_need_the_fast_path(self):
        data, err = self.run_bench("spawn_true_no_patch_x200,spawn_true_fp_off_x200", "--repeat", "1")
        self.assertEqual({}, data["results_ms"])
        self.assertIn("spawn_true_no_patch_x200     skipped (fast path off)", err)
        self.assertIn("spawn_true_fp_off_x200       skipped (fast path off)", err)

    def test_fast_path_spawn_variants_run_with_it(self):
        os.environ["PAGURUS_BACKEND"] = "proot-fastpath"
        self.addCleanup(os.environ.pop, "PAGURUS_BACKEND")
        data, _ = self.run_bench("spawn_true_no_patch_x200,spawn_true_fp_off_x200", "--repeat", "1")
        self.assertEqual(["spawn_true_no_patch_x200", "spawn_true_fp_off_x200"], list(data["results_ms"]))

    def test_tests_without_their_tool_are_skipped(self):
        data, err = self.run_bench("rg_repo,npm_ci,pip_install,gradle_build", "--net", str(self.make_repo()),
                                   path=self.make_bin(BASE_TOOLS))
        self.assertEqual({}, data["results_ms"])
        for line in ["rg_repo", "skipped (no rg)", "npm_ci", "skipped (no npm)", "pip_install",
                     "skipped (no python3-venv)", "gradle_build", "skipped (no gradle or javac)"]:
            self.assertIn(line, err)

    def test_npm_and_pip_need_net(self):
        data, err = self.run_bench("npm_ci,pip_install")
        self.assertEqual({}, data["results_ms"])
        self.assertIn("npm and pip tests skipped (pass --net)", err)

    def test_setup_installs_only_missing_packages(self):
        path = self.make_bin(BASE_TOOLS, ["sudo", "apt-get", "gradle"])
        self.run_bench("none", "--setup", path=path)
        installs = [line for line in self.stub_log().splitlines() if " install " in line]
        self.assertEqual(1, len(installs), self.stub_log())
        self.assertTrue(installs[0].endswith("install -y -q curl unzip ripgrep npm default-jdk-headless python3-venv"),
                        installs[0])

    def gradle_setup(self, checksum=None):
        """Runs --setup with all packages present and a curl that serves a fake Gradle zip."""
        dist = self.tmp / "dist"
        gradle = dist / f"gradle-{GRADLE_VERSION}" / "bin" / "gradle"
        gradle.parent.mkdir(parents=True)
        self.write_script(gradle, f'echo "gradle $*" >>"{self.tmp}/stub.log"')
        zip_path = Path(shutil.make_archive(str(self.tmp / "gradle"), "zip", dist))
        (self.tmp / "gradle.sha256").write_text(checksum or hashlib.sha256(zip_path.read_bytes()).hexdigest())
        path = self.make_bin(BASE_TOOLS + ["cp", "python3", "unzip"], ["sudo", "apt-get", "rg", "npm", "javac"])
        self.write_script(Path(path) / "curl", f"""
out=; url=
while (( $# )); do case $1 in -o) out=$2; shift ;; -*) ;; *) url=$1 ;; esac; shift; done
[[ $url == https://services.gradle.org/distributions/gradle-{GRADLE_VERSION}-bin.zip* ]] || exit 22
if [[ $url == *.sha256 ]]; then cat "{self.tmp}/gradle.sha256"; else cp "{zip_path}" "$out"; fi""")
        env = dict(os.environ, HOME=str(self.tmp), PAGURUS_BENCH_DIR=str(self.tmp / "work"),
                   PAGURUS_BENCH_ONLY="gradle_build", PATH=path)
        return subprocess.run([shutil.which("bash"), str(SCRIPT), "--setup"], env=env, capture_output=True,
                              text=True)

    @unittest.skipUnless(shutil.which("unzip"), "unzip is not installed")
    def test_setup_downloads_gradle_and_the_bench_uses_it(self):
        result = self.gradle_setup()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertNotIn("apt-get", self.stub_log())
        self.assertIn("gradle -p", self.stub_log())
        self.assertIsInstance(json.loads(result.stdout)["results_ms"]["gradle_build"], int)
        self.assertFalse((self.tmp / "work" / "gradle.zip").exists())

    @unittest.skipUnless(shutil.which("unzip"), "unzip is not installed")
    def test_setup_rejects_a_gradle_zip_with_the_wrong_checksum_and_goes_on(self):
        result = self.gradle_setup(checksum="0" * 64)
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertIn("installing Gradle failed; gradle_build will be skipped", result.stderr)
        self.assertEqual({}, json.loads(result.stdout)["results_ms"])
        self.assertFalse((self.tmp / "work" / f"gradle-{GRADLE_VERSION}").exists())
        self.assertFalse((self.tmp / "work" / "gradle.zip").exists())

    def test_unknown_option_fails(self):
        result = subprocess.run(["bash", str(SCRIPT), "--nope"], capture_output=True, text=True)
        self.assertEqual(2, result.returncode)
        self.assertIn("unknown option: --nope", result.stderr)

    @unittest.skipUnless(shutil.which("rg"), "rg is not installed")
    def test_rg_without_matches_still_counts(self):
        data, _ = self.run_bench("rg_repo", str(self.make_repo()))
        self.assertIsInstance(data["results_ms"]["rg_repo"], int)


if __name__ == "__main__":
    unittest.main()
