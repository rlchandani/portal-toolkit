# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""The emulator and the launcher on it, as a person uses them: look, find by the words, tap, type. No fixed places."""
import base64
import datetime
import hashlib
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path

import facts
from results import Fault, Unproven
from screen import Box, Screen

PACKAGE = "com.immortal.launcher.debug"
CODE = "com.immortal.launcher"          # the classes keep this name in a debug build
TMP = "/data/local/tmp"
SCREENS = {"plus": (2160, 1440, 180), "small": (1280, 800, 160), "upright": (800, 1280, 160)}     # width, height, density: a Portal+, the small Portal both ways; phone.py adds the phone
SLOW = float(os.environ.get("PAIRTEST_SLOW", "1"))        # every wait is this much longer on a slow machine


class Device:
    def __init__(self, adb: list):
        self.adb = adb

    def binary(self, *words, seconds: float = 30) -> bytes:
        try:
            return subprocess.run([*self.adb, *map(str, words)], capture_output=True, timeout=seconds, stdin=subprocess.DEVNULL).stdout
        except subprocess.TimeoutExpired as error:
            raise Unproven(f"adb {words[0]}: no answer in {seconds:.0f} s") from error

    def run(self, *words, seconds: float = 30, must: bool = True) -> str:
        try:
            done = subprocess.run([*self.adb, *map(str, words)], capture_output=True, timeout=seconds, stdin=subprocess.DEVNULL)
        except subprocess.TimeoutExpired as error:
            raise Unproven(f"adb {words[0]}: no answer in {seconds:.0f} s") from error
        text = (done.stdout + done.stderr).decode("utf-8", "replace").replace("\r\n", "\n").strip()
        if must and done.returncode:
            raise Unproven(f"adb {' '.join(map(str, words))[:90]}: {text[-200:]}")
        return text

    def shell(self, command: str, **more) -> str:
        return self.run("shell", command, **more)

    def follow_log(self, path: Path) -> subprocess.Popen:
        with path.open("wb") as file:
            return subprocess.Popen([*self.adb, "logcat", "-v", "threadtime", "-b", "main,system,crash,events"],
                                    stdin=subprocess.DEVNULL, stdout=file, stderr=subprocess.STDOUT)

    def rooted(self) -> None:
        self.run("root", must=False)
        time.sleep(2)
        # the restart can leave the emulator "offline" for good when it comes right after the start: only a new connection helps then
        for again in range(3):
            try:
                self.run("wait-for-device", seconds=20)
                break
            except Unproven:
                if again == 2:
                    raise
                self.run("reconnect", "offline", must=False)
        if self.shell("id -u") != "0":
            raise Unproven("no root on this image")


def part_of(raw: bytes, box: tuple) -> tuple:
    """(where the pixels begin, width, left, top, right, bottom) of this part (shares of width and height) of a raw screencap."""
    if len(raw) < 16:
        raise Unproven("no picture of the screen")
    width, height = int.from_bytes(raw[:4], "little"), int.from_bytes(raw[4:8], "little")
    head = len(raw) - width * height * 4
    if head not in (12, 16):
        raise Unproven(f"a picture of the screen in a form this kit does not know: {width}x{height}, {len(raw)} bytes")
    left, top, right, bottom = int(box[0] * width), int(box[1] * height), int(box[2] * width), int(box[3] * height)
    return head, width, left, top, right, bottom


def fingerprint(raw: bytes, box: tuple) -> str:
    """The same only if not one pixel in this part has changed."""
    head, width, left, top, right, bottom = part_of(raw, box)
    return hashlib.md5(b"".join(raw[head + (y * width + left) * 4:head + (y * width + right) * 4] for y in range(top, bottom))).hexdigest()


