# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""An alarm is due on a Portal that is in an answered call, and somebody presses its power key just before. The key ends the call; the alarm
turns the screen on again at once, so that Android's word of the dark screen comes late. Whether a try met that moment is read from Android's
own log and not from the launcher's: the screen went off by the key at most 1.5 s before the alarm, and came on again within 2.5 s."""
import json
import re
import statistics

from longer import LongerTest
from results import Fault, Unproven

NAMES = {"duo-alarm": ("duo-alarm/alarm-alone", "duo-alarm/power-key-just-before")}
AIMS = (0.8, 0.5, 0.2) * 4  # s before the alarm
KEY = 1.8                   # s: "input" needs about so long until the key is pressed, during a call; each try measures it anew
EARLY = 6                   # s before the alarm: from there on the emulator counts by itself
ENOUGH = 6                  # so many tries must have met the moment
SURE = 3                    # and it goes on, if it can, until so many surely were of the right kind
NEAR, LIT = 1.5, 2.5
ENDED = 6.0                 # s after the alarm: so long both may need to end the call
LABEL = "Kit alarm"


def slept(log: str, due: float):
    """(seconds from the power key's dark screen to the alarm, seconds until it was lit again) in "logcat -v epoch", or None."""
    def times(words: str) -> list:
        return [float(at) for at in re.findall(r"(?m)^\s*(\d+\.\d+) .*" + words, log)]
    off = [at for at in times("Going to sleep due to power_button") if due - 5 < at < due + 5]
    if not off:
        return None
    on = [at for at in times("Waking up from") if at > off[-1]]
    return due - off[-1], (on[0] - off[-1] if on else 99.0)


def late(log: str, due: float) -> str:
    """Whether the word of the dark screen came while the call page was paused and not yet stopped: "surely", "possible" or "no". Android
    notes when everybody has had that word and how many ms it took; the page got it somewhere in between."""
    told = [(float(at) - int(ms) / 1000, float(at)) for at, ms in re.findall(r"(?m)^\s*(\d+\.\d+) .*power_screen_broadcast_done: \[0,(\d+),", log)
            if due - 5 < float(at) < due + 15]

    def page(what: str, after: float) -> float:
        times = [float(at) for at in re.findall(rf"(?m)^\s*(\d+\.\d+) .*am_on_{what}_called: \[0,[\w.]+\.CallActivity,", log)]
        return next((at for at in times if at >= after), float("inf"))
    paused = page("paused", due - 5)
    stopped = page("stop", paused)
    if any(sent >= paused and done <= stopped for sent, done in told):
        return "surely"
    return "possible" if any(sent <= stopped and done >= paused for sent, done in told) else "no"


def met(gap) -> bool:
    return gap is not None and 0 <= gap[0] <= NEAR and gap[1] <= LIT


