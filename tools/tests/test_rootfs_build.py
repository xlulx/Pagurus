# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for guest/rootfs/build.sh, run with stand-ins for the programs it runs."""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
SCRIPT = ROOT / "guest" / "rootfs" / "build.sh"

# Runs mmdebstrap's shell hooks as it would, against a stand-in chroot, and records its arguments.
MMDEBSTRAP = r'''
printf '%s\n' "$@" > "$LOG.args"
take=
for arg; do
  [ -n "$take" ] && { : > "$arg"; take=; }
  [ "$arg" = trixie ] && take=1
  case $arg in
    --customize-hook=sync-in*|--customize-hook=copy-in*) ;;
    --customize-hook=*) sh -c "${arg#--customize-hook=}" hook "$TARGET" || exit 1 ;;
  esac
done
'''

FAKES = {
    "uname": "echo aarch64",
    "curl": 'while [ $# -gt 0 ]; do [ "$1" = -o ] && : > "$2"; shift; done',
    "sha256sum": 'cat > /dev/null; echo "5ad  -"',
    "dpkg-deb": 'mkdir -p "$3/usr/share/keyrings" && : > "$3/usr/share/keyrings/debian-archive-keyring.pgp"',
    "gpg": "true",
    "xz": 'cat "$4"; if [ -n "${RETARGET:-}" ]; then ln -sfn "$RETARGET" "$LINK"; fi',
    "mmdebstrap": MMDEBSTRAP,
    "chroot": 'shift; if [ "$1" = dpkg-query ]; then echo "base-files 13"; else echo "$*" >> "$LOG.chroot"; fi',
}


class RootfsBuildTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.bin = self.root / "bin"
        self.bin.mkdir()
        for name, body in FAKES.items():
            fake = self.bin / name
            fake.write_text("#!/bin/sh\n" + body + "\n")
            fake.chmod(0o755)
        (self.root / "target" / "tmp").mkdir(parents=True)
        self.log = self.root / "log"

    def tearDown(self):
        self.tmp.cleanup()

    def build(self, out, version, **env):
        env = dict(os.environ, PATH=f"{self.bin}:{os.environ['PATH']}", LOG=str(self.log),
                   TARGET=str(self.root / "target"), **env)
        return subprocess.run(["bash", str(SCRIPT), str(out), version], cwd=self.root, env=env, stdin=subprocess.DEVNULL,
                              capture_output=True, text=True, timeout=60)

    def test_builds_into_any_output_path_without_putting_it_in_hooks(self):
        out = self.root / "it's $(touch pwned) \"out\"\n"
        result = self.build(out, "7")

        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual("base-files 13\n", (out / "pagurus-rootfs-7.packages.txt").read_text())
        self.assertTrue((out / "pagurus-rootfs-7.tar.xz").exists())
        self.assertEqual("5ad  pagurus-rootfs-7.tar.xz\n", (out / "pagurus-rootfs-7.tar.xz.sha256").read_text())
        self.assertNotIn("it's", self.log.with_suffix(".args").read_text())
        self.assertEqual("/bin/sh /tmp/setup.sh 7\n", self.log.with_suffix(".chroot").read_text())
        self.assertFalse((self.root / "pwned").exists())

    def test_builds_into_a_relative_output_path_whatever_cdpath_says(self):
        elsewhere = self.root / "elsewhere"
        (elsewhere / "out").mkdir(parents=True)
        result = self.build("out", "7", CDPATH=str(elsewhere))

        self.assertEqual(0, result.returncode, result.stderr)
        self.assertTrue((self.root / "out" / "pagurus-rootfs-7.tar.xz.sha256").exists())
        self.assertEqual([], list((elsewhere / "out").iterdir()))

    def test_builds_into_an_output_path_through_a_link_and_up(self):
        (self.root / "real" / "child").mkdir(parents=True)
        (self.root / "out").mkdir()
        (self.root / "link").symlink_to(self.root / "real" / "child")
        result = self.build("link/../out", "7")

        self.assertEqual(0, result.returncode, result.stderr)
        self.assertTrue((self.root / "real" / "out" / "pagurus-rootfs-7.tar.xz.sha256").exists())

    def test_puts_the_whole_set_where_the_output_path_leads_at_the_end(self):
        first = self.root / "first"
        second = self.root / "second"
        first.mkdir()
        second.mkdir()
        link = self.root / "link"
        link.symlink_to(first)
        result = self.build(link, "7", RETARGET=str(second), LINK=str(link))

        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual([], list(first.iterdir()))
        self.assertEqual(["pagurus-rootfs-7.packages.txt", "pagurus-rootfs-7.tar.xz", "pagurus-rootfs-7.tar.xz.sha256"],
                         sorted(p.name for p in second.iterdir()))

    def test_fails_rather_than_put_a_file_inside_a_directory_of_its_name(self):
        out = self.root / "out"
        (out / "pagurus-rootfs-7.packages.txt").mkdir(parents=True)
        result = self.build(out, "7")

        self.assertNotEqual(0, result.returncode)
        self.assertEqual([], list((out / "pagurus-rootfs-7.packages.txt").iterdir()))
        self.assertFalse((out / "pagurus-rootfs-7.tar.xz.sha256").exists())

    def test_rejects_a_version_that_is_not_a_plain_word(self):
        for version in ["1'; touch pwned; '", "1 2", "-1", "1/2", "1$(id)"]:
            with self.subTest(version=version):
                result = self.build(self.root / "out", version)
                self.assertEqual(1, result.returncode)
                self.assertIn("VERSION may only have", result.stderr)
        self.assertFalse((self.root / "out").exists())


if __name__ == "__main__":
    unittest.main()
