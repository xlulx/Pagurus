# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for guest/bin/pagurus-desktop, run on the host with stand-ins for the programs it runs."""
import os
import select
import shutil
import socket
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
                                      'QT_QPA_PLATFORM=$QT_QPA_PLATFORM GSETTINGS_BACKEND=$GSETTINGS_BACKEND" >> "$LOG"')
        self.fake("kwriteconfig6", 'echo "kwriteconfig6 $*" >> "$LOG.config"')
        # Reads what read() set for its key.
        self.fake("kreadconfig6", 'cat "$LOG.read.${@: -1}" 2>/dev/null; true')
        self.fake("plasma-apply-colorscheme", 'echo "$* $QT_QPA_PLATFORM" >> "$LOG.colors"')

    def tearDown(self):
        self.tmp.cleanup()

    def fake(self, name, body):
        path = self.bin / name
        path.write_text(f"#!/bin/bash\n{body}\n")
        path.chmod(0o755)

    def env(self, runtime_dir=None, display=None):
        env = {"PATH": f"{self.bin}:{os.environ['PATH']}", "HOME": str(self.home), "LOG": str(self.log),
               "AUDIT": str(self.audit)}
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
        self.fake("dpkg-query", '[[ ${@: -1} == kwin-wayland ]] || printf installed')
        self.fake("sudo", '"$@"')
        self.fake("dpkg", '[[ $1 != --audit ]] || exec cat "$AUDIT"; echo "dpkg $*" >> "$LOG"')

    @staticmethod
    def running(pid):
        try:
            return Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()[0] != "Z"
        except FileNotFoundError:
            return False

    @property
    def audit(self):
        """What the fake dpkg --audit prints."""
        return self.root / "audit"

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

    def configured(self):
        config = Path(f"{self.log}.config")
        return config.read_text() if config.exists() else ""

    def colors(self):
        applied = Path(f"{self.log}.colors")
        return applied.read_text() if applied.exists() else ""

    def read(self, key, value):
        """What kreadconfig6 finds for key."""
        Path(f"{self.log}.read.{key}").write_text(value + "\n")

    def test_syntax(self):
        subprocess.run(["bash", "-n", str(SCRIPT)], check=True)

    def test_setup_writes_the_settings_and_a_wallpaper(self):
        result = self.run_script("setup")
        self.assertEqual(result.returncode, 0, result.stderr)
        config = self.home / ".config"
        # The session starts the shell itself; the screen stays on and unlocked.
        self.assertIn("Hidden=true", (config / "autostart/org.kde.plasmashell.desktop").read_text())
        self.assertIn("Hidden=true", (config / "autostart/powerdevil.desktop").read_text())
        self.assertIn("--group InitialStart --key wizardRun true", self.configured())
        self.assertIn("--file kscreenlockerrc --group Daemon --key Autolock false", self.configured())
        # The app shows loading itself: no splash over the screen.
        self.assertIn("--file ksplashrc --group KSplash --key Engine none", self.configured())
        self.assertIn("name=default", (config / "plasmarc").read_text())
        for gtk in ["gtk-3.0", "gtk-4.0"]:
            self.assertIn("gtk-theme-name=Breeze-Dark", (config / gtk / "settings.ini").read_text())
            self.assertIn("gtk-font-name=Noto Sans 11", (config / gtk / "settings.ini").read_text())
        self.assertIn("color-scheme='prefer-dark'", (config / "glib-2.0/settings/keyfile").read_text())
        input_method = self.home / ".local/share/pagurus/pagurus-input.desktop"
        self.assertIn("Exec=/usr/local/bin/pagurus-input\n", input_method.read_text())
        self.assertEqual((self.home / ".local/share/pagurus/wallpaper.png").read_bytes()[:8], b"\x89PNG\r\n\x1a\n")

    def test_setup_sets_pagurus_look_once(self):
        result = self.run_script("setup")
        self.assertEqual(result.returncode, 0, result.stderr)
        data = self.home / ".local/share"
        colors = (data / "color-schemes/PagurusDark.colors").read_text()
        self.assertIn("Name=Pagurus Dark\n", colors)
        self.assertIn("[Colors:Window]\n", colors)
        self.assertIn("<svg", (data / "icons/hicolor/scalable/apps/pagurus.svg").read_text())
        self.assertEqual(self.colors(), "PagurusDark offscreen\n")
        for key in ["font", "menuFont", "toolBarFont"]:
            self.assertIn(f"--file kdeglobals --group General --key {key} Noto Sans,11,", self.configured())
        back = self.home / "Desktop/pagurus.desktop"
        self.assertIn("Exec=pagurus-desktop leave\n", back.read_text())
        self.assertTrue(os.access(back, os.X_OK))
        self.assertEqual((self.home / ".config/pagurus/desktop-look").read_text(), "1\n")
        # The user's changes stay.
        back.unlink()
        self.run_script("setup")
        self.assertFalse(back.exists())
        self.assertEqual(self.colors(), "PagurusDark offscreen\n")

    def test_setup_brings_pagurus_look_to_an_earlier_desktop(self):
        self.read("ColorScheme", "BreezeDark")
        self.read("name", "breeze-dark")
        self.read("font", "Noto Sans,10,-1,5,50,0,0,0,0,0")
        settings = self.home / ".config/gtk-3.0/settings.ini"
        settings.parent.mkdir(parents=True)
        settings.write_text("[Settings]\ngtk-font-name=Noto Sans 10\n")
        self.run_script("setup")
        self.assertEqual(self.colors(), "PagurusDark offscreen\n")
        self.assertIn("--file plasmarc --group Theme --key name default", self.configured())
        self.assertNotIn("--key font ", self.configured())
        self.assertIn("--key menuFont ", self.configured())
        self.assertEqual(settings.read_text(), "[Settings]\ngtk-font-name=Noto Sans 11\n")

    def test_setup_tries_the_look_again_after_a_failure(self):
        self.fake("plasma-apply-colorscheme", 'echo "$*" >> "$LOG.colors"; exit 1')
        self.run_script("setup")
        self.assertFalse((self.home / ".config/pagurus/desktop-look").exists())
        self.run_script("setup")
        self.assertEqual(self.colors(), "PagurusDark\nPagurusDark\n")

    def test_reset_sets_the_look_again(self):
        self.run_script("setup")
        self.run_script("reset")
        self.assertEqual(self.colors(), "PagurusDark offscreen\nPagurusDark offscreen\n")

    def test_desktop_icons_are_placed_once(self):
        self.run_script("setup")
        self.assertEqual((self.home / ".config/pagurus/desktop-icons").read_text().splitlines().count("pagurus"), 1)
        self.assertIn("Exec=pagurus-desktop leave\n",
                      (self.home / ".local/share/applications/pagurus.desktop").read_text())

    def test_the_look_waits_for_the_desktop_icons(self):
        (self.home / "Desktop").write_text("")
        self.run_script("setup")
        self.assertFalse((self.home / ".config/pagurus/desktop-look").exists())

    def test_an_earlier_desktop_gets_only_the_new_icons(self):
        (self.home / ".config/pagurus").mkdir(parents=True)
        (self.home / ".config/pagurus/desktop-look").write_text("1\n")
        self.run_script("setup")
        self.assertFalse((self.home / "Desktop/pagurus.desktop").exists())
        self.assertIn("pagurus\n", (self.home / ".config/pagurus/desktop-icons").read_text())

    def test_setup_keeps_the_user_s_colors(self):
        self.read("ColorScheme", "Mine")
        self.read("name", "mine")
        self.run_script("setup")
        self.assertEqual(self.colors(), "")
        self.assertNotIn("--file plasmarc", self.configured())

    def test_leave_asks_the_app(self):
        runtime = self.runtime_with_socket()
        result = self.run_script("leave", runtime_dir=runtime)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertTrue((runtime / "pagurus-desktop.leave").exists())

    def test_leave_needs_the_app_s_desktop(self):
        result = self.run_script("leave", runtime_dir=self.root)
        self.assertEqual(result.returncode, 1)
        self.assertIn("not open in the app", result.stderr)

    def test_setup_keeps_changed_settings(self):
        self.run_script("setup")
        plasmarc = self.home / ".config/plasmarc"
        plasmarc.write_text("mine\n")
        self.run_script("setup")
        self.assertEqual(plasmarc.read_text(), "mine\n")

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
        (config / "plasmarc").write_text("mine\n")
        (config / "plasma-org.kde.plasma.desktop-appletsrc").write_text("panels\n")
        result = self.run_script("reset")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("*.bak", result.stdout)
        self.assertEqual((config / "plasmarc.bak").read_text(), "mine\n")
        self.assertIn("name=default", (config / "plasmarc").read_text())
        self.assertEqual((config / "plasma-org.kde.plasma.desktop-appletsrc.bak").read_text(), "panels\n")
        self.assertFalse((config / "plasma-org.kde.plasma.desktop-appletsrc").exists())
        self.assertTrue((config / "glib-2.0/settings/keyfile.bak").is_file())

    def test_the_shell_is_kept_and_toggled(self):
        # The desktop shell until another is chosen.
        for shell in ["mobile", "desktop", "mobile"]:
            result = self.run_script("shell", "toggle")
            self.assertEqual((result.returncode, result.stdout), (0, shell + "\n"), result.stderr)
        self.assertEqual((self.home / ".config/pagurus/desktop-shell").read_text(), "mobile\n")
        self.assertEqual(self.run_script("status").stdout, "installed auto mobile\n")
        self.assertNotEqual(self.run_script("shell", "tablet").returncode, 0)

    def running_desktop(self):
        runtime = self.runtime_with_socket("wayland-1")
        (runtime / "pagurus-desktop.display").write_text("wayland-1\n")
        return runtime

    def test_the_shell_reaches_the_running_desktop(self):
        runtime = self.running_desktop()
        fifo = runtime / "pagurus-desktop.shell"
        os.mkfifo(fifo)
        reader = os.open(fifo, os.O_RDONLY | os.O_NONBLOCK)
        self.addCleanup(os.close, reader)
        result = self.run_script("shell", "mobile", runtime_dir=runtime)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(os.read(reader, 100), b"mobile\n")

    def test_the_shell_says_when_the_running_desktop_does_not_switch(self):
        runtime = self.running_desktop()
        result = self.run_script("shell", "desktop", runtime_dir=runtime)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("did not answer", result.stderr)
        self.assertEqual((self.home / ".config/pagurus/desktop-shell").read_text(), "desktop\n")

    def test_a_desktop_that_is_gone_is_not_told(self):
        runtime = self.runtime_with_socket("wayland-0")
        (runtime / "pagurus-desktop.display").write_text("wayland-1\n")
        result = self.run_script("shell", "desktop", runtime_dir=runtime, display="wayland-0")
        self.assertEqual((result.returncode, result.stdout), (0, "desktop\n"), result.stderr)

    def test_kwin_s_scale_is_kept_and_reaches_the_running_desktop(self):
        runtime = self.running_desktop()
        fifo = runtime / "pagurus-desktop.shell"
        os.mkfifo(fifo)
        reader = os.open(fifo, os.O_RDONLY | os.O_NONBLOCK)
        self.addCleanup(os.close, reader)
        result = self.run_script("output-scale", "3", runtime_dir=runtime)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(os.read(reader, 100), b"scale 3\n")
        self.assertEqual((self.home / ".config/pagurus/desktop-output-scale").read_text(), "3\n")

    def test_kwin_s_scale_is_whole(self):
        result = self.run_script("output-scale", "2.5")
        self.assertEqual(result.returncode, 1)
        self.assertIn("not a whole scale", result.stderr)
        self.assertFalse((self.home / ".config/pagurus/desktop-output-scale").exists())

    def test_a_given_scale_is_kept(self):
        result = self.run_script("scale", "2")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.run_script("status").stdout, "installed 2 desktop\n")

    def test_auto_forgets_the_kept_scale(self):
        self.run_script("scale", "2")
        self.assertEqual(self.run_script("scale", "auto").returncode, 0)
        self.assertEqual(self.run_script("status").stdout, "installed auto desktop\n")

    def test_a_scale_is_a_number(self):
        result = self.run_script("scale", "big")
        self.assertEqual(result.returncode, 1)
        self.assertIn("not a scale", result.stderr)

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
        self.assertEqual(self.run_script("status").stdout, "installed 1.5 desktop\n")

    def test_status(self):
        self.assertEqual(self.run_script("status").stdout, "installed auto desktop\n")
        self.fake("dpkg-query", '[[ ${@: -1} == kwin-wayland ]] || printf installed')
        self.assertEqual(self.run_script("status").stdout, "missing auto desktop\n")

    def test_install_does_not_start(self):
        self.fake_packages()
        self.fake("apt-get", 'echo "apt-get $*" >> "$LOG"')
        result = self.run_script("install", "--yes")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged().splitlines(), ["apt-get update",
                                                       "apt-get install -y --no-install-recommends kwin-wayland"])
        self.assertIn("Desktop tab", result.stdout)
        self.assertTrue((self.home / ".config/plasmarc").is_file())

    def test_install_after_one_that_did_not_finish_sets_up_its_packages_first(self):
        self.fake_packages()
        self.fake("apt-get", 'echo "apt-get $*" >> "$LOG"')
        self.audit.write_text("The following packages are only half configured\n")
        result = self.run_script("install", "--yes")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("half set up", result.stdout)
        self.assertEqual(self.logged().splitlines()[0], "dpkg --configure -a")

    def test_a_failed_repair_still_lets_apt_install(self):
        self.fake_packages()
        self.fake("dpkg", '[[ $1 != --audit ]] || exec cat "$AUDIT"; echo "dpkg $*" >> "$LOG"; exit 1')
        self.fake("apt-get", 'echo "apt-get $*" >> "$LOG"')
        self.audit.write_text("The following packages are only half configured\n")
        for args in [("install", "--yes"), ("install", "--yes", "--progress")]:
            self.log.unlink(missing_ok=True)
            result = self.install_for_the_app() if "--progress" in args else self.run_script(*args)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(self.logged().splitlines()[0], "dpkg --configure -a")
            self.assertTrue(self.logged().splitlines()[-1].startswith("apt-get install"))

    def test_an_installed_desktop_leaves_dpkg_alone(self):
        self.fake_packages()
        self.fake("dpkg-query", 'printf installed')
        self.audit.write_text("The following packages are only half configured\n")
        result = self.run_script("install", "--yes")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged(), "")
        self.assertEqual(self.run_script("status").stdout, "installed auto desktop\n")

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
                             '  "pmstatus:libc6:arm64:20:Installing" "pmstatus:kwin-wayland:100:Installed"')
        result = self.install_for_the_app()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.splitlines(), [
            "The desktop needs 1 packages (about 500 MB to download, 2 GB on disk):", "  kwin-wayland",
            "progress 0", "progress 0", "progress 20", "Unpacking", "progress 60", "progress 100", "progress 100",
            "The desktop is installed. Open it in the Desktop tab."])
        self.assertEqual(self.logged().splitlines(), [
            "apt-get update -q",
            "apt-get install -y -q --no-install-recommends -o APT::Status-Fd=1 kwin-wayland"])

    def test_install_progress_arrives_while_apt_runs(self):
        self.fake_packages()
        # Debian's awk, which reads a pipe in large blocks.
        if shutil.which("mawk"):
            self.fake("awk", 'exec mawk "$@"')
        self.fake("apt-get", '[[ $* == *install* ]] || exit 0\n'
                             'echo "dlstatus:1:40.0:Retrieving"\n'
                             'while [[ ! -e "$LOG.go" ]]; do sleep 0.1; done')
        reading, writing = os.pipe()
        install = subprocess.Popen(["bash", str(SCRIPT), "install", "--yes", "--progress"], env=self.env(),
                                   stdin=reading, stdout=subprocess.PIPE, text=True)
        try:
            lines = []
            deadline = time.monotonic() + 10
            while "progress 20" not in lines and select.select([install.stdout], [], [], deadline - time.monotonic())[0]:
                lines.append(install.stdout.readline().strip())
            self.assertIn("progress 20", lines)
        finally:
            Path(f"{self.log}.go").touch()
            install.wait(10)
            install.stdout.close()
            os.close(reading)
            os.close(writing)

    def test_install_for_the_app_fails_when_apt_does(self):
        self.fake_packages()
        self.fake("apt-get", '[[ $* == *install* ]] || exit 0; echo "pmstatus:kwin-wayland:50:Installing"; exit 100')
        result = self.install_for_the_app()
        self.assertEqual(result.returncode, 1)
        self.assertIn("could not be installed", result.stderr)
        self.assertNotIn("progress 100", result.stdout)

    def test_install_for_the_app_ends_with_apt_s_error(self):
        self.fake_packages()
        self.fake("apt-get", '[[ $* == *install* ]] || exit 0; echo "E: Unable to fetch kwin-wayland" >&2; exit 100')
        result = self.install_for_the_app()
        self.assertEqual(result.returncode, 1)
        self.assertEqual(result.stdout.splitlines()[-1], "E: Unable to fetch kwin-wayland")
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

    def test_install_removes_the_desktop_pagurus_had_before(self):
        self.fake_packages()
        self.fake("dpkg-query", 'case ${@: -1} in kwin-wayland | qterminal) ;; *) printf installed ;; esac')
        self.fake("apt-get", 'echo "apt-get $*" >> "$LOG"')
        (self.home / ".config/labwc").mkdir(parents=True)
        (self.home / ".config/labwc/rc.xml").write_text("<labwc_config/>\n")
        result = self.run_script("install", "--yes")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged().splitlines()[2],
                         "apt-get remove -y -q --autoremove labwc swaybg wlr-randr lxqt-panel lxqt-qtplugin "
                         "lxqt-themes pcmanfm-qt layer-shell-qt")

    def test_install_leaves_packages_pagurus_did_not_set_up(self):
        self.fake_packages()
        self.fake("apt-get", 'echo "apt-get $*" >> "$LOG"')
        result = self.run_script("install", "--yes")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertNotIn("remove", self.logged())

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
        self.fake("dpkg-query", '[[ ${@: -1} == kwin-wayland ]] || printf installed')
        result = self.run_script("run", runtime_dir=self.runtime_with_socket())
        self.assertEqual(result.returncode, 1)
        self.assertIn("not installed", result.stderr)
        self.assertEqual(self.logged(), "")

    def test_run_starts_a_session_of_its_own(self):
        result = self.run_script("run", runtime_dir=self.runtime_with_socket())
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn(f"dbus-run-session -- bash {SCRIPT} session WAYLAND_DISPLAY=wayland-desktop "
                      "QT_QPA_PLATFORM=wayland GSETTINGS_BACKEND=keyfile\n", self.logged())
        self.assertTrue((self.home / ".config/plasmarc").is_file())

    def session(self, runtime=None, data_dirs=None):
        """Like dbus-run-session: the session runs in its own, under a process of its own."""
        self.fake("plasma-mobile-envmanager", 'echo "envmanager $PLASMA_PLATFORM" >> "$LOG"')
        env = {"PATH": f"{self.bin}:{os.environ['PATH']}", "HOME": str(self.home), "LOG": str(self.log),
               "XDG_RUNTIME_DIR": str(runtime or self.root)}
        if data_dirs:
            env["XDG_DATA_DIRS"] = data_dirs
        session = subprocess.Popen(["setsid", "-w", "bash", "-c", 'bash "$0" session; exit $?', str(SCRIPT)],
                                   env=env, stdin=subprocess.PIPE, stdout=subprocess.DEVNULL,
                                   stderr=subprocess.DEVNULL)
        self.addCleanup(lambda: session.poll() is None and session.kill())
        return session

    def ended(self, session, timeout=10):
        try:
            return session.wait(timeout=timeout)
        finally:
            session.stdin.close()

    def test_closing_the_input_stops_the_desktop(self):
        self.fake("startplasma-wayland",
                  'trap \'echo "plasma got TERM" >> "$LOG"; exit 0\' TERM; while :; do sleep 0.05; done')
        session = self.session()
        with self.assertRaises(subprocess.TimeoutExpired):
            session.wait(timeout=0.5)
        session.stdin.close()
        self.assertEqual(session.wait(timeout=10), 0)
        self.assertIn("plasma got TERM\n", self.logged())

    def test_the_session_ends_with_plasma(self):
        # Its input stays open: the app learns that the desktop ended by itself.
        self.fake("startplasma-wayland", "exit 3")
        self.assertEqual(self.ended(self.session()), 3)

    def test_what_the_session_started_ends_with_it(self):
        # The shell's starter waits for KWin, which never comes.
        session = self.session()
        self.fake("startplasma-wayland", "sleep 0.5")
        self.assertEqual(self.ended(session), 0)
        found = subprocess.run(["pgrep", "-f", f"{SCRIPT} session"], capture_output=True, text=True).stdout.split()
        self.assertEqual(found, [])

    def test_the_session_starts_the_kept_shell_with_kwin_s_settings(self):
        self.fake("startplasma-wayland",
                  'echo "plasma $PLASMA_DEFAULT_SHELL $KWIN_WAYLAND_NO_PERMISSION_CHECKS" >> "$LOG"\n'
                  'echo "qt quick $QT_QUICK_BACKEND data $XDG_DATA_DIRS" >> "$LOG"')
        (self.home / ".config/pagurus").mkdir(parents=True)
        (self.home / ".config/pagurus/desktop-shell").write_text("desktop\n")
        output = self.home / ".config/kwinoutputconfig.json"
        output.write_text("[]\n")
        kwinrc = self.home / ".config/plasma-mobile/kwinrc"
        kwinrc.parent.mkdir(parents=True)
        kwinrc.write_text("[Wayland]\nInputMethod[$i]=maliit\nVirtualKeyboardEnabled=true\n")
        self.assertEqual(self.ended(self.session()), 0)
        self.assertIn("--key convergenceModeEnabled --notify true", self.configured())
        self.assertIn("envmanager phone:handset\n", self.logged())
        self.assertIn("plasma org.kde.plasma.desktop 1\n", self.logged())
        self.assertIn(f"qt quick software data {self.home}/.local/share/pagurus/desktop-data:"
                      "/usr/local/share:/usr/share\n", self.logged())
        self.assertFalse(output.exists())
        self.assertEqual(kwinrc.read_text(), "[Wayland]\nVirtualKeyboardEnabled=true\n")
        input_method = self.home / ".local/share/pagurus/pagurus-input.desktop"
        self.assertIn(f"--file kwinrc --group Wayland --key InputMethod {input_method}", self.configured())

    def test_the_session_s_home_screen_has_no_effects_software_cannot_draw(self):
        self.fake("startplasma-wayland", "exit 0")
        old = self.home / ".local/share/pagurus/desktop-data/plasma/plasmoids/org.kde.plasma.mobile.homescreen.folio"
        (old / "contents/ui").mkdir(parents=True)
        (old / "contents/ui/Gone.qml").write_text("")
        installed = self.root / "share/plasma/plasmoids/org.kde.plasma.mobile.homescreen.folio/contents/ui"
        (installed / "delegate").mkdir(parents=True)
        (installed / "delegate/AbstractDelegate.qml").write_text(
            "Item {\n    layer.enabled: root.shadow\n    layer.effect: DelegateShadow {}\n\n    Item {}\n}\n")
        (installed / "AppDrawerGrid.qml").write_text("GridView {\n    reuseItems: true\n    layer.enabled: true\n}\n")
        (installed / "AppDrawer.qml").write_text("""Item {
        AppDrawerGrid {
            id: appDrawerGrid
            opacity: 0 // we display with the opacity gradient below
        }

        MobileShell.FlickableOpacityGradient {
            anchors.fill: appDrawerGrid
            flickable: appDrawerGrid
        }
}
""")
        self.assertEqual(self.ended(self.session(data_dirs=f"{self.root}/none:{self.root}/share")), 0)
        copy = old / "contents/ui"
        self.assertFalse((copy / "Gone.qml").exists())
        self.assertEqual((copy / "delegate/AbstractDelegate.qml").read_text(),
                         "Item {\n    layer.enabled: false\n\n    Item {}\n}\n")
        self.assertEqual((copy / "AppDrawerGrid.qml").read_text(), "GridView {\n    reuseItems: true\n    clip: true\n}\n")
        self.assertEqual((copy / "AppDrawer.qml").read_text(),
                         "Item {\n        AppDrawerGrid {\n            id: appDrawerGrid\n        }\n\n}\n")

    def test_the_desktop_names_kwin_s_socket_once_the_shell_is_up(self):
        runtime = self.runtime_with_socket("wayland-0", "wayland-desktop")
        ready = runtime / "pagurus-desktop.display"
        ready.write_text("wayland-9\n")
        wallpaper = self.home / ".local/share/pagurus/wallpaper.png"
        (self.home / ".config/pagurus").mkdir(parents=True)
        (self.home / ".config/pagurus/desktop-output-scale").write_text("3\n")
        self.fake("kscreen-doctor", 'echo "kscreen-doctor $* on $WAYLAND_DISPLAY" >> "$LOG"')
        self.fake("pgrep", "exit 1")
        self.fake("plasmashell", 'echo "plasmashell $* on $WAYLAND_DISPLAY" >> "$LOG"')
        self.fake("dbus-send", f"""case $* in
  *NameHasOwner*) echo "boolean true" ;;
  *evaluateScript*) [[ $* == *"file://{wallpaper}"* ]] && echo "first look" >> "$LOG" && echo done ;;
esac""")
        self.fake("startplasma-wayland", f"""[[ -e "{ready}" ]] && echo "named while starting" >> "$LOG"
for _ in $(seq 150); do [[ -e "{ready}" ]] && break; sleep 0.1; done
echo "named $(cat "{ready}")" >> "$LOG\"""")
        session = self.session(runtime)
        # KWin's socket comes up a moment after it starts.
        time.sleep(0.3)
        server = socket.socket(socket.AF_UNIX)
        self.addCleanup(server.close)
        server.bind(str(runtime / "wayland-1"))
        self.assertEqual(self.ended(session, timeout=30), 0)
        started = [line for line in self.logged().splitlines() if not line.startswith("envmanager")]
        # KWin takes its kept scale before the shell draws.
        self.assertEqual(started, ["kscreen-doctor output.WL-0.scale.3 on wayland-1",
                                   "plasmashell -p org.kde.plasma.desktop on wayland-1", "first look",
                                   "named wayland-1"])
        self.assertFalse(ready.exists())


if __name__ == "__main__":
    unittest.main()
