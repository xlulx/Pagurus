# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for guest/bin/pagurus-desktop, run on the host with stand-ins for the programs it runs."""
import fcntl
import os
import socket
import struct
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
SCRIPT = ROOT / "guest" / "bin" / "pagurus-desktop"


class DesktopScriptTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.home = self.root / "home"
        self.home.mkdir()
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.log = self.root / "log"
        self.fake("dpkg-query", 'printf installed')
        self.fake("dbus-run-session", 'echo "dbus-run-session $* WAYLAND_DISPLAY=$WAYLAND_DISPLAY '
                                      'WLR_BACKENDS=$WLR_BACKENDS QT_QPA_PLATFORM=$QT_QPA_PLATFORM '
                                      'GSETTINGS_BACKEND=$GSETTINGS_BACKEND" >> "$LOG"')

    def tearDown(self):
        self.tmp.cleanup()

    def fake(self, name, body):
        path = self.bin / name
        path.write_text(f"#!/bin/bash\n{body}\n")
        path.chmod(0o755)

    def env(self, runtime_dir=None, display=None):
        env = {"PATH": f"{self.bin}:{os.environ['PATH']}", "HOME": str(self.home), "LOG": str(self.log)}
        if runtime_dir is not None:
            env["XDG_RUNTIME_DIR"] = str(runtime_dir)
        if display is not None:
            env["WAYLAND_DISPLAY"] = display
        return env

    def run_script(self, *args, runtime_dir=None, stdin="", display=None):
        return subprocess.run(["bash", str(SCRIPT), *args], env=self.env(runtime_dir, display), input=stdin,
                              capture_output=True, text=True)

    def install_for_the_app(self):
        """Like the app: the standard input stays open while the install runs."""
        reading, writing = os.pipe()
        try:
            return subprocess.run(["bash", str(SCRIPT), "install", "--yes", "--progress"], env=self.env(),
                                  stdin=reading, capture_output=True, text=True, timeout=30)
        finally:
            os.close(reading)
            os.close(writing)

    def fake_packages(self):
        self.fake("dpkg-query", '[[ ${@: -1} == labwc ]] || printf installed')
        self.fake("sudo", '"$@"')
        self.fake("dpkg", 'echo "dpkg $*" >> "$LOG"')

    @staticmethod
    def running(pid):
        try:
            return Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()[0] != "Z"
        except FileNotFoundError:
            return False

    @property
    def unfinished(self):
        return self.home / ".local/share/pagurus/desktop-install-unfinished"

    def runtime_with_socket(self, *names):
        runtime = self.root / "run"
        runtime.mkdir(exist_ok=True)
        for name in names or ["wayland-desktop"]:
            server = socket.socket(socket.AF_UNIX)
            server.bind(str(runtime / name))
            self.addCleanup(server.close)
        return runtime

    def logged(self):
        return self.log.read_text() if self.log.exists() else ""

    def test_syntax(self):
        subprocess.run(["bash", "-n", str(SCRIPT)], check=True)

    def test_setup_writes_the_settings_and_a_wallpaper(self):
        self.assertEqual(self.run_script("setup").returncode, 0)
        config = self.home / ".config"
        for name in ["labwc/autostart", "labwc/rc.xml", "lxqt/lxqt.conf", "lxqt/panel.conf",
                     "qterminal.org/qterminal.ini", "gtk-3.0/settings.ini", "gtk-4.0/settings.ini",
                     "glib-2.0/settings/keyfile"]:
            self.assertTrue((config / name).is_file(), name)
        rc = (config / "labwc/rc.xml").read_text()
        self.assertIn("<name>Pagurus</name>", rc)
        self.assertIn("<layout>icon:iconify,max,close</layout>", rc)
        lxqt = (config / "lxqt/lxqt.conf").read_text()
        self.assertIn("style=Breeze", lxqt)
        self.assertIn("icon_theme=breeze-dark", lxqt)
        panel = (config / "lxqt/panel.conf").read_text()
        self.assertIn("panels=panel2, panel1", panel)
        self.assertIn("plugins=fancymenu, quicklaunch, separator, taskbar", panel)
        self.assertIn("spaceType=lined", panel)
        self.assertIn(f"icon={self.home}/.local/share/pagurus/menu.svg", panel)
        self.assertIn("gtk-theme='Breeze-Dark'", (config / "glib-2.0/settings/keyfile").read_text())
        self.assertIn("<range>32</range>", rc)
        self.assertIn('<mousebind button="Left" action="Press"><action name="None" /></mousebind>', rc)
        menu = (config / "labwc/menu.xml").read_text()
        self.assertIn('command="qterminal"', menu)
        self.assertNotIn("Exit", menu)
        self.assertNotIn("pagurus-desktop scale", (config / "labwc/autostart").read_text())
        theme = self.home / ".local/share/themes/Pagurus/labwc"
        for name in ["themerc", "close-active.svg", "close_hover-inactive.svg", "iconify-active.svg",
                     "max-inactive.svg", "max_toggled-active.svg"]:
            self.assertTrue((theme / name).is_file(), name)
        panel_theme = self.home / ".local/share/lxqt/themes/Pagurus"
        self.assertIn("url(show-desktop.svg)", (panel_theme / "lxqt-panel.qss").read_text())
        self.assertTrue((panel_theme / "show-desktop.svg").is_file())
        self.assertIn("<svg", (self.home / ".local/share/pagurus/menu.svg").read_text())
        png = (self.home / ".local/share/pagurus/wallpaper.png").read_bytes()
        self.assertEqual(png[:8], b"\x89PNG\r\n\x1a\n")
        self.assertEqual(struct.unpack(">II", png[16:24]), (960, 540))

    def test_setup_keeps_changed_settings_and_updates_the_theme(self):
        self.run_script("setup")
        autostart = self.home / ".config/labwc/autostart"
        themerc = self.home / ".local/share/themes/Pagurus/labwc/themerc"
        autostart.write_text("mine\n")
        themerc.write_text("old\n")
        self.run_script("setup")
        self.assertEqual(autostart.read_text(), "mine\n")
        self.assertNotEqual(themerc.read_text(), "old\n")

    def test_setup_replaces_an_older_wallpaper(self):
        wallpaper = self.home / ".local/share/pagurus/wallpaper.png"
        wallpaper.parent.mkdir(parents=True)
        wallpaper.write_bytes(b"old")
        self.run_script("setup")
        self.assertEqual(wallpaper.read_bytes()[:8], b"\x89PNG\r\n\x1a\n")
        made = wallpaper.stat().st_mtime_ns
        self.run_script("setup")
        self.assertEqual(wallpaper.stat().st_mtime_ns, made)

    def test_reset_writes_the_defaults_and_keeps_the_old_settings(self):
        self.run_script("setup")
        config = self.home / ".config"
        (config / "labwc/autostart").write_text("mine\n")
        (config / "lxqt/lxqt.conf").write_text("[General]\ntheme=kvantum\n")
        result = self.run_script("reset")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("*.bak", result.stdout)
        self.assertEqual((config / "labwc/autostart.bak").read_text(), "mine\n")
        self.assertNotIn("pagurus-desktop scale", (config / "labwc/autostart").read_text())
        self.assertIn("theme=Pagurus", (config / "lxqt/lxqt.conf").read_text())
        self.assertTrue((config / "glib-2.0/settings/keyfile.bak").is_file())

    def test_scale_fits_the_screen(self):
        for mode, expected in [("2279x1052", "1.5"), ("2252x1026", "1.5"), ("2400x1080", "1.5"),
                               ("1920x1080", "1.5"), ("2560x1600", "2"), ("1000x500", "1")]:
            with self.subTest(mode=mode):
                self.log.unlink(missing_ok=True)
                self.fake_mode(mode)
                self.run_script("scale", display="wayland-1")
                self.assertEqual(self.logged(), f"wlr-randr --output WL-1 --scale {expected}\n")

    def fake_mode(self, mode):
        self.fake("wlr-randr", f'[[ $# -eq 0 ]] && printf "WL-1\\n  Modes:\\n    {mode} px (current)\\n" '
                               '|| echo "wlr-randr $*" >> "$LOG"')

    def test_scale_waits_for_the_screen_size(self):
        # wlroots' first size until the desktop is on screen: setting the scale then would keep it.
        self.fake("sleep", "true")
        count = self.root / "count"
        self.fake("wlr-randr", f'if [[ $# -eq 0 ]]; then n=$(( $(cat "{count}" 2>/dev/null || echo 0) + 1 )); '
                               f'echo $n > "{count}"; mode=1280x720; ((n > 300)) && mode=2252x1026; '
                               'printf "WL-1\\n  Modes:\\n    $mode px (current)\\n"; '
                               'else echo "wlr-randr $*" >> "$LOG"; fi')
        result = self.run_script("scale", display="wayland-1")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged(), "wlr-randr --output WL-1 --scale 1.5\n")

    def test_scale_stops_without_a_desktop(self):
        self.fake("wlr-randr", "exit 1")
        result = self.run_script("scale", display="wayland-1")
        self.assertEqual(result.returncode, 1)
        self.assertIn("no output", result.stderr)

    def test_scale_can_be_given(self):
        self.fake_mode("2252x1026")
        self.run_script("scale", "--now", "1.25", display="wayland-1")
        self.assertEqual(self.logged(), "wlr-randr --output WL-1 --scale 1.25\n")
        self.assertNotEqual(self.run_script("scale", "big").returncode, 0)

    def test_a_given_scale_does_not_wait(self):
        # Only the autostart waits for the screen's size; 1280x720 can be a real one.
        self.fake_mode("1280x720")
        result = self.run_script("scale", "--now", "1.5", display="wayland-1")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged(), "wlr-randr --output WL-1 --scale 1.5\n")

    def test_the_autostart_sets_the_scale_kept_last(self):
        # One given while it waited for the screen's size wins.
        self.fake("sleep", f'echo 1.5 > "{self.home}/.config/pagurus/desktop-scale"')
        count = self.root / "count"
        self.fake("wlr-randr", f'if [[ $# -eq 0 ]]; then n=$(( $(cat "{count}" 2>/dev/null || echo 0) + 1 )); '
                               f'echo $n > "{count}"; mode=1280x720; ((n > 1)) && mode=2252x1026; '
                               'printf "WL-1\\n  Modes:\\n    $mode px (current)\\n"; '
                               'else echo "wlr-randr $*" >> "$LOG"; fi')
        self.run_script("scale", "2")
        result = self.run_script("scale", display="wayland-1")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged(), "wlr-randr --output WL-1 --scale 1.5\n")

    def test_a_scale_that_cannot_be_saved_fails(self):
        (self.home / ".config").mkdir()
        (self.home / ".config/pagurus").write_text("not a folder")
        result = self.run_script("scale", "2")
        self.assertEqual(result.returncode, 1)
        self.assertIn("could not be saved", result.stderr)

    def test_failed_scale_replacement_preserves_previous_setting(self):
        self.assertEqual(self.run_script("scale", "1.5").returncode, 0)
        self.fake("mv", "exit 1")
        self.assertNotEqual(self.run_script("scale", "2").returncode, 0)
        self.assertEqual(self.run_script("status").stdout, "installed 1.5\n")

    def test_startup_sets_scale_even_with_custom_autostart(self):
        self.run_script("setup")
        autostart = self.home / ".config/labwc/autostart"
        autostart.write_text("mine\n")
        self.fake("labwc", 'printf "%s\n" "$@" >> "$LOG"')
        with self.session() as session:
            self.assertEqual(session.wait(timeout=10), 0)
        self.assertEqual(self.logged(), "-s\npagurus-desktop started\n")
        self.assertEqual(autostart.read_text(), "mine\n")

    def logged_lines_until(self, line, seconds=10):
        deadline = time.monotonic() + seconds
        while line not in self.logged().splitlines() and time.monotonic() < deadline:
            time.sleep(0.05)
        return self.logged().splitlines()

    def test_startup_types_from_the_app_and_sets_the_scale(self):
        self.fake("pagurus-input", 'echo "pagurus-input WAYLAND_DISPLAY=$WAYLAND_DISPLAY" >> "$LOG"')
        self.run_script("scale", "2")
        self.fake_mode("2252x1026")
        result = self.run_script("started", runtime_dir=self.runtime_with_socket("wayland-1"), display="wayland-1")
        self.assertEqual(result.returncode, 0, result.stderr)
        logged = self.logged_lines_until("pagurus-input WAYLAND_DISPLAY=wayland-1")
        self.assertIn("pagurus-input WAYLAND_DISPLAY=wayland-1", logged)
        self.assertIn("wlr-randr --output WL-1 --scale 2", logged)

    def test_typing_starts_again_after_it_ends_while_labwc_is_there(self):
        # Fails once, then ends well, as when the app drops it; labwc goes after the third.
        self.fake("pagurus-input", 'echo typing >> "$LOG"; n=$(grep -c typing "$LOG")\n'
                                   '((n >= 3)) && rm "$XDG_RUNTIME_DIR/$WAYLAND_DISPLAY" && echo done >> "$LOG"\n'
                                   '((n != 1))')
        self.fake_mode("2252x1026")
        self.run_script("started", runtime_dir=self.runtime_with_socket("wayland-1"), display="wayland-1")
        logged = self.logged_lines_until("done")
        time.sleep(1.5)
        self.assertEqual(self.logged().splitlines().count("typing"), 3, logged)

    def test_typing_is_started_a_few_times_only(self):
        self.fake("pagurus-input", 'echo typing >> "$LOG"')
        self.fake_mode("2252x1026")
        self.run_script("started", runtime_dir=self.runtime_with_socket("wayland-1"), display="wayland-1")
        time.sleep(6.5)
        self.assertEqual(self.logged().splitlines().count("typing"), 5)

    def test_typing_is_not_started_again_without_labwc(self):
        self.fake("pagurus-input", 'echo typing >> "$LOG"; exit 1')
        self.fake_mode("2252x1026")
        self.run_script("started", runtime_dir=self.runtime_with_socket("wayland-1"), display="wayland-gone")
        self.logged_lines_until("typing")
        time.sleep(1.5)
        self.assertEqual(self.logged().splitlines().count("typing"), 1)

    def test_a_given_scale_is_kept_for_the_next_start(self):
        result = self.run_script("scale", "2")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged(), "")
        self.assertEqual(self.run_script("status").stdout, "installed 2\n")
        self.fake_mode("2252x1026")
        self.run_script("scale", display="wayland-1")
        self.assertEqual(self.logged(), "wlr-randr --output WL-1 --scale 2\n")

    def test_auto_forgets_the_kept_scale(self):
        self.run_script("scale", "2")
        self.run_script("scale", "auto")
        self.assertEqual(self.run_script("status").stdout, "installed auto\n")

    def fake_outputs(self):
        self.fake("wlr-randr", '[[ $# -eq 0 ]] && printf "WL-1\\n    2252x1026 px (current)\\n" '
                               '|| echo "wlr-randr $* on $WAYLAND_DISPLAY" >> "$LOG"')

    def test_scale_from_outside_goes_to_the_desktop_that_named_itself(self):
        # The app runs it with the compositor's own socket; another desktop's socket is not taken.
        self.fake_outputs()
        runtime = self.runtime_with_socket("wayland-0", "wayland-desktop", "wayland-1", "wayland-2")
        result = self.run_script("scale", runtime_dir=runtime, display="wayland-1")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual((runtime / "pagurus-desktop.display").read_text(), "wayland-1\n")
        self.log.unlink()
        result = self.run_script("scale", "--now", "1", runtime_dir=runtime, display="wayland-0")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged(), "wlr-randr --output WL-1 --scale 1 on wayland-1\n")

    def test_scale_from_outside_before_the_desktop_is_ready_is_only_kept(self):
        # Its autostart sets the kept one.
        self.fake_outputs()
        runtime = self.runtime_with_socket("wayland-0", "wayland-desktop", "wayland-1")
        result = self.run_script("scale", "--now", "1.5", runtime_dir=runtime, display="wayland-0")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged(), "")
        self.assertEqual(self.run_script("status").stdout, "installed 1.5\n")

    def test_a_desktop_that_is_gone_is_not_named(self):
        self.fake_outputs()
        runtime = self.runtime_with_socket("wayland-0")
        (runtime / "pagurus-desktop.display").write_text("wayland-1\n")
        result = self.run_script("scale", "--now", "1", runtime_dir=runtime, display="wayland-0")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged(), "")

    def test_status(self):
        self.assertEqual(self.run_script("status").stdout, "installed auto\n")
        self.fake("dpkg-query", '[[ ${@: -1} == labwc ]] || printf installed')
        self.assertEqual(self.run_script("status").stdout, "missing auto\n")

    def test_install_does_not_start(self):
        self.fake_packages()
        self.fake("apt-get", 'echo "apt-get $*" >> "$LOG"')
        result = self.run_script("install", "--yes")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged().splitlines(), ["apt-get update",
                                                       "apt-get install -y --no-install-recommends labwc"])
        self.assertIn("Desktop tab", result.stdout)
        self.assertTrue((self.home / ".config/labwc/autostart").is_file())
        self.assertFalse(self.unfinished.exists())

    def test_install_after_one_that_did_not_finish_sets_up_its_packages_first(self):
        self.fake_packages()
        self.fake("apt-get", 'echo "apt-get $*" >> "$LOG"')
        self.unfinished.parent.mkdir(parents=True)
        self.unfinished.touch()
        result = self.run_script("install", "--yes")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged().splitlines()[0], "dpkg --configure -a")
        self.assertFalse(self.unfinished.exists())

    def test_an_install_that_did_not_finish_is_not_installed_and_installing_finishes_it(self):
        self.fake("sudo", '"$@"')
        self.fake("dpkg", 'echo "dpkg $*" >> "$LOG"')
        self.unfinished.parent.mkdir(parents=True)
        self.unfinished.touch()
        self.assertEqual(self.run_script("status").stdout, "missing auto\n")
        result = self.run_script("install", "--yes")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged().splitlines(), ["dpkg --configure -a"])
        self.assertFalse(self.unfinished.exists())
        self.assertEqual(self.run_script("status").stdout, "installed auto\n")

    def test_finishing_an_install_asks_first_without_yes(self):
        self.fake("sudo", '"$@"')
        self.fake("dpkg", 'echo "dpkg $*" >> "$LOG"')
        self.unfinished.parent.mkdir(parents=True)
        self.unfinished.touch()
        result = self.run_script("install", stdin="n\n")
        self.assertEqual(result.returncode, 1)
        self.assertIn("did not finish", result.stdout)
        self.assertEqual(self.logged(), "")
        self.assertTrue(self.unfinished.exists())

    def test_one_install_at_a_time(self):
        self.fake_packages()
        self.fake("apt-get", 'echo "apt-get $*" >> "$LOG"')
        self.unfinished.parent.mkdir(parents=True)
        held = os.open(self.unfinished.parent, os.O_RDONLY)
        self.addCleanup(os.close, held)
        fcntl.flock(held, fcntl.LOCK_EX)
        result = self.run_script("install", "--yes")
        self.assertEqual(result.returncode, 1)
        self.assertIn("another install", result.stderr)
        self.assertEqual(self.logged(), "")
        fcntl.flock(held, fcntl.LOCK_UN)
        self.assertEqual(self.run_script("install", "--yes").returncode, 0)

    def test_install_does_not_follow_a_link_in_place_of_its_mark(self):
        self.fake_packages()
        self.fake("apt-get", '[[ $* == *install* ]] || exit 0; exit 100')
        target = self.root / "target"
        target.write_text("kept\n")
        self.unfinished.parent.mkdir(parents=True)
        self.unfinished.symlink_to(target)
        self.run_script("install", "--yes")
        self.assertEqual(target.read_text(), "kept\n")
        self.assertFalse(self.unfinished.is_symlink())
        self.assertTrue(self.unfinished.exists())

    def test_install_with_progress_asks_first_without_yes(self):
        self.fake_packages()
        self.fake("apt-get", 'echo "apt-get $*" >> "$LOG"')
        result = self.run_script("install", "--progress", stdin="n\n")
        self.assertEqual(result.returncode, 1)
        self.assertIn("not installed", result.stderr)
        self.assertEqual(self.logged(), "")
        result = self.run_script("install", "--progress", stdin="y\n")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("apt-get update -q", self.logged())

    def test_install_for_the_app_reports_progress(self):
        self.fake_packages()
        self.fake("apt-get", 'echo "apt-get $*" >> "$LOG"\n'
                             '[[ $* == *install* ]] || exit 0\n'
                             'printf "%s\\n" "dlstatus:1:0.0000:Retrieving" "dlstatus:3:40.5:Retrieving" Unpacking \\\n'
                             '  "pmstatus:libc6:arm64:20:Installing" "pmstatus:labwc:100:Installed"')
        result = self.install_for_the_app()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.splitlines(), [
            "The desktop needs 1 packages (about 160 MB to download, 650 MB on disk):", "  labwc",
            "progress 0", "progress 0", "progress 20", "Unpacking", "progress 60", "progress 100", "progress 100",
            "The desktop is installed. Open it in the Desktop tab."])
        self.assertEqual(self.logged().splitlines(), [
            "apt-get update -q",
            "apt-get install -y -q --no-install-recommends -o APT::Status-Fd=1 labwc"])
        self.assertFalse(self.unfinished.exists())

    def test_install_for_the_app_fails_when_apt_does(self):
        self.fake_packages()
        self.fake("apt-get", '[[ $* == *install* ]] || exit 0; echo "pmstatus:labwc:50:Installing"; exit 100')
        result = self.install_for_the_app()
        self.assertEqual(result.returncode, 1)
        self.assertIn("could not be installed", result.stderr)
        self.assertNotIn("progress 100", result.stdout)
        self.assertTrue(self.unfinished.exists())

    def test_install_for_the_app_ends_with_apt_s_error(self):
        self.fake_packages()
        self.fake("apt-get", '[[ $* == *install* ]] || exit 0; echo "E: Unable to fetch labwc" >&2; exit 100')
        result = self.install_for_the_app()
        self.assertEqual(result.returncode, 1)
        self.assertEqual(result.stdout.splitlines()[-1], "E: Unable to fetch labwc")
        self.assertEqual(result.stderr, "")

    def test_install_for_the_app_stops_when_its_input_closes(self):
        self.fake_packages()
        self.fake("apt-get", '[[ $* == *install* ]] || exit 0; sleep 60 & echo "apt-get $!" >> "$LOG"; wait')
        install = subprocess.Popen(["bash", str(SCRIPT), "install", "--yes", "--progress"], env=self.env(),
                                   stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        self.addCleanup(lambda: install.poll() is None and install.kill())
        deadline = time.monotonic() + 10
        while "apt-get" not in self.logged():
            self.assertLess(time.monotonic(), deadline, "apt-get did not start")
            time.sleep(0.05)
        install.stdin.close()
        self.assertNotEqual(install.wait(timeout=10), 0)
        apt = int(self.logged().split()[-1])
        deadline = time.monotonic() + 10
        while self.running(apt):
            self.assertLess(time.monotonic(), deadline, "apt-get still runs")
            time.sleep(0.05)
        self.assertTrue(self.unfinished.exists())

    def test_only_the_app_starts_the_desktop(self):
        result = self.run_script()
        self.assertEqual(result.returncode, 1)
        self.assertIn("Desktop tab", result.stderr)

    def test_run_needs_the_screen(self):
        result = self.run_script("run")
        self.assertEqual(result.returncode, 1)
        self.assertIn("screen is not open", result.stderr)
        self.assertEqual(self.logged(), "")

    def test_run_needs_the_packages(self):
        self.fake("dpkg-query", '[[ ${@: -1} == labwc ]] || printf installed')
        result = self.run_script("run", runtime_dir=self.runtime_with_socket())
        self.assertEqual(result.returncode, 1)
        self.assertIn("not installed", result.stderr)
        self.assertEqual(self.logged(), "")

    def test_run_starts_a_session_nested(self):
        result = self.run_script("run", runtime_dir=self.runtime_with_socket())
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged(), f"dbus-run-session -- bash {SCRIPT} session WAYLAND_DISPLAY=wayland-desktop "
                                        "WLR_BACKENDS=wayland QT_QPA_PLATFORM=wayland GSETTINGS_BACKEND=keyfile\n")
        self.assertTrue((self.home / ".config/labwc/autostart").is_file())

    def session(self, runtime=None):
        env = {"PATH": f"{self.bin}:{os.environ['PATH']}", "HOME": str(self.home), "LOG": str(self.log)}
        if runtime is not None:
            env["XDG_RUNTIME_DIR"] = str(runtime)
        return subprocess.Popen(["bash", str(SCRIPT), "session"], env=env, stdin=subprocess.PIPE,
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def test_closing_the_input_stops_the_desktop(self):
        self.fake("labwc", 'trap \'echo "labwc got TERM" >> "$LOG"; exit 0\' TERM; while :; do sleep 0.05; done')
        session = self.session()
        with self.assertRaises(subprocess.TimeoutExpired):
            session.wait(timeout=0.5)
        session.stdin.close()
        self.assertEqual(session.wait(timeout=10), 0)
        self.assertEqual(self.logged(), "labwc got TERM\n")

    def test_the_session_ends_with_labwc(self):
        # Its input stays open: the app learns that the desktop ended by itself.
        self.fake("labwc", "exit 3")
        session = self.session()
        try:
            self.assertEqual(session.wait(timeout=10), 3)
        finally:
            session.stdin.close()

    def test_a_desktop_that_ends_no_longer_names_itself(self):
        runtime = self.root / "run"
        runtime.mkdir()
        ready = runtime / "pagurus-desktop.display"
        self.fake("labwc", f'[[ -e "{ready}" ]] && echo "named while starting" >> "$LOG"; echo wayland-1 > "{ready}"')
        ready.write_text("wayland-9\n")
        session = self.session(runtime)
        try:
            self.assertEqual(session.wait(timeout=10), 0)
        finally:
            session.stdin.close()
        self.assertFalse(ready.exists())
        self.assertEqual(self.logged(), "")

if __name__ == "__main__":
    unittest.main()
