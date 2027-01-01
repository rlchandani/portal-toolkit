# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""One Portal listens to another one's room (Tools > Intercom). A microphone that stays open is the worst that can happen, so it is asked
from Android, which knows who is recording, and not only from the banner that the launcher shows. The reader of the screen (Eyes) ends
accessibility services while it looks, and the banner is shown by one: so it is never used on the listened-to Portal during the listening;
there Android's list of windows tells whether the banner is up."""
import re

from device import CODE, PACKAGE, SCREENS, TMP, Screen, part_of
from duo import DuoTest, Room
from results import Fault, Unproven

NAMES = {"duo-listen": ("duo-listen/allowed", "duo-listen/left-by-home", "duo-listen/left-by-another-tool", "duo-listen/left-by-the-frame",
                        "duo-listen/line-cut-and-left", "duo-listen/short-cut"),
         "duo-stop": ("duo-stop/allowed", "duo-stop/shows-its-word", "duo-stop/works"),
         "duo-stop-sizes": ("duo-stop-sizes/allowed", *(f"duo-stop-sizes/{size}-{scale}-{name}" for name in ("short", "long")
                                                        for size in ("plus", "small", "upright") for scale in (1.0, 1.3)),
                            "duo-stop-sizes/after-ten-minutes-long", "duo-stop-sizes/after-ten-minutes-short")}
LONG = "Kit room with forty letters in its name."     # 40
SOON = 5.0                  # somebody left: a second or two
CUT = 85.0                  # nobody can say goodbye any more: the room must find out by itself, but not at every short gap
WIDE = 48                   # dp: what a finger needs
WORD = 34                   # dp from the first to the last ink of "Stop" in its usual size, with some room
SHORT = 30.0                # a gap in the Wi-Fi: the listening goes on after it, and nobody has to allow it again
BACK = 20.0                 # so long after the gap the sound may take to come again
SOUND = 4000                # bytes a second that reach the listener; the two launchers' own messages are far fewer
LONGER = 35.0               # so long it is watched after that, to tell how late it was


def recording(appops: str) -> bool:
    """"cmd appops get ... RECORD_AUDIO". An operation that goes on says "(running)"; on Android 10 it has lasted since it began instead."""
    def ms(line: str, word: str):
        found = re.search(word + r"=\+(?:(\d+)d)?(?:(\d+)h)?(?:(\d+)m(?!s))?(?:(\d+)s)?(?:(\d+)ms)?", line)
        return sum(int(n or 0) * size for n, size in zip(found.groups(), (86400000, 3600000, 60000, 1000, 1))) if found else None

    for line in appops.splitlines():
        if "RECORD_AUDIO" in line:
            since, lasted = ms(line, "time"), ms(line, "duration")
            if "running" in line or None not in (since, lasted) and abs(since - lasted) < 100:
                return True
    return False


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


def ink(raw: bytes, box, screen, edge: int) -> int:
    """How many pixels lie between the first and the last dark one in the middle of this light button; `edge` of them at its ends do not count."""
    left, right = box.left + edge, box.right - edge
    if right <= left:
        return 0
    share = (left / screen.width, (box.top + 0.3 * box.height) / screen.height, right / screen.width, (box.top + 0.7 * box.height) / screen.height)
    head, width, left, top, right, bottom = part_of(raw, share)
    dark = [x for x in range(left, right) if any(sum(raw[(at := head + (y * width + x) * 4):at + 3]) < 380 for y in range(top, bottom))]
    return dark[-1] - dark[0] + 1 if dark else 0


def covers(dump: str) -> bool:
    """Whether a window of the launcher lies over everything and fills the screen. It catches every touch, also where the page shines
    through; and the page under it can still be among what is told of the screen."""
    return any(PACKAGE in block and re.search(r"\bty=(ACCESSIBILITY_OVERLAY|2032)\b", block) and "(fillxfill)" in block and "mHasSurface=true" in block
               for block in re.split(r"(?m)^\s*Window #\d+ ", dump)[1:])


