# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for tools/icons/material-symbols (without downloading)."""
import importlib.machinery
import importlib.util
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
SCRIPT = ROOT / "tools" / "icons" / "material-symbols"


def load():
    loader = importlib.machinery.SourceFileLoader("material_symbols", str(SCRIPT))
    spec = importlib.util.spec_from_loader("material_symbols", loader)
    module = importlib.util.module_from_spec(spec)
    loader.exec_module(module)
    return module


SOURCE = """<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="24dp"
    android:viewportHeight="960"
    android:tint="?attr/colorControlNormal">
  <path android:fillColor="@android:color/white" android:pathData="M0,0Z"/>
</vector>
"""


class MaterialSymbolsTest(unittest.TestCase):
    def setUp(self):
        self.tool = load()

    def test_convert_drops_the_theme_tint_and_names_the_source(self):
        out = self.tool.convert(SOURCE, "stop", True)
        self.assertNotIn("android:tint", out)
        self.assertIn('android:viewportHeight="960">', out)
        self.assertTrue(out.startswith('<!-- Material Symbols Rounded "stop" (filled), Apache-2.0'))
        self.assertIn(self.tool.COMMIT[:12], out)

    def test_convert_refuses_what_is_not_a_drawable(self):
        with self.assertRaises(ValueError):
            self.tool.convert("<html>404</html>", "stop", False)

    def test_source_url_is_pinned_and_rounded(self):
        self.assertEqual(
            f"https://raw.githubusercontent.com/google/material-design-icons/{self.tool.COMMIT}"
            "/symbols/android/stop/materialsymbolsrounded/stop_fill1_24px.xml",
            self.tool.source_url("stop", True),
        )
        self.assertTrue(self.tool.source_url("menu", False).endswith("/menu/materialsymbolsrounded/menu_24px.xml"))

    def test_parse(self):
        self.assertEqual(("stop", True), self.tool.parse("stop:fill"))
        self.assertEqual(("arrow_upward", False), self.tool.parse("arrow_upward"))
        for bad in ("Stop", "stop:bold", "../x", ""):
            with self.assertRaises(ValueError):
                self.tool.parse(bad)


if __name__ == "__main__":
    unittest.main()
