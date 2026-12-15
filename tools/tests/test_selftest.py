# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for guest/bin/pagurus-selftest, run on the host (no proot)."""
import os
import pwd
import shutil
import socket
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
SCRIPT = ROOT / "guest" / "bin" / "pagurus-selftest"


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
            user = pwd.getpwuid(os.geteuid()).pw_name
            expected = [f"FAIL  env: files look like {user}'s"]
            # The probe sets 1000:1000. A file owner can keep their UID and select any of their groups.
            if os.geteuid() != 1000 or 1000 not in {os.getegid(), *os.getgroups()}:
                expected.append("FAIL  env: chown succeeds")
            self.assertEqual(expected, failed)
        self.assertIn("PASS  link: both names count 2 links", result.stdout)
        self.assertIn("PASS  link: unlink one name while chmod runs on the other", result.stdout)
        self.assertIn("PASS  link: the last name goes after its hidden file", result.stdout)
        self.assertIn("PASS  link: no hidden files beside the names", result.stdout)
        self.assertIn("PASS  git: local clone", result.stdout)
        self.assertIn("PASS  git: local clone of the clone", result.stdout)
        self.assertIn("PASS  env: nproc sees every CPU", result.stdout)

    def run_nproc(self, nproc, cpus=None):
        """Runs the env checks with nproc printing [nproc] (8 with --all), and Android's cpuset listing [cpus]."""
        with tempfile.TemporaryDirectory() as tmp:
            stub = Path(tmp) / "nproc"
            stub.write_text(f'#!/bin/sh\n[ "$1" = --all ] && echo 8 || echo {nproc}\n')
            stub.chmod(0o755)
            cpuset = Path(tmp) / "cpuset"
            if cpus is not None:
                try:
                    group = Path("/proc/self/cpuset").read_text().strip()
                except OSError:
                    group = ""
                folder = Path(str(cpuset) + group)
                folder.mkdir(parents=True)
                (folder / "cpus").write_text(cpus + "\n")
            env = dict(os.environ, PAGURUS_SELFTEST_DIR=str(Path(tmp) / "work"), PAGURUS_CPUSET=str(cpuset),
                       PATH=f"{tmp}:{os.environ['PATH']}")
            return subprocess.run(["bash", "-c", 'umask 022 && exec "$@"', "sh", "bash", str(SCRIPT), "links"],
                                  env=env, capture_output=True, text=True).stdout

    def test_a_narrowed_cpu_set_fails(self):
        self.assertIn("FAIL  env: nproc sees every CPU\n      expected '8', got '1'", self.run_nproc(1))
        self.assertIn("FAIL  env: nproc sees every CPU\n      expected '5', got '1'", self.run_nproc(1, "0-3,6"))

    def test_the_cpus_android_gives_the_app_pass(self):
        self.assertIn("PASS  env: nproc sees every CPU", self.run_nproc(5, "0-3,6"))
        self.assertIn("PASS  env: nproc sees every CPU", self.run_nproc(8, "0-7"))

    def test_hidden_link_files_beside_the_names_fail(self):
        with tempfile.TemporaryDirectory() as tmp:
            stub = Path(tmp) / "ln"
            stub.write_text(f'#!/bin/sh\n{shutil.which("ln")} "$@" && touch .l2s.a0001\n')
            stub.chmod(0o755)
            env = dict(os.environ, PAGURUS_SELFTEST_DIR=str(Path(tmp) / "work"), PATH=f"{tmp}:{os.environ['PATH']}")
            result = subprocess.run(["bash", "-c", 'umask 022 && exec "$@"', "sh", "bash", str(SCRIPT), "links"],
                                    env=env, capture_output=True, text=True)
        self.assertIn("FAIL  link: no hidden files beside the names", result.stdout)

    @unittest.skipUnless(os.geteuid() == 0 and shutil.which("runuser"), "needs root and runuser")
    def test_dpkg_and_apt_are_skipped_for_a_user_without_sudo(self):
        with tempfile.TemporaryDirectory() as tmp:
            os.chmod(tmp, 0o755)
            script = Path(tmp) / "pagurus-selftest"
            shutil.copy(SCRIPT, script)
            script.chmod(0o755)
            result = subprocess.run(["runuser", "-u", "nobody", "--", "bash", str(script), "dpkg", "apt"],
                                    cwd=tmp, env=dict(os.environ, HOME=tmp), capture_output=True, text=True)
        self.assertIn("SKIP  dpkg: needs root, and sudo does not work", result.stdout)
        self.assertIn("SKIP  apt: needs root, and sudo does not work", result.stdout)
        self.assertNotIn("dpkg: install", result.stdout)

    def test_android_umask_fails(self):
        with tempfile.TemporaryDirectory() as tmp:
            env = dict(os.environ, PAGURUS_SELFTEST_DIR=str(Path(tmp) / "work"))
            result = subprocess.run(["bash", "-c", 'umask 077 && exec "$@"', "sh", "bash", str(SCRIPT), "links"],
                                    env=env, capture_output=True, text=True)
        self.assertEqual(1, result.returncode)
        self.assertIn("FAIL  env: umask is 022\n      expected '0022', got '0077'", result.stdout)

    def run_fastpath(self, status, log=None):
        with tempfile.TemporaryDirectory() as tmp:
            env = dict(os.environ, PAGURUS_SELFTEST_DIR=str(Path(tmp) / "work"), PAGURUS_FASTPATH=status,
                       PAGURUS_FASTPATH_LOG=str(Path(tmp) / "log"))
            if log is not None:
                (Path(tmp) / "log").write_text(log)
            return subprocess.run(["bash", "-c", 'umask 022 && exec "$@"', "sh", "bash", str(SCRIPT), "fastpath"],
                                  env=env, capture_output=True, text=True)

    def test_fastpath_shows_why_the_check_failed(self):
        result = self.run_fastpath("failed", "result: failed\nreason: off: not traced\n")
        self.assertEqual(1, result.returncode)
        self.assertIn("FAIL  fastpath: the app's check failed\n      result: failed\n      reason: off: not traced",
                      result.stdout)

    def test_fastpath_is_skipped_when_off_or_unchecked(self):
        for status, text in [("off", "turned off in Settings"), ("checking", "not checked yet")]:
            result = self.run_fastpath(status)
            self.assertIn("SKIP  fastpath: " + text, result.stdout)
            self.assertNotIn("FAIL  fastpath", result.stdout)

    def run_fastpath_on(self, svc_line, leftover=False):
        with tempfile.TemporaryDirectory() as tmp:
            stubs, guest_tmp = Path(tmp) / "bin", Path(tmp) / "tmp"
            stubs.mkdir()
            guest_tmp.mkdir()
            stub = stubs / "true"
            stub.write_text(f"#!/bin/sh\n[ -n \"$PROOT_FP_STATS\" ] && printf '%s\\n' '{svc_line}' >&2\nexit 0\n")
            stub.chmod(0o755)
            if leftover:
                (guest_tmp / ".droiddeck-svc-v3-0-ab.part-77").write_text("x")
            env = dict(os.environ, PAGURUS_SELFTEST_DIR=str(Path(tmp) / "work"), PAGURUS_FASTPATH="on",
                       PAGURUS_BACKEND="proot-fastpath", PAGURUS_FASTPATH_TMP=str(guest_tmp),
                       PATH=f"{stubs}:{os.environ['PATH']}")
            return subprocess.run(["bash", "-c", 'umask 022 && exec "$@"', "sh", "bash", str(SCRIPT), "fastpath"],
                                  env=env, capture_output=True, text=True)

    def test_fastpath_scan_cache(self):
        svc = "fastpath-svc[7]: 47 sites, 2 relay pages, 0 fast, 0 to proot; scan 0 us, patch 200 us, android 0, "
        name = "fastpath: later processes reuse the libc scan"
        self.assertIn("PASS  " + name, self.run_fastpath_on(svc + "cache 2 hit 0 miss").stdout)
        missed = self.run_fastpath_on(svc + "cache 0 hit 2 miss")
        self.assertIn("FAIL  " + name + "\n      " + svc + "cache 0 hit 2 miss", missed.stdout)
        left = self.run_fastpath_on(svc + "cache 2 hit 0 miss", leftover=True)
        self.assertIn("FAIL  " + name, left.stdout)
        self.assertIn("1 temporary files left in", left.stdout)
        self.assertIn("SKIP  fastpath: libc is not patched here", self.run_fastpath_on("").stdout)

    def run_desktop(self, runtime_dir=None, display="wayland-0"):
        with tempfile.TemporaryDirectory() as tmp:
            env = dict(os.environ, PAGURUS_SELFTEST_DIR=str(Path(tmp) / "work"))
            env.pop("WAYLAND_DISPLAY", None)
            env.pop("XDG_RUNTIME_DIR", None)
            if runtime_dir is not None:
                env.update(XDG_RUNTIME_DIR=str(runtime_dir), WAYLAND_DISPLAY=display)
            return subprocess.run(["bash", str(SCRIPT), "desktop"], env=env, capture_output=True, text=True)

    def test_desktop_is_skipped_when_not_running(self):
        result = self.run_desktop()
        self.assertIn("SKIP  desktop: not running when this terminal opened", result.stdout)
        self.assertNotIn("FAIL  desktop", result.stdout)

    @unittest.skipUnless(hasattr(socket, "AF_UNIX"), "needs Unix sockets")
    def test_desktop_connects_to_the_socket(self):
        with tempfile.TemporaryDirectory() as tmp:
            server = socket.socket(socket.AF_UNIX)
            server.bind(str(Path(tmp) / "wayland-0"))
            server.listen(1)
            nested = socket.socket(socket.AF_UNIX)
            nested.bind(str(Path(tmp) / "wayland-desktop"))
            try:
                result = self.run_desktop(Path(tmp))
            finally:
                server.close()
                nested.close()
            self.assertIn("PASS  desktop: the Wayland socket is there", result.stdout)
            self.assertIn("PASS  desktop: a client connects", result.stdout)
            self.assertIn("PASS  desktop: the socket for pagurus-desktop is there", result.stdout)
            missing = self.run_desktop(Path(tmp), display="wayland-1")
            self.assertIn("FAIL  desktop: the Wayland socket is there", missing.stdout)

    def test_shared_memory_works(self):
        self.assertIn("PASS  env: shared memory works", self.run_desktop().stdout)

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
