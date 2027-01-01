# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""What else may come while a Portal rings or is in a call: somebody wants to listen in, or calls everyone; and a listener whom nobody touches.
The third room, "Kit attic", is this machine: it sends the household's signed messages and hears the answers. Each part first shows on an idle
Portal that the test sees what must not be there later. Nobody can hear an emulator; but Android notes which app starts which player."""
import json
import re
import secrets
import socket

from device import PACKAGE
from doorbell import PORT, DoorbellTest, message
from results import Fault, Unproven

NAMES = {"duo-ask": ("duo-ask/on-home", "duo-ask/while-it-rings", "duo-ask/in-a-call", "duo-ask/the-asker-is-told"),
         "duo-announce": ("duo-announce/on-home", "duo-announce/in-a-call"),
         "duo-timeout": ("duo-timeout/dark-without-listening", "duo-timeout/listening-goes-on")}
ATTIC, ATTIC_NAME = "kit-attic", "Kit attic"
WANTS = "wants to listen in"
WAITS = ("asking ", "has your request", "waiting for someone")      # the asker still hopes
TIMEOUT = 15                # seconds until the screen of an untouched Portal goes dark
DINNER = "Dinner’s ready"
VOICE = "kit.voice"         # voice/KitVoice.java


def started(log: str, after: int = 0) -> list:
    """(number, user, kind) of every player in "dumpsys audio" that was made after this number and has started."""
    made = {int(n): (int(user), kind.rpartition(".")[2]) for n, user, kind in
            re.findall(r"new player piid:(\d+) uid/pid:(\d+)/\d+ type:(\S+)", log)}
    began = {int(n) for n in re.findall(r"player piid:(\d+) state:started", log)}
    return [(n, *made[n]) for n in sorted(made) if n > after and n in began]


class BusyTest(DoorbellTest):
    def run(self, part: str) -> None:
        works = {"duo-ask": (self.asked_on_home, self.asked_while_it_rings, self.asked_in_a_call, self.the_asker),
                 "duo-announce": (self.called_on_home, self.called_in_a_call), "duo-timeout": (self.dark, self.goes_on)}[part]
        try:
            self.results.group(f"{part}/", lambda: self.all(NAMES[part], works))
        finally:
            self.line.path.unlink(missing_ok=True)

    def begin_here(self) -> None:
        for room in (self.a, self.b):
            self.helper(room)
        self.hear()
        self.quiet()

    # ---- the third room ----

    def tells(self, kind: str, body: dict) -> None:
        self.send(message(self.b.key, self.b.app.now()[0], kind, body, ATTIC))

    def b_id(self) -> str:
        return self.a.knows(self.b)["id"]

    def asks(self, seconds: float = 6.0) -> list:
        """The attic asks to listen to B. Every answer that comes within this time."""
        sid, answers = secrets.token_hex(6), []
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as ear:
            ear.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            ear.bind(("", PORT))
            ear.settimeout(0.5)
            self.tells("listen_req", {"s": sid, "rt": ATTIC, "fn": ATTIC_NAME, "to": self.b_id()})
            end = self.clock() + seconds
            while self.clock() < end:
                try:
                    said = json.loads(ear.recv(4096).decode().split("|", 1)[1].rpartition("|")[0])
                except (socket.timeout, ValueError, IndexError):
                    continue
                if said.get("t") == "listen_ans" and said["b"].get("s") == sid and said["b"]["a"] not in answers:
                    answers.append(said["b"]["a"])
        self.sid = sid
        return answers

    sid = ""

    def asks_no_more(self) -> None:
        self.tells("listen_end", {"s": self.sid, "to": self.b_id(), "w": "cancelled"})

    def refused(self, where: str, phase: str) -> str:
        """The question does not come up, the call goes on, and the attic gets a no."""
        answers, seen = self.asks(), self.shown()
        picture = f"launcher-b/{self.b.app.photo('asked ' + where)}"
        try:
            if any(WANTS in w for w in seen):
                raise Fault(f"{where}, “{WANTS}” lies over the call; answers: {answers} [{picture}]")
            if self.b.phase() != phase:
                raise Fault(f"{where}, the call did not go on: {self.b.phase() or self.b.calling().get('ended')}; answers: {answers} [{picture}]")
            if not answers or set(answers) & {"seen", "allow"}:
                raise Fault(f"{where}, the one who asks is not told no: {answers or 'no answer'} [{picture}]")
        finally:
            self.asks_no_more()
        return f"{where}: answer {answers}, the call goes on, no question on the screen [{picture}]"

    # ---- somebody wants to listen ----

    def asked_on_home(self) -> str:
        self.begin_here()
        answers, seen = self.asks(), self.shown()
        self.asks_no_more()
        if "seen" not in answers or not any(f"{ATTIC_NAME} {WANTS}" in w for w in seen):
            raise Unproven(f"{ATTIC_NAME} is not heard by {self.b.name}: answers {answers}, on the screen {seen[:8]}")
        return f"on Home the question comes up; answers: {answers}"

    def asked_while_it_rings(self) -> str:
        self.fresh()
        self.a.ring(self.b)
        if not self.until(lambda: self.b.phase() == "RINGING", 8):
            raise Unproven(f"{self.b.name} does not ring")
        return self.refused("while it rings", "RINGING")

    def asked_in_a_call(self) -> str:
        self.fresh()
        self.answered(self.a, self.b)
        return self.refused("in a call", "LIVE")

    def the_asker(self) -> str:
        """The attic calls B, and A asks on its Intercom page."""
        self.fresh()
        a = self.a.app
        a.home("tools")
        a.wait("Intercom, or its button", lambda s: self.row(s, "Listen") or a.button(s, "Intercom"), 10)
        if not self.row(a.look(), "Listen"):
            a.press("Intercom")
        a.wait(f"{self.b.name} on the Intercom page", lambda s: self.row(s, "Listen"), 20)
        self.tells("call_ring", {"i": secrets.token_hex(8), "to": self.b_id(), "k": "c", "v": False, "fn": ATTIC_NAME, "h": "192.168.77.1", "p": 8723})
        if not self.until(lambda: self.b.phase() == "RINGING", 8):
            raise Unproven(f"{self.b.name} does not ring when {ATTIC_NAME} calls: {self.b.calling().get('ended')}")
        a.tap(self.row(a.look(), "Listen"))
        a.pause(4)
        said = a.look().texts
        picture = f"launcher/{a.photo('asked')}"
        still = self.b.phase()
        self.b.end_call()
        words = [t for t in said if self.b.name in t or "listen" in t.lower()]
        if any(part in t.lower() for t in said for part in WAITS):
            raise Fault(f"{self.b.name} rings, and {self.a.name} is left waiting: {words} [{picture}]")
        if still != "RINGING":
            raise Fault(f"{self.b.name} did not go on ringing: {still}; {words} [{picture}]")
        self.results.note("LOOK", "duo-ask/the-asker-is-told", f"the words for the asker: {words} [{picture}]")
        return f"{self.b.name} goes on ringing; {self.a.name} shows {words} [{picture}]"

    # ---- somebody calls everyone ----

    def sounds(self, after: int = 0) -> list:
        return started(self.b.app.device.shell("dumpsys audio"), after)

    def calls_everyone(self) -> tuple:
        """(whether the card is seen, chimes, voices, every player that started) of one call for dinner."""
        shell = self.b.app.device.shell
        users = {}          # the number that Android gives each app
        for line in shell("cmd package list packages -U").splitlines():
            name, _, user = line.removeprefix("package:").partition(" uid:")
            users[name.strip()] = user.strip()
        before = max((n for n, *_ in self.sounds()), default=0)
        self.tells("dinner_call", {"s": secrets.token_hex(6), "k": "p", "p": "dinner", "fn": ATTIC_NAME, "ph": False, "rt": ATTIC})
        card = bool(self.until(lambda: any(DINNER in w for w in self.shown()), 6))
        self.b.app.pause(8)                     # the voice comes after the chime
        heard = self.sounds(before)
        chimes = [n for n, user, kind in heard if str(user) == users[PACKAGE] and kind == "MediaPlayer"]
        voices = [n for n, user, _ in heard if str(user) == users.get(VOICE)]
        return card, len(chimes), len(voices), heard

    def called_on_home(self) -> str:
        self.b.app.device.run("install", "-r", self.b.app.builds / "voice.apk", seconds=120)
        self.b.app.device.shell(f"settings put secure tts_default_synth {VOICE}")
        self.begin_here()
        card, chimes, voices, heard = self.calls_everyone()
        if not card or chimes != 1 or not voices:
            raise Unproven(f"on Home: card {card}, {chimes} chimes, {voices} voices; players: {heard}")
        return f"on Home: the card, one chime, and the voice; players: {heard}"

    def called_in_a_call(self) -> str:
        self.fresh()
        self.answered(self.a, self.b)
        self.b.app.pause(2)
        card, chimes, voices, heard = self.calls_everyone()
        words = f"in a call: card {card}, {chimes} chimes, {voices} voices; players: {heard} [launcher-b/{self.b.app.photo('called in a call')}]"
        if self.b.phase() != "LIVE":
            raise Fault(f"the call did not go on; {words}")
        if not card or chimes != 1 or voices:
            raise Fault(words)
        return words

    # ---- nobody touches the listener ----

    def awake(self) -> bool:
        return "mWakefulness=Awake" in self.a.app.device.shell("dumpsys power | grep mWakefulness=")

    def untouched(self, soon: bool) -> None:
        """Whether the screen of A goes dark by itself."""
        shell = self.a.app.device.shell
        shell(f"settings put global stay_on_while_plugged_in {0 if soon else 7}; settings put system screen_off_timeout {TIMEOUT * 1000 if soon else 2147483647}")
        shell("input keyevent KEYCODE_WAKEUP")

    def dark(self) -> str:
        self.begin_here()
        self.a.app.home()
        begun = self.clock()
        self.untouched(True)
        try:
            if not self.until(lambda: not self.awake(), TIMEOUT * 3):
                raise Unproven(f"the screen stays on for {TIMEOUT * 3} s also when nobody listens")
            return f"on Home it goes dark, {self.clock() - begun:.0f} s after it was told to do so after {TIMEOUT} s without a touch"
        finally:
            self.untouched(False)

    def goes_on(self) -> str:
        self.fresh()
        self.listens()                      # takes longer than the screen would stay on
        begun = self.clock()
        self.untouched(True)
        try:
            while (at := self.clock() - begun) < TIMEOUT * 4:
                awake, open_ = self.awake(), self.microphone(self.b)
                if not awake or not open_:
                    self.a.app.pause(5)
                    later = "open" if self.microphone(self.b) else "closed"
                    raise Fault(f"nobody touches {self.a.name} while it listens: {at:.0f} s after its screen was told to go dark after {TIMEOUT} s it is "
                                f"{'on' if awake else 'dark'}; {self.b.name}'s microphone is {'open' if open_ else 'closed'}, 5 s later {later}")
                self.a.app.pause(1)
            return f"{self.a.name} listens for {at:.0f} s untouched, with its screen on; a screen goes dark after {TIMEOUT} s"
        finally:
            self.untouched(False)
