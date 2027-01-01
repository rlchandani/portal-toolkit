# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""One Portal listens to another one's room (Tools > Intercom). A microphone that stays open is the worst that can happen, so it is asked
from Android, which knows who is recording, and not only from the banner that the launcher shows. The reader of the screen (Eyes) ends
accessibility services while it looks, and the banner is shown by one: so it is never used on the listened-to Portal during the listening;
there Android's list of windows tells whether the banner is up."""
import re

from device import CODE, PACKAGE
from duo import DuoTest, Room
from results import Fault, Unproven

NAMES = {"duo-listen": ("duo-listen/allowed", "duo-listen/left-by-home", "duo-listen/left-by-another-tool", "duo-listen/left-by-the-frame",
                        "duo-listen/line-cut-and-left", "duo-listen/short-cut")}
SOON = 5.0                  # somebody left: a second or two
CUT = 85.0                  # nobody can say goodbye any more: the room must find out by itself, but not at every short gap
SHORT = 30.0                # a gap in the Wi-Fi: the listening goes on after it, and nobody has to allow it again
BACK = 20.0                 # so long after the gap the sound may take to come again
SOUND = 4000                # bytes a second that reach the listener; the two launchers' own messages are far fewer
LONGER = 35.0               # so long it is watched after that, to tell how late it was


def recording(appops: str) -> bool:
    """"cmd appops get ... RECORD_AUDIO": an operation that goes on says "(running)"."""
    return any("RECORD_AUDIO" in line and "running" in line for line in appops.splitlines())


def recorders(dump: str) -> list:
    """The sources now open in the recording part of "dumpsys audio", without its list of past events."""
    part = dump.partition("RecordActivityMonitor")[2]
    part = re.split(r"(?im)^.*(?:event log|events log|recorded? activity (?:received|event)).*$", part)[0]
    return re.findall(r"source client=(\w+)", part)


def own_windows(dump: str) -> list:
    """(title, kind, whether it is drawn) of every window of the launcher in "dumpsys window windows"."""
    found = []
    for block in re.split(r"(?m)^\s*Window #\d+ ", dump)[1:]:
        title = re.match(r"Window\{\S+ \S+ (.*?)\}", block)
        kind = re.search(r"\bty=(\w+)", block)
        if PACKAGE in block:
            found.append((title[1].rpartition("/")[2] if title else "?", kind[1] if kind else "?", "mHasSurface=true" in block))
    return found


def overlays(dump: str) -> int:
    """How many windows of the launcher lie over everything. Android 10 has no word for this kind, only its number."""
    return sum(kind in ("ACCESSIBILITY_OVERLAY", "2032") and drawn for _, kind, drawn in own_windows(dump))


