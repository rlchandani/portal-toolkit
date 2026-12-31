# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""The phone app on its emulator, used as a person uses it. Looking, scrolling and tapping come from device.App; the rest is different:
another app, a phone's screen, and no keyboard on the screen (the emulator says it has one of its own)."""
import re

import device
from device import TMP, App
from results import Fault, Unproven

PACKAGE = "com.portalinstaller"
ADDRESS = "http://127.0.0.1:8723"       # the phone's own port 8723 leads to between.py, through adb
device.SCREENS["phone"] = (1080, 2400, 420)
NEVER = ("Update now", "Update", "Open", "Send")


def lowest(boxes: list):
    return max(boxes, key=lambda b: b.center[1], default=None)


class Phone(App):
    def __init__(self, dev, launcher, out, pause=None):
        super().__init__(dev, launcher, out, *([pause] if pause else []))
        self.size = "phone"

    # ---- the app ----

    def stop(self) -> None:
        self.pause(1)
        self.device.shell(f"am force-stop {PACKAGE}")
        self.pause(1)

    def open(self) -> None:
        told = self.device.shell(f"am start -W -n {PACKAGE}/.MainActivity", seconds=120)
        if "Error" in told:
            raise Unproven(f"the phone app did not start: {told[-160:]}")
        self.wait("the phone app", lambda s: s.package == PACKAGE, 60)
        self.pause(2)

    def again(self) -> None:
        self.stop()
        self.open()

    def install(self, apk, fresh: bool) -> None:
        if fresh:
            self.device.run("uninstall", PACKAGE, must=False, seconds=60)
        told = self.device.run("install", "-r", "-g", apk, seconds=240, must=False)
        if "Success" not in told:
            raise Fault(f"Android refuses {apk.name}: {told[-200:]}")
        self.device.shell(f"pm grant {PACKAGE} android.permission.POST_NOTIFICATIONS", must=False)      # not there before Android 13

    def version(self) -> tuple:
        """(code, name) as Android has it."""
        told = self.device.shell(f"dumpsys package {PACKAGE}", seconds=60)
        code, name = re.search(r"versionCode=(\d+)", told), re.search(r"versionName=(\S+)", told)
        if not code or not name:
            raise Unproven("Android does not say which version is installed")
        return int(code[1]), name[1]

    # ---- looking and touching ----

    def keyboard(self):
        return None

    def press(self, label: str, find=None) -> None:
        """Scrolls to it if it must. Things that would change another device for good are never pressed."""
        if label in NEVER:
            raise ValueError(f"this kit never presses “{label}”")
        find = find or (lambda s: self.button(s, label))
        self.tap(self.seek(f"the button “{label}”", find))

    def seek(self, what: str, wanted, tries: int = 7, step: float = 0.5):
        """A sheet opens half-way, and nothing in it can be scrolled then: it is pulled up first, as a person does."""
        screen = self.look()
        found = wanted(screen)
        if found:
            return found
        for handle in screen.named("Drag handle")[:1]:
            x, y = handle.box.center
            self.device.shell(f"input swipe {x} {y} {x} {max(100, y - 1100)} 400")
            self.pause(1.5)
        return super().seek(what, wanted, tries, step)

    def tab(self, label: str) -> None:
        """In the bar at the bottom: the same word can be on the page too. The tab that is open says it cannot be tapped, but it can: that
        closes the page that is open over it."""
        self.tap(self.wait(f"the tab “{label}”", lambda s: lowest([n.box for n in s.named(label) if n.box.top > 2000])))
        self.pause(1)

    def top(self) -> None:
        for _ in range(12):
            if not self.scroll(self.look(), up=False):
                return

    def page(self, title: str, row: str) -> None:
        """Home, then one row under "Manage"."""
        self.tab("Home")
        self.top()
        self.press(row)
        self.wait(f"the page {title}", lambda s: s.starting(title), 15)

    def write(self, number: int, text: str) -> None:
        """Into the field with this number on the screen, from the top: Compose does not always tell a field's label."""
        def fields(screen) -> list:
            return sorted((n for n in screen.nodes if n.kind.endswith("EditText") and not n.box.empty), key=lambda n: (n.box.top, n.box.left))
        self.wait(f"field {number + 1}", lambda s: len(fields(s)) > number, 12)
        self.tap(fields(self.look())[number].box)
        self.wait(f"the focus in field {number + 1}", lambda s: len(fields(s)) > number and fields(s)[number].focused, 8)
        # by keys: Android 14 refuses to have the text of a Compose field set from outside
        if had := fields(self.look())[number].text:
            self.device.shell("input keyevent KEYCODE_MOVE_END " + "KEYCODE_DEL " * (len(had) + 1))
            self.pause(0.5)
        self.device.shell("input text '" + text.replace(" ", "%s") + "'")
        self.pause(0.5)
        self.wait(f"{text!r} in field {number + 1}", lambda s: len(fields(s)) > number and fields(s)[number].text == text, 8)

    def switch(self, title: str):
        """(on?, box) of the switch in the row of this title."""
        def find(screen):
            for words in screen.named(title):
                row = [n for n in screen.nodes if n.clickable and not n.box.empty and n.kind.endswith("Switch") or
                       n.clickable and not n.box.empty and not n.text and not n.desc and n.box.left > 700]
                row = [n for n in row if abs(n.box.center[1] - words.box.center[1]) < 80]
                if row:
                    return min(row, key=lambda n: abs(n.box.center[1] - words.box.center[1]))
            return None
        node = self.seek(f"the switch of “{title}”", find)
        return node.checked, node.box

    # ---- pairing ----

    def pair(self, pin: str, address: bool = True) -> None:
        """In the dialog "Pair a Portal", which is open."""
        self.wait_for("Pair a Portal")
        if address:
            self.write(0, ADDRESS)
        self.write(1, pin)
        self.tap(self.wait("“Pair” can be pressed", lambda s: lowest(s.buttons("Pair"))))

    def connected(self, seconds: float = 30) -> None:
        self.wait("“Connected” in the header", lambda s: s.has("Connected") or "Connected," in " ".join(s.texts), seconds, fault=True)

    def files_are_there(self) -> bool:
        return "companion-sessions.json" in self.device.shell(f"ls /data/data/{PACKAGE}/no_backup/companion 2>/dev/null", must=False)


def prepare(phone: Phone, zone: str) -> str:
    """No network at all: the only way out is port 8723, which adb takes to between.py."""
    for command in ("svc wifi disable", "svc data disable", "settings put global auto_time 0", "settings put global auto_time_zone 0",
                    f"setprop persist.sys.timezone {zone}", "settings put global hide_error_dialogs 1",
                    "settings put global stay_on_while_plugged_in 7", "settings put system screen_off_timeout 2147483647",
                    "settings put secure show_ime_with_hard_keyboard 0", "settings put system accelerometer_rotation 0",
                    "settings put global window_animation_scale 0", "settings put global transition_animation_scale 0",
                    "settings put global animator_duration_scale 0"):
        phone.device.shell(command)
    phone.device.shell("locksettings set-disabled true", must=False)
    phone.device.shell("input keyevent KEYCODE_WAKEUP", must=False)
    phone.device.shell("wm dismiss-keyguard", must=False)
    phone.device.run("push", phone.builds / "eyes.jar", f"{TMP}/eyes.jar")
    return phone.device.shell("getprop ro.build.version.release") + "; " + phone.choose_eyes()
