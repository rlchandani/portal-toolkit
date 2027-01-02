# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""The power key on a Portal that broadcasts its room to another one, or records a voice memo: the microphone closes, and the listener hears
no more and is told. Once with the key alone, once with a timer that lights the screen again half a second later. Whether a try met that
moment is read from Android's own log. The listener goes on trying to come back; that must not open the microphone again."""
import re
import secrets
import socket

from alarm import slept
from busy import ATTIC
from doorbell import PORT, message
from longer import LongerTest
from listen import SOUND
from results import Fault, Unproven

NAMES = {"duo-power": ("duo-power/broadcast-is-heard", "duo-power/broadcast-key-alone", "duo-power/stays-closed", "duo-power/broadcast-key-then-timer",
                       "duo-power/memo-key-alone", "duo-power/memo-key-then-timer")}
SOON = 5.0                  # s after the key
WATCH = 180.0               # s: so long nothing may open the microphone again
TIMER = 9.0                 # s: the timer's length; within it the key has to be pressed
AIM = 0.5                   # s from the key to the light
KEY = 0.2                   # s: until the key is pressed; each try corrects it
LIT = 1.5                   # s: lit again within this time: the try counts. Android stops the page 0.8 to 1 s after the key
TRIES, ENOUGH, SURE = 10, 4, 2
OVER = ("no longer listening", "Connection ended", "Connection lost")      # what the listener may be told
LOST = "Connection lost"
UNITS = {"d": 86400, "h": 3600, "m": 60, "s": 1, "ms": 0.001}


def opened_ago(appops: str) -> float:
    """Seconds since the microphone was opened last, in "cmd appops get ... RECORD_AUDIO"."""
    found = re.search(r"RECORD_AUDIO:[^;]*; time=\+((?:\d+(?:ms|[dhms]))+) ago", appops)
    if not found:
        raise Unproven(f"Android does not say when the microphone was opened: {appops[:160]}")
    return sum(int(number) * UNITS[unit] for number, unit in re.findall(r"(\d+)(ms|[dhms])", found[1]))


def stopped(log: str, after: float, until: float) -> bool:
    """Whether Android stopped a page of the launcher in between: then that alone would close the microphone."""
    return any(after <= float(at) <= until for at in re.findall(r"(?m)^\s*(\d+\.\d+) .*am_on_stop_called: \[0,com\.immortal\.", log))