class AlarmTest(LongerTest):
    def run(self, part: str) -> None:
        try:
            self.results.group(f"{part}/", lambda: self.all(NAMES[part], (self.alone, self.key)))
        finally:
            self.line.path.unlink(missing_ok=True)

    def all(self, names: tuple, works: tuple) -> None:
        for name, work in zip(names, works):            # neither needs the other
            with self.results.check(name, go_on=True) as seen:
                seen.append(work())

    def called(self) -> int:
        """B is in an answered call and an alarm is set there. When it is due, in ms of B's clock."""
        b = self.b.app
        for room in (self.a, self.b):
            room.end_call()
        b.device.shell("input keyevent KEYCODE_WAKEUP")
        if self.rings():
            self.dismissed()
        b.stop()
        b.write_prefs("immortal_alarm_ledger", {})      # a ringing alarm outlasts a restart, and would light the screen again
        now, offset = b.now()
        due = -(-(now + 75_000) // 60_000) * 60_000
        minute = (due // 60_000 + offset) % 1440
        b.write_prefs("immortal_alarms_more", {"alarms": json.dumps([{"id": 1, "enabled": True, "hour": minute // 60, "minute": minute % 60,
                                                                     "label": LABEL, "days": [1, 2, 3, 4, 5, 6, 7]}])})
        self.quiet()
        if self.rings():
            raise Unproven("the alarm of the try before still rings")
        self.answered(self.a, self.b)
        if not self.microphone(self.b):
            raise Unproven(f"{self.b.name} is in a call and does not record: {self.told(self.b)}")
        if b.now()[0] > due - (EARLY + 1) * 1000:
            raise Unproven("the call was not there in time before the alarm")
        return due

    def wait_until(self, moment: int) -> None:
        while (left := moment - self.b.app.now()[0]) > 0:
            self.b.app.pause(min(2.0, left / 1000 + 0.1))

    def rings(self) -> bool:
        """The alarm's own page, or its strip on the page of a call. Home names the next alarm too, without Snooze."""
        words = self.shown()
        return any(LABEL in word or "Alarm ringing" in word for word in words) and any(word.startswith("Snooze") for word in words)

    def dismissed(self) -> None:
        box = next((n.box for n in self.nodes(self.b) if n.text in ("Dismiss", "Stop alarm") and not n.box.empty), None)
        if box:
            self.b.app.device.shell("input tap {} {}".format(*box.center))
            self.b.app.pause(1)

    def alone(self) -> str:
        """Nobody presses anything: the alarm comes, and the call is not hung up by it."""
        for room in (self.a, self.b):
            self.helper(room)
        self.hear()
        due = self.called()
        self.wait_until(due + 2000)
        if not self.until(self.rings, 10):
            raise Unproven(f"the alarm does not ring on {self.b.name}: {self.shown()[:10]}")
        self.b.app.pause(5)
        picture = f"launcher-b/{self.b.app.photo('alarm in a call')}"
        states = {room.name: room.phase() or room.calling().get("ended") for room in (self.a, self.b)}
        if any(state != "LIVE" for state in states.values()):
            raise Fault(f"the alarm alone ends the call: {states} [{picture}]")
        return f"the alarm rings and the call goes on [{picture}]"

    def key(self) -> str:
        """The key some moments before the alarm, again and again; only tries that met the moment count."""
        told, hits, slow, kinds = [], 0, [], {"surely": 0, "possible": 0, "no": 0}
        for number, aim in enumerate(AIMS, 1):
            try:
                due = self.called()
            except (Unproven, Fault) as error:
                told.append(f"{number}: no call ({str(error)[:60]})")
                if len(told) >= 3 and all("no call" in one for one in told[-3:]):
                    raise Unproven(f"three tries in a row without a call: {told}") from error
                continue
            # Android 10's "date" knows whole seconds only
            wait = max(0.0, EARLY - aim - (statistics.median(slow) if slow else KEY))
            self.b.app.device.shell(f"while [ $(date +%s) -lt {due // 1000 - EARLY} ]; do sleep 0.02; done; sleep {wait:.2f}; input keyevent KEYCODE_POWER", seconds=150)
            self.wait_until(due + round(ENDED * 1000))
            log = self.b.app.device.shell("logcat -d -b main,system,events -v epoch | grep -E 'PowerManagerService|power_screen_broadcast|am_on_(paused|stop)_called'",
                                          must=False, seconds=60)
            gap = slept(log, due / 1000)
            if gap:
                slow.append(EARLY - wait - gap[0])
            if not met(gap):
                told.append(f"{number}: missed ({gap and tuple(round(s, 1) for s in gap)})")
                continue
            hits, kind = hits + 1, late(log, due / 1000)
            kinds[kind] += 1
            told.append(f"{number}: {gap[0]:.1f} s before, lit again after {gap[1]:.1f} s, late word: {kind}")
            left = [f"{room.name} is still in the call ({room.phase()})" for room in (self.a, self.b) if room.phase()]
            if self.microphone(self.b):
                left.append(f"{self.b.name}'s microphone is open")
            if left:
                raise Fault(f"{'; '.join(left)}, {ENDED:.0f} s after the alarm. Tries: {told} [launcher-b/{self.b.app.photo('alarm after the key')}]")
            if hits >= ENOUGH and kinds["surely"] >= SURE:
                break
        if hits < ENOUGH:
            raise Unproven(f"only {hits} of {len(told)} tries met the moment, {ENOUGH} are wanted: {told}")
        return f"{hits} tries met the moment, the word of the dark screen came late to the call page: {kinds}; each time the call ended on both sides and the microphone closed: {told}"