class ListenTest(DuoTest):
    def run(self, part: str) -> None:
        works = (self.allowed, lambda: self.leaves("the Home key", self.home_key), lambda: self.leaves("another tool", self.other_tool),
                 lambda: self.leaves("the photo frame", self.frame), self.cut, self.short)
        try:
            self.results.group(f"{part}/", lambda: self.all(NAMES[part], works))
        finally:
            self.line.path.unlink(missing_ok=True)

    # ---- what Android says about the listened-to room ----

    def microphone(self, room: Room) -> bool:
        return recording(room.app.device.shell(f"cmd appops get {PACKAGE} RECORD_AUDIO", must=False)) or \
            bool(recorders(room.app.device.shell("dumpsys audio", must=False)))

    def windows(self, room: Room) -> int:
        return overlays(room.app.device.shell("dumpsys window windows", must=False))

    def told(self, room: Room) -> str:
        shell = room.app.device.shell
        ops = " ".join(shell(f"cmd appops get {PACKAGE} RECORD_AUDIO", must=False).split())[:200]
        return f"appops: {ops}; audio: {recorders(shell('dumpsys audio', must=False))}; windows: {own_windows(shell('dumpsys window windows', must=False))}"

    # ---- steps ----

    def helper(self, room: Room) -> None:
        """The launcher's accessibility service, which a person turns on once: it shows the banner."""
        room.app.device.shell(f"settings put secure enabled_accessibility_services {PACKAGE}/{CODE}.BarWatchService; "
                              "settings put secure accessibility_enabled 1")

    def listens(self) -> float:
        """A asks, a person in B's room allows. Returns when B's microphone opened."""
        a, b = self.a.app, self.b.app
        b.home()
        a.home("tools")
        a.press("Intercom")
        a.wait(f"{self.b.name} on the Intercom page", lambda s: self.row(s, "Listen"), 20)
        a.tap(self.row(a.look(), "Listen"))
        b.wait(f"“{self.a.name} wants to listen in”", lambda s: s.has(f"{self.a.name} wants to listen in"), 15, fault=True)
        b.press("Allow")
        if not self.until(lambda: self.microphone(self.b), 15):
            raise Fault(f"allowed, but {self.b.name} does not record: {self.told(self.b)}")
        return self.clock()

    def row(self, screen, label: str):
        """The button in the other room's row, not one of the broadcast side."""
        names = [n.box for n in screen.nodes if self.b.name in (n.text, n.desc.partition(",")[0]) and not n.box.empty]
        return next((box for box in screen.buttons(label) for name in names if abs(box.center[1] - name.center[1]) < 120), None)

    def quiet(self) -> None:
        """Nobody listens: whatever the check before left behind."""
        for room in (self.a, self.b):
            if self.microphone(room) or not room.app.device.shell(f"pidof {PACKAGE}", must=False):
                room.app.stop()
            room.app.home()
            room.fleet.connect()
        if not self.until(lambda: not self.microphone(self.b), 10):
            raise Unproven(f"{self.b.name} records though nobody listens: {self.told(self.b)}")
        self.before = self.windows(self.b)
        for room in (self.a, self.b):
            room.tell("announce")
        if not self.until(lambda: self.a.knows(self.b) and self.b.knows(self.a), 30):
            raise Unproven("they do not hear each other")

    before = 0

    def allowed(self) -> str:
        for room in (self.a, self.b):
            self.helper(room)
        self.hear()
        self.quiet()
        idle = self.told(self.b)
        self.listens()
        self.a.app.pause(3)
        if not self.until(lambda: self.windows(self.b) > self.before, 6):
            raise Fault(f"{self.b.name} is listened to and shows no banner: {self.told(self.b)}")
        self.a.app.pause(10)
        if not self.microphone(self.b):
            raise Fault("the listening ended by itself within 15 s")
        self.results.note("LOOK", "duo-listen/allowed", f"launcher/{self.a.app.photo('listens')}, launcher-b/{self.b.app.photo('is listened to')}")
        return f"{self.b.name} records and shows its banner. Before: {idle}. Now: {self.told(self.b)}"

    def closes(self, how: str, within: float) -> str:
        """From now on: how long until Android says that B's microphone is closed, and its banner gone."""
        begun, end = self.clock(), within + LONGER
        mic = banner = None
        while (at := self.clock() - begun) < end and (mic is None or banner is None):
            if mic is None and not self.microphone(self.b):
                mic = at
            if banner is None and self.windows(self.b) <= self.before:
                banner = at
            self.a.app.pause(0.3)

        def said(moment) -> str:
            return f"still there after {end:.0f} s" if moment is None else f"after {moment:.1f} s"
        words = f"{self.a.name} left by {how}: {self.b.name}'s microphone closed {said(mic)}, its banner gone {said(banner)}"
        if mic is None or banner is None or max(mic, banner) > within:
            picture = f"launcher/{self.a.app.photo('left')}, launcher-b/{self.b.app.photo('still open')}"
            raise Fault(f"{words}; {self.told(self.b)} [{picture}]")
        return words

    def leaves(self, how: str, go) -> str:
        self.quiet()
        self.listens()
        self.a.app.pause(5)
        if not self.microphone(self.b) or self.windows(self.b) <= self.before:
            raise Unproven(f"it did not last until {self.a.name} leaves: {self.told(self.b)}")
        go()
        return self.closes(how, SOON)

    def home_key(self) -> None:
        self.a.app.device.shell("input keyevent KEYCODE_HOME")

    def other_tool(self) -> None:
        self.a.app.press("Timers")

    def frame(self) -> None:
        self.a.app.device.shell(f"am start -n {PACKAGE}/{CODE}.PhotoFramePreviewActivity")

    def cut(self) -> str:
        """A's line is dead, then A leaves: no goodbye can arrive."""
        self.quiet()
        self.listens()
        self.a.app.pause(5)
        if not self.microphone(self.b):
            raise Unproven(f"it did not last until the line is cut: {self.told(self.b)}")
        self.line_dead(True)
        try:
            self.home_key()
            return self.closes("the Home key, with its line cut", CUT)
        finally:
            self.line_dead(False)

    def line_dead(self, dead: bool) -> None:
        word, card = "-I" if dead else "-D", self.a.card
        self.a.app.device.shell(f"iptables {word} INPUT -i {card} -j DROP; iptables {word} OUTPUT -o {card} -j DROP")

    def arrives(self, seconds: float = 3.0) -> float:
        """Bytes a second that come in on the listener's card."""
        def count() -> int:
            text = self.a.app.device.shell(f"cat /sys/class/net/{self.a.card}/statistics/rx_bytes")
            if not text.isdigit():
                raise Unproven(f"no count of what arrives: {text[:80]}")
            return int(text)
        before, begun = count(), self.clock()
        self.a.app.pause(seconds)
        return (count() - before) / max(0.1, self.clock() - begun)

    def short(self) -> str:
        """A's line is dead for a while and A stays: the sound comes again by itself. Nobody touches either screen."""
        self.quiet()
        silent = self.arrives()
        self.listens()
        self.a.app.pause(5)
        before = self.arrives()
        if silent >= SOUND or before < SOUND:
            raise Unproven(f"the count does not tell sound from silence: {silent:.0f} bytes a second before the listening, {before:.0f} during it")
        self.line_dead(True)
        try:
            self.a.app.pause(SHORT)
            during = "open" if self.microphone(self.b) else "closed"
        finally:
            self.line_dead(False)
        begun = self.clock()
        back = self.until(lambda: self.microphone(self.b) and self.arrives() >= SOUND, BACK)
        took = self.clock() - begun
        if back:
            self.a.app.pause(10)
        after = self.arrives()
        words = (f"line dead for {SHORT:.0f} s, {self.b.name}'s microphone {during} at its end; bytes a second: {before:.0f} before, "
                 f"{after:.0f} after")
        if not back or after < SOUND or not self.microphone(self.b):
            picture = f"launcher/{self.a.app.photo('after the gap')}, launcher-b/{self.b.app.photo('after the gap')}"
            raise Fault(f"the listening did not come back by itself: {words}; {self.told(self.b)} [{picture}]")
        return f"came back by itself after {took:.0f} s; {words}"