class ListenTest(DuoTest):
    def run(self, part: str) -> None:
        works = (self.allowed, self.word, self.stop) if part == "duo-stop" else self.sizes(NAMES[part]) if part == "duo-stop-sizes" else (self.allowed, lambda: self.leaves("the Home button", self.home_button), lambda: self.leaves("another tool", self.other_tool),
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

    def covered(self) -> bool:
        return covers(self.b.app.device.shell("dumpsys window windows"))

    def told(self, room: Room) -> str:
        shell = room.app.device.shell
        ops = " ".join(shell(f"cmd appops get {PACKAGE} RECORD_AUDIO", must=False).split())[:200]
        return f"appops: {ops}; audio: {recorders(shell('dumpsys audio', must=False))}; windows: {own_windows(shell('dumpsys window windows', must=False))}"

    def screen(self, room: Room) -> Screen:
        """What the room shows, its accessibility service's windows too: they stay up while this looks."""
        text = room.app.device.shell(f"CLASSPATH={TMP}/eyes.jar:/system/framework/uiautomator.jar app_process /system/bin Eyes beside", seconds=40, must=False)
        try:
            return Screen(text)
        except Exception as error:      # noqa: BLE001
            raise Unproven(f"{room.name}'s windows cannot be read: {text[-300:]}") from error

    def nodes(self, room: Room) -> list:
        return self.screen(room).nodes

    def stop_button(self):
        """The box of "Stop" in the listened-to room's banner."""
        nodes = self.nodes(self.b)
        if not any("listening to this room" in n.text + n.desc for n in nodes):
            raise Unproven(f"no banner among {len(nodes)} things on {self.b.name}'s screen; {self.told(self.b)}")
        return next((n.box for n in nodes if n.text == "Stop" and not n.box.empty), None)

    # ---- steps ----

    def helper(self, room: Room) -> None:
        """The launcher's accessibility service, which a person turns on once: it shows the banner."""
        shell = room.app.device.shell
        # the emulator has a launcher of its own, and the Home key would ask which one is meant
        shell(f"cmd package set-home-activity {PACKAGE}/{CODE}.HomeActivity; cmd role add-role-holder android.app.role.HOME {PACKAGE}", must=False)
        home = shell("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME", must=False)
        if f"{PACKAGE}/" not in home:
            raise Unproven(f"the Home key does not lead to the launcher on {room.name}: {home[-200:]}")
        shell(f"settings put secure enabled_accessibility_services {PACKAGE}/{CODE}.BarWatchService; "
                              "settings put secure accessibility_enabled 1")

    def listens(self) -> float:
        """A asks, a person in B's room allows. Returns when B's microphone opened."""
        a, b = self.a.app, self.b.app
        b.home()
        a.home("tools")
        # Tools comes back with the tool that was open last, and that one cannot be pressed in the list
        a.wait("Intercom, or its button", lambda s: self.row(s, "Listen") or a.button(s, "Intercom"), 10)
        if not self.row(a.look(), "Listen"):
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
            room.app.stop()         # both: the listener may still hold on to a listening that nobody sees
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
        self.results.note("LOOK", next(name for name in self.results.plan if name.endswith("/allowed")), f"launcher/{self.a.app.photo('listens')}, launcher-b/{self.b.app.photo('is listened to')}")
        return f"{self.b.name} records and shows its banner. Before: {idle}. Now: {self.told(self.b)}"

    def closes(self, how: str, within: float, whose: str = None) -> str:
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
        words = f"{f'{self.a.name} left by ' if whose is None else whose}{how}: {self.b.name}'s microphone closed {said(mic)}, its banner gone {said(banner)}"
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
        return self.left(how, SOON)

    def left(self, how: str, within: float) -> str:
        """It counts only if the listener is really gone from the Intercom page. That is looked at afterwards: it takes its time."""
        fault = words = None
        try:
            words = self.closes(how, within)
        except Fault as error:
            fault = error
        screen = self.a.app.look()
        if screen.package != PACKAGE or screen.has("Listen to another Portal"):
            raise Unproven(f"{self.a.name} did not leave by {how}: {screen.package}, {' | '.join(screen.texts[:8])[:200]}; {fault or words}")
        if fault:
            raise fault
        return words

    def begin(self) -> None:
        self.quiet()
        self.listens()
        if not self.until(lambda: self.windows(self.b) > self.before, 6):
            raise Unproven(f"no banner: {self.told(self.b)}")
        self.a.app.pause(2)

    def sizes(self, names: tuple) -> tuple:
        def at(size: str, scale: float, name: str):
            def work() -> str:
                self.called(name)
                if (self.b.app.size, self.b.app.scale) != (size, scale):
                    self.b.app.set_size(size, scale)
                return self.word()
            return work
        cases = [name.partition("/")[2].split("-") for name in names[1:-2]]
        short = self.a.name
        return (self.allowed, *(at(size, float(scale), LONG if name == "long" else short) for size, scale, name in cases),
                lambda: self.late(LONG), lambda: self.late(short))

    def called(self, name: str) -> None:
        """The listening room has this name from now on."""
        if name != self.a.name:
            self.a.name = name
            self.a.app.stop()
            self.a.app.write_prefs("fleet_agent", {"enabled": True, "token": self.a.fleet.token, "name": name})

    def late(self, name: str) -> str:
        """The time in the banner gets longer at 10:00: the room's clock is put on by ten minutes."""
        self.called(name)
        self.b.app.set_size("plus", 1.0)
        self.begin()
        shell = self.b.app.device.shell
        shell("date @$(($(date +%s) + 600))")
        try:
            self.a.app.pause(3)
            return self.measure()
        finally:
            shell("date @$(($(date +%s) - 600))")

    def word(self) -> str:
        self.begin()
        return self.measure()

    def measure(self) -> str:
        app, box = self.b.app, self.stop_button()
        picture = f"launcher-b/{app.photo('stop button')}"
        if not box:
            raise Fault(f"the banner has no Stop button that can be seen [{picture}]")
        one = SCREENS[app.size][2] / 160
        wide, high = box.width / one, box.height / one
        drawn = ink(app.device.binary("exec-out", "screencap"), box, app.display, round(10 * one)) / one
        words = f"Stop is {wide:.0f} x {high:.0f} dp, its word {drawn:.0f} dp wide"
        if wide < WIDE or high < WIDE or drawn < WORD:
            raise Fault(f"{words}; a finger needs {WIDE} x {WIDE} dp, the whole word is at least {WORD} dp [{picture}]")
        return f"{words} [{picture}]"

    def stop(self) -> str:
        """Somebody in the listened-to room taps Stop, however small it is."""
        self.begin()
        box = self.stop_button()
        if not box:
            raise Fault("the banner has no Stop button that can be seen")
        self.b.app.device.shell("input tap {} {}".format(*box.center))
        words = self.closes(f"a tap on Stop in {self.b.name}", SOON, whose="")
        app = self.a.app
        app.wait(f"{self.a.name} sees that it ended", lambda s: not self.row(s, "Stop"), 5, fault=True)
        said = [t for t in app.look().texts if self.b.name in t or "stopped" in t.lower() or "ended" in t.lower()][:4]
        return f"{words}; {self.a.name} shows {said} [launcher/{app.photo('ended there')}]"

    def home_button(self) -> None:
        """The one at the bottom of the launcher. Android's Home key leaves the page that is open where it is."""
        self.a.app.press("Home")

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
            self.home_button()
            return self.left("the Home button, with its line cut", CUT)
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
