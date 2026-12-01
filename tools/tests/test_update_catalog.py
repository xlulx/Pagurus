# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for tools/components/update-catalog."""
import hashlib
import json
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parent.parent / "components" / "update-catalog"


class UpdateCatalogTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.dir = Path(self.tmp.name)
        self.catalog = self.dir / "catalog.json"
        self.asset = self.dir / "pagurus-rootfs-2.tar.xz"
        self.asset.write_bytes(b"rootfs bytes")

    def tearDown(self):
        self.tmp.cleanup()

    def run_script(self, *args, check=True):
        return subprocess.run(["python3", "-I", str(SCRIPT), *map(str, args)], capture_output=True, text=True, check=check)

    def add(self, name="rootfs", version="2", url="https://example.com/r.tar.xz"):
        return self.run_script(self.catalog, name, "--version", version, "--url", url, "--file", self.asset)

    def test_creates_the_catalog_with_size_and_hash_from_the_file(self):
        self.add()
        entry = json.loads(self.catalog.read_text())["components"]["rootfs"]
        self.assertEqual(entry["version"], "2")
        self.assertEqual(entry["size"], len(b"rootfs bytes"))
        self.assertEqual(entry["sha256"], hashlib.sha256(b"rootfs bytes").hexdigest())
        self.assertEqual(entry["minAppVersionCode"], 1)

    def test_replaces_one_component_and_keeps_the_others(self):
        self.add(name="desktop", version="1")
        self.add(name="rootfs", version="1")
        self.add(name="rootfs", version="3")
        components = json.loads(self.catalog.read_text())["components"]
        self.assertEqual(components["rootfs"]["version"], "3")
        self.assertEqual(components["desktop"]["version"], "1")

    def test_refuses_plain_http(self):
        result = self.run_script(self.catalog, "rootfs", "--version", "1", "--url", "http://x/r",
                                 "--file", self.asset, check=False)
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(self.catalog.exists())

    def test_refuses_an_unknown_schema(self):
        self.catalog.write_text(json.dumps({"schema": 99, "components": {}}))
        result = self.run_script(self.catalog, "rootfs", "--version", "1", "--url", "https://x/r",
                                 "--file", self.asset, check=False)
        self.assertNotEqual(result.returncode, 0)


if __name__ == "__main__":
    unittest.main()