def shades(raw: bytes, box: tuple) -> int:
    """How many clearly different shades there are in this part: 1 is one plain area."""
    head, width, left, top, right, bottom = part_of(raw, box)
    count, all_ = {}, 0
    for y in range(top, bottom, max(1, (bottom - top) // 40)):
        for x in range(left, right, max(1, (right - left) // 40)):
            at = head + (y * width + x) * 4
            shade = sum(raw[at:at + 3]) // 96
            count[shade], all_ = count.get(shade, 0) + 1, all_ + 1
    return sum(1 for n in count.values() if n >= all_ * 0.03)


class App:
    def __init__(self, device, builds: Path, out: Path, pause=time.sleep):
        self.device, self.builds, self.out, self.pause = device, builds, out, pause
        self.size, self.scale, self.shots, self.eyes = "plus", 1.0, 0, False

    # ---- sizes ----

    @property
    def display(self) -> Box:
        return Box(0, 0, *SCREENS[self.size][:2])

    def set_size(self, size: str, scale: float = 1.0) -> None:
        width, height, density = SCREENS[size]
        for command in (f"wm size {width}x{height}", f"wm density {density}", f"settings put system font_scale {scale}"):
            self.device.shell(command)
        self.size, self.scale = size, scale
        self.pause(4)
        told = self.device.shell("wm size; wm density")
        if f"{width}x{height}" not in told or f"density: {density}" not in told:
            raise Unproven(f"the size was not taken: {told}")

    # ---- looking ----

    def look(self) -> Screen:
        text = ""
        for _ in range(4):
            if self.eyes:
                text = self.device.shell(f"CLASSPATH={TMP}/eyes.jar:/system/framework/uiautomator.jar app_process /system/bin Eyes dump",
                                         seconds=40, must=False)
            else:
                text = self.device.shell(f"rm -f {TMP}/ui.xml; uiautomator dump {TMP}/ui.xml >/dev/null; cat {TMP}/ui.xml",
                                         seconds=40, must=False)
            try:
                screen = Screen(text)
                if screen.nodes:
                    return screen
            except (ValueError, ET.ParseError):
                pass
            self.pause(1)
        raise Unproven(f"the screen cannot be read: {text[-160:]}")

    def choose_eyes(self) -> str:
        """Eyes.java does not wait for a still screen. If it does not work here, Android's own "uiautomator dump" is used."""
        self.eyes = True
        try:
            if self.look().texts:
                return "Eyes.java reads the screen"
        except (Unproven, ValueError):
            pass
        self.eyes = False
        self.look()
        return "Eyes.java does not work here: Android's own uiautomator reads the screen, and no emoji can be typed"

    def picture_part(self, box: tuple) -> tuple:
        """(shades, fingerprint)"""
        raw = self.device.binary("exec-out", "screencap")
        return shades(raw, box), fingerprint(raw, box)

    def shades(self, box: tuple) -> int:
        return shades(self.device.binary("exec-out", "screencap"), box)

    def photo(self, name: str) -> str:
        """Only a picture: also while something else reads the screen."""
        self.shots += 1
        file = f"{self.shots:03}-" + re.sub(r"[^\w.-]+", "_", name) + ".png"
        folder = self.out / "shots"
        folder.mkdir(exist_ok=True)
        (folder / file).write_bytes(self.device.binary("exec-out", "screencap", "-p"))
        return f"shots/{file}"

    def evidence(self, name: str) -> str:
        """A picture, and what Android told about it."""
        file = self.photo(name)
        try:
            (self.out / file).with_suffix(".xml").write_text(self.look().xml, encoding="utf-8", errors="replace")
        except (Unproven, ValueError):
            pass
        return file

    def wait(self, what: str, wanted, seconds: float = 15, fault: bool = False):
        """The first thing `wanted(screen)` finds."""
        seconds *= SLOW
        until, screen = time.monotonic() + seconds, None
        while True:
            screen = self.look()
            found = wanted(screen)
            if found:
                return found
            if time.monotonic() >= until:
                break
            self.pause(0.5)
        seen = " | ".join(screen.texts[:12])[:240]
        raise (Fault if fault else Unproven)(f"did not come in {seconds:.0f} s: {what}. On the screen: {seen}")

    def wait_for(self, label: str, seconds: float = 15, fault: bool = False):
        return self.wait(f"“{label}”", lambda s: s.has(label), seconds, fault)

    def scroll(self, screen: Screen, up: bool = True, only: Box = None, step: float = 0.5) -> bool:
        """Moves the largest list that can still move, or `only` this one. `up`: to what is further below. `step`: how much of its height."""
        for box in [only] if only else screen.scrollables():
            x, far = box.center[0], round(box.height * step / 2)
            low, high = box.center[1] + far, box.center[1] - far
            start, end = (low, high) if up else (high, low)
            self.device.shell(f"input swipe {x} {start} {x} {end} {500 if step >= 0.5 else 900}")     # slowly, else it runs on by itself
            self.pause(1)
            if self.look().part(box) != screen.part(box):
                return True
        return False

    def seek(self, what: str, wanted, tries: int = 7, step: float = 0.5):
        """Looks further down, then further up. Returns what `wanted(screen)` finds."""
        for up in (True, False):
            for _ in range(tries * (1 if up else 2)):
                screen = self.look()
                found = wanted(screen)
                if found:
                    return found
                if not self.scroll(screen, up, step=step):
                    break
        raise Unproven(f"not found, also after scrolling: {what}")

    # ---- touching and typing ----

    def tap(self, box: Box) -> None:
        self.device.shell("input tap {} {}".format(*box.center))
        self.pause(0.8)

    def button(self, screen: Screen, label: str):
        """The button with this label; of several the largest one. None if it is not there. The ground behind a question has a label too
        ("Cancel"), and its middle is under the question: it counts only when there is no other."""
        found = screen.buttons(label)
        return max([b for b in found if b != self.display] or found, key=lambda b: b.width * b.height, default=None)

    def press(self, label: str, find=None) -> None:
        self.tap(self.seek(f"the button “{label}”", find or (lambda s: self.button(s, label))))

    def set_text(self, text: str) -> None:
        """The whole text of the field that has the focus, also with an emoji."""
        if not self.eyes:
            raise Unproven("Eyes.java does not work here, so no emoji can be typed")
        coded = base64.b64encode(text.encode()).decode()
        told = self.device.shell(f"CLASSPATH={TMP}/eyes.jar:/system/framework/uiautomator.jar app_process /system/bin Eyes type {coded}",
                                 seconds=40, must=False)
        if "TYPED" not in told:
            raise Unproven(f"the text was not taken: {told[-120:]}")
        self.pause(1)

    # ---- the app ----

    def stop(self) -> None:
        """Every change of a setting is on the disk by then. Android forgets the app's alarms; its next start arms them."""
        self.pause(2)
        self.device.shell(f"am force-stop {PACKAGE}")
        self.pause(1)

    def start(self, name: str, extra: str = "") -> None:
        told = self.device.shell(f"am start -W -n {PACKAGE}/{CODE}.{name} {extra}", seconds=120)
        if "Error" in told:
            raise Unproven(f"{name} did not start: {told[-160:]}")
        self.wait(f"the launcher after opening {name}", lambda s: s.package == PACKAGE, 60)
        self.pause(2)

    def home(self, tab: str = "home") -> None:
        self.start("HomeActivity", f"--es approved_home_tab {tab}")

    # ---- its files ----

    def write_file(self, path: str, text: str) -> None:
        """Only while the app is stopped: it keeps its settings in memory."""
        local = self.out / "seed.tmp"
        local.write_text(text, encoding="utf-8")
        self.device.run("push", local, f"{TMP}/seed")
        local.unlink()
        home = f"/data/data/{PACKAGE}"
        self.device.shell(f"set -e; o=$(stat -c %u:%g {home}); d=$(dirname {home}/{path}); mkdir -p $d; chown $o $d; chmod 771 $d; "
                          f"rm -f {home}/{path}.bak; cp {TMP}/seed {home}/{path}; chown $o {home}/{path}; chmod 660 {home}/{path}; "
                          f"restorecon -R {home}/{path.split('/')[0]}; rm {TMP}/seed")

    def write_prefs(self, name: str, values: dict) -> None:
        self.write_file(f"shared_prefs/{name}.xml", facts.prefs_xml(values))

    def now(self) -> tuple:
        """(milliseconds, minutes ahead of UTC) of the emulator's own clock."""
        seconds, zone = self.device.shell("date '+%s %z'").split()
        return int(seconds) * 1000, (int(zone[1:3]) * 60 + int(zone[3:5])) * (-1 if zone[0] == "-" else 1)


def eleven_o_clock() -> str:
    """The zone in which it is about 11:00 now: no quiet hours, and midnight is far away in both directions."""
    ahead = 11 - datetime.datetime.now(datetime.timezone.utc).hour
    return "Etc/GMT" + (f"{-ahead:+d}" if ahead else "")