class PowerTest(LongerTest):
    def run(self, part: str) -> None:
        works = (self.heard, lambda: self.alone(self.broadcasts), self.stays, lambda: self.lit(self.broadcasts), lambda: self.alone(self.records), lambda: self.lit(self.records))
        for room in (self.a, self.b):
            self.helper(room)
        self.hear()
        try:
            self.results.group(f"{part}/", lambda: self.each(NAMES[part], works))
        finally:
            self.line.path.unlink(missing_ok=True)

    def each(self, names: tuple, works: tuple) -> None:
        for name, work in zip(names, works):            # none needs the one before
            with self.results.check(name, go_on=True) as seen:
                seen.append(work())

    # ---- steps ----

    def tool(self, room, name: str, shows: str) -> None:
        """Tools comes back with the tool that was open last, and that one cannot be pressed in the list."""
        room.app.home("tools")
        if not room.app.look().has(shows):
            room.app.press(name)
        room.app.wait(f"“{shows}”", lambda s: s.has(shows), 10)

    def no_timers(self) -> None:
        """The timer of the try before rings in both rooms, and its card would lie over the page of either."""
        for number in self.ringing:
            wire = message(self.b.key, self.b.app.now()[0], "timer_update", self.timer_is(number, "done", 0, 99), ATTIC)
            for room in (self.b, self.a):
                with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as line:
                    line.sendto(wire, (room.line, PORT))
            for room in (self.b, self.a):
                if not self.until(lambda room=room: self.state(room, number) in ("done", "unknown"), 8):
                    raise Unproven(f"the timer of the try before still rings in {room.name}")
        self.ringing = []

    def begins(self) -> None:
        self.b.app.device.shell("input keyevent KEYCODE_WAKEUP")
        self.b.app.pause(1)
        self.no_timers()
        self.quiet()

    def broadcasts(self) -> None:
        """B sends its room to the house, and A listens to it by its address. Nobody asks anybody."""
        a, b = self.a.app, self.b.app
        self.begins()
        self.tool(self.b, "Intercom", "Broadcast this room")
        b.press("Start broadcasting")
        b.wait("the broadcast", lambda s: s.has("Stop broadcasting") and s.has("Broadcasting"), 10)
        self.tool(self.a, "Intercom", "Listen to another Portal")
        silent = self.arrives()
        a.press("Enter an address instead")
        field = a.wait("the field for the address", lambda s: next((n for n in s.nodes if n.kind.endswith("EditText") and not n.box.empty), None), 8)
        a.tap(field.box)
        a.device.shell(f"input text {self.b.wifi}")     # as with keys: this field takes no text that is set from outside
        a.pause(1)
        if "mInputShown=true" in a.device.shell("dumpsys input_method", must=False):
            a.device.shell("input keyevent KEYCODE_BACK")
            a.pause(1)
        a.tap(a.seek("“Listen” below the address", self.below))
        a.wait(f"“Listening to {self.b.wifi}”", lambda s: s.has(f"Listening to {self.b.wifi}"), 12)
        if not self.until(lambda: self.microphone(self.b), 6):
            raise Unproven(f"{self.b.name} broadcasts to a listener, and its microphone is not open: {self.told(self.b)}")
        sound = self.arrives()
        if silent >= SOUND or sound < SOUND:
            raise Unproven(f"the count does not tell sound from silence: {silent:.0f} bytes a second before, {sound:.0f} during the broadcast")
        self.rate = sound

    rate = 0.0

    def below(self, screen):
        """Not the one in the other room's row, which asks that room first."""
        row, field = self.row(screen, "Listen"), next((n.box for n in screen.nodes if n.kind.endswith("EditText") and not n.box.empty), None)
        return next((box for box in screen.buttons("Listen") if box != row and field and box.top >= field.top), None)

    def records(self) -> None:
        """B records a voice memo; A listens to nothing."""
        b = self.b.app
        self.begins()
        self.tool(self.b, "Leave a note", "Voice memo")
        b.tap(b.seek("the button that records", lambda s: b.button(s, "Record a memo") or b.button(s, "Re-record memo")))
        b.wait("“Stop recording”", lambda s: s.has("Stop recording"), 8)
        if not self.until(lambda: self.microphone(self.b), 5):
            raise Unproven(f"{self.b.name} records a memo, and its microphone is not open: {self.told(self.b)}")
        b.pause(2)

    def words(self) -> list:
        return [text for text in self.a.app.look().texts if any(one in text for one in OVER)]

    def ended(self, work, pressed: float) -> tuple:
        """(what is wrong, what was seen), from the key on. `pressed` is a moment of this clock."""
        wrong, mic = [], None
        while mic is None and self.clock() - pressed < SOON:
            if not self.microphone(self.b):
                mic = self.clock() - pressed
            else:
                self.b.app.pause(0.3)
        told = [f"microphone closed after {mic:.1f} s" if mic is not None else f"microphone still open after {SOON:.0f} s"]
        if mic is None:
            wrong.append(f"{self.b.name}'s {told[0]}")
        if work == self.broadcasts:
            sound = self.arrives()
            said = self.until(self.words, 3) or []
            told.append(f"{sound:.0f} bytes a second reach {self.a.name}, {self.rate:.0f} before; it says {said}")
            if sound >= SOUND:
                wrong.append(f"{self.a.name} still hears {self.b.name}: {sound:.0f} bytes a second")
            if not said:
                wrong.append(f"{self.a.name} does not say that it hears {self.b.name} no more: {self.a.app.look().texts[-8:]}")
        return wrong, "; ".join(told)

    def pictures_of(self, name: str) -> str:
        return f"launcher/{self.a.app.photo(name)}, launcher-b/{self.b.app.photo(name)}"

    def log(self) -> str:
        return self.b.app.device.shell("logcat -d -b main,system,events -v epoch | grep -E 'PowerManagerService|am_on_stop_called'", must=False, seconds=60)

    def press_key(self, wait: float = 0.0) -> float:
        """The moment of this clock at which the key was surely pressed."""
        self.b.app.device.shell(f"sleep {max(0.0, wait):.2f}; {self.button()}", seconds=60)
        return self.clock()

    def button(self) -> str:
        """The emulator's own power button: "input" needs 1 to 3 s until the key is pressed, never the same."""
        if not self.device:
            found = re.search(r"add device \d+: (/dev/input/event\d+)\s+name:\s+\"Power Button\"", self.b.app.device.shell("getevent -p", must=False))
            if not found:
                raise Unproven("the emulator has no power button")
            self.device = found[1]
        return "; ".join(f"sendevent {self.device} {event}" for event in ("1 116 1", "0 0 0", "1 116 0", "0 0 0"))

    device = ""

    def seconds(self) -> int:
        return self.b.app.now()[0] // 1000

    # ---- checks ----

    def heard(self) -> str:
        """Shows that an open microphone and its sound are seen, and that they last."""
        self.broadcasts()
        self.b.app.pause(10)
        if not self.microphone(self.b) or self.arrives() < SOUND or self.words():
            raise Unproven(f"the broadcast did not last for 10 s: {self.told(self.b)}; {self.a.name} says {self.words()}")
        return f"{self.b.name} broadcasts, {self.rate:.0f} bytes a second reach {self.a.name}, still after 10 s [{self.pictures_of('broadcast')}]"

    def alone(self, work) -> str:
        work()
        before = self.seconds()
        pressed = self.press_key()
        wrong, told = self.ended(work, pressed)
        gap = slept(self.log(), before + 3)
        if not gap:
            raise Unproven(f"the key did not turn the screen off; {told}")
        self.b.app.device.shell("input keyevent KEYCODE_WAKEUP")
        self.b.app.pause(3)
        if not wrong and self.microphone(self.b):
            wrong.append(f"{self.b.name}'s microphone opens again with the screen")
        picture = self.pictures_of("after the key")
        if wrong:
            raise Fault(f"{'; '.join(wrong)} [{picture}]")
        return f"{told}; closed also when the screen is on again [{picture}]"

    def stays(self) -> str:
        """The listener tries to come back all the time, and B's screen is on: nobody there starts a new broadcast."""
        self.broadcasts()
        wrong, told = self.ended(self.broadcasts, self.press_key())
        if wrong:
            raise Unproven(f"the broadcast did not end: {wrong}")
        return f"{told}; {self.closed_for_long()}"

    def closed_for_long(self) -> str:
        self.b.app.device.shell("input keyevent KEYCODE_WAKEUP")
        if not self.until(lambda: any(LOST in text for text in self.words()), 10):
            raise Unproven(f"{self.a.name} does not try to come back: {self.a.app.look().texts[-8:]}")
        begun = self.clock()
        while (at := self.clock() - begun) < WATCH:
            if self.microphone(self.b):
                raise Fault(f"{at:.0f} s after the screen came on, {self.b.name}'s microphone is open again, and nobody started a broadcast: "
                            f"{self.told(self.b)} [{self.pictures_of('open again')}]")
            self.b.app.pause(2)
        ago = opened_ago(self.b.app.device.shell("cmd appops get com.immortal.launcher.debug RECORD_AUDIO", must=False))
        if ago < self.clock() - begun:
            raise Fault(f"{self.b.name}'s microphone was open for a moment {ago:.0f} s ago, and nobody started a broadcast [{self.pictures_of('was open')}]")
        said = self.words()
        if not any(LOST in text for text in said):
            raise Unproven(f"{self.a.name} did not go on trying for {WATCH:.0f} s: it says {said}")
        return f"closed for {WATCH:.0f} s with the screen on, opened last {ago:.0f} s ago, while {self.a.name} says {said} [{self.pictures_of('stays closed')}]"

    def lit(self, work) -> str:
        """A timer from a third room ends half a second after the key; only tries that met the moment count."""
        told, hits, sure, late = [], 0, 0, 0.0
        for number in range(1, TRIES + 1):
            work()
            before = self.seconds()
            self.started()
            wrong, seen = self.ended(work, self.press_key(TIMER - AIM - KEY + late))
            log = self.log()
            gap = slept(log, before + TIMER)
            if not gap:
                told.append(f"{number}: the key did not turn the screen off")
                continue
            if gap[1] > LIT:
                told.append(f"{number}: missed, lit again after {gap[1]:.1f} s")
                late += min(gap[1] - AIM, 1.5) if gap[1] < 90 else -0.6        # never lit again: the timer came first
                continue
            dark = before + TIMER - gap[0]
            kind = "the page was stopped" if stopped(log, dark, dark + SOON) else "the page was never stopped"
            hits, sure = hits + 1, sure + (kind != "the page was stopped")
            told.append(f"{number}: lit again after {gap[1]:.1f} s, {kind}; {seen}")
            if wrong:
                raise Fault(f"{'; '.join(wrong)}. Tries: {told} [{self.pictures_of('the key and a timer')}]")
            if hits >= ENOUGH and sure >= SURE:
                break
        if hits < ENOUGH or sure < SURE:
            raise Unproven(f"{hits} of {len(told)} tries met the moment, in {sure} the page was never stopped; wanted are {ENOUGH} and {SURE}: {told}")
        words = f"{hits} tries met the moment and passed: {told}"
        if work != self.broadcasts:
            return words
        self.no_timers()                                # the card of the last one lies over what the listener says
        try:
            return f"{words}; {self.closed_for_long()}"
        except (Fault, Unproven) as error:
            raise type(error)(f"{error}. Before that, {words}") from error

    def started(self) -> None:
        number = secrets.token_hex(6)
        self.ringing = [*self.ringing, number]
        self.tells("timer_set", {**self.timer_is(number, "run", round(TIMER * 1000), 1)})
