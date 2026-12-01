# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for tools/release/changelog-section."""
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
SCRIPT = ROOT / "tools" / "release" / "changelog-section"

CHANGELOG = """# Changelog

Intro.

## 0.2.0 — 2027-01-10

New things.

### Fixed

- A bug.

## 0.1.0 — 2026-12-01

First.
"""


class ChangelogSectionTest(unittest.TestCase):
    def section(self, version, text=CHANGELOG):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "CHANGELOG.md"
            path.write_text(text)
            return subprocess.run([str(SCRIPT), version, str(path)], capture_output=True, text=True, check=True).stdout

    def test_a_section_up_to_the_next_version(self):
        self.assertEqual(self.section("0.2.0"), "\nNew things.\n\n### Fixed\n\n- A bug.\n\n")

    def test_the_last_section(self):
        self.assertEqual(self.section("0.1.0"), "\nFirst.\n")

    def test_a_missing_version_prints_nothing(self):
        self.assertEqual(self.section("0.3.0"), "")
        self.assertEqual(self.section("0.1"), "")

    def test_the_real_changelog_has_the_current_version(self):
        version = next(line.split("=", 1)[1].strip() for line in (ROOT / "gradle.properties").read_text().splitlines()
                       if line.startswith("pagurus.version="))
        if version == "0.0.0":
            self.skipTest("no version released yet")
        out = subprocess.run([str(SCRIPT), version, str(ROOT / "CHANGELOG.md")], capture_output=True, text=True, check=True).stdout
        self.assertTrue(out.strip(), f"CHANGELOG.md has no section for {version}")


if __name__ == "__main__":
    unittest.main()
