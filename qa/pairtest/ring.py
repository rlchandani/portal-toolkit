# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""The Portal calls the phone. A Portal waits 4 s for a phone to take a ring, then it says that nobody is there; the phone only asks now and
then. So calls are placed at every point between two questions, also right after one, which is the longest wait there is.
"Rings" is the moment the phone tells the Portal so (it opens its call screen, its notice and its ringtone in the same step); "screen" is
when Android has the call screen in front. Both count from just before the Portal is told to call."""
import statistics
import time
from dataclasses import dataclass
from typing import Optional

from pairtest import PairTest
from phone import INCOMING
from portal import NAME
from results import Fault, Unproven

PLACES = {"ring/on-home": ("Home", 2.0), "ring/on-list": ("List", 2.0), "ring/on-calls": ("Calls", 1.5)}
AWAY = "ring/second-portal-off"
OPEN = (*PLACES, AWAY, "ring/opened-again", "ring/left", "ring/no-late-ring", "ring/answered", "ring/called-twice")
CLOSED = ("ring/when-closed-on", "ring/screen-after-notice-in-call", "ring/screen-after-notice-when-over", "ring/when-closed-left", "ring/when-closed-opened-again",
          "ring/notice-during-call")
RED = ("red/ring",)
NAMES = {"ring": (*OPEN, *CLOSED, *RED), "ring-closed": CLOSED}

TIMES = 10
LATEST = 3.0                # a second less than the Portal waits: slower Wi-Fi than this runner's needs it
GIVES_UP = 6.0              # the Portal says it after 4 s and a little
WATCH = 8.0
KEPT = 31.0                 # so long the Portal keeps a message that the phone did not fetch
PARKED = 26.0               # and so long it holds a question of an app in the background open
HELD = 5.0
SOON = (0.3, 1.0, 1.8)      # "within 2 s"
SWITCH = "Ring when Portal Toolkit is closed"
LISTENS = "On · listening on the home Wi-Fi"
TIMER = "Green pot"
DONE = f"{TIMER} is done"
UP = ("CONNECTING", "LIVE")


@dataclass(frozen=True)
class Ring:
    """Seconds after the Portal was told to call; None: it did not happen."""
    given: Optional[float]      # the Portal's answer with the ring left
    rang: Optional[float]
    screen: Optional[float]
    gave_up: Optional[float]
    open: bool = False          # the app is open, so a ring must bring its screen

    def __str__(self) -> str:
        def said(value) -> str:
            return "never" if value is None else f"{value:.2f}"
        return f"given {said(self.given)}, rings {said(self.rang)}, screen {said(self.screen)}" + \
            (f", the Portal gave up after {said(self.gave_up)}" if self.gave_up is not None else "")


def verdict(rings: list, latest: float = LATEST) -> str:
    """The delays in words; a ring that is missing or late raises."""
    came = [r.rang for r in rings if r.rang is not None]
    seen = [r.screen for r in rings if r.screen is not None]
    words = f"{len(came)} of {len(rings)} rang"
    if came:
        words += f", median {statistics.median(came):.1f} s, worst {max(came):.1f} s"
    if seen:
        words += f" (screen {statistics.median(seen):.1f} s, worst {max(seen):.1f} s)"
    if len(came) < len(rings):
        raise Fault(words)
    if blind := sum(r.open and r.screen is None for r in rings):
        raise Fault(f"{words}; {blind} times without a call screen")
    if max(came) > latest:
        raise Fault(f"{words}: later than {latest:.0f} s")
    return words


class RingTest(PairTest):
    clock = staticmethod(time.monotonic)

    def run(self, part: str) -> None:
        self.results.group("ring/", lambda: self.ring(NAMES[part]))
        if RED[0] in NAMES[part]:
            self.results.group("red/", self.red)

    def ring(self, plan: tuple) -> None:
        self.phone.wifi()
        self.ready()
        self.phone.only_at_home()
        self.contact()
        print(f"the Portal's addresses: {self.portal.sound()}", flush=True)
        works = (*(lambda name=name: self.ten(name) for name in PLACES), self.second_away, self.opened_again, self.left, self.no_late_ring,
                 self.answered, self.calls_again, self.closed_on, self.after_notice_in_call, self.after_notice_when_over,
                 self.closed_left, self.closed_opened_again, self.notice)
        for name, work in zip((*OPEN, *CLOSED), works):
            if name not in plan:
                continue
            with self.results.check(name, go_on=True) as seen:
                self.quiet()
                told = work()
                if told:
                    seen.append(told)

    # ---- one call ----

    def quiet(self) -> None:
        """No call, and the app is open. What the check before left behind must not fail this one."""
        self.portal.end_call()
        self.phone.shade(False)
        self.phone.bring()
        self.phone.pause(1)
        if not self.until(lambda: not self.phone.calling(), 10) or self.phone.call_screens():
            self.phone.again()
            self.phone.pause(PARKED)        # the Portal may still answer the killed app's last question, and a ring would go there

    def no_call_screen(self) -> None:
        if not self.until(lambda: not self.phone.calling(), 20):
            raise Fault("the phone's call screen stays, though the Portal has hung up")

    def until(self, find, seconds: float):
        end = self.clock() + seconds
        while not (found := find()) and self.clock() < end:
            self.phone.pause(0.1)
        return found

    def call(self, screen: bool = True, watch: float = WATCH) -> Ring:
        """`screen`: the call screen is awaited as well (the app is open)."""
        begun = self.clock()
        self.portal.call(self.between.call_id)
        rang = shown = gave_up = None

        def since(moment):
            return None if moment is None else moment - begun
        while self.clock() < begun + watch:
            rang = rang or self.between.rang(begun)
            if screen and not shown and self.phone.calling():
                shown = self.clock()
            if rang and (shown or not screen):
                break
            if not rang and self.portal.calling().get("ended"):
                gave_up = self.clock()
                break
            self.phone.pause(0.05)
        ring = Ring(since(self.between.given(begun)), since(rang), since(shown), since(gave_up), screen)
        print(f"         call: {ring}; asked at {', '.join(f'{t - begun:.2f}' for t in self.between.asked(begun - 3))}", flush=True)
        return ring

    def hang_up(self) -> None:
        self.portal.end_call()
        self.no_call_screen()
        self.phone.pause(0.5)

    # ---- ten calls from one page ----

    def go(self, place: str) -> None:
        if place == "Calls":
            self.phone.page("This home", "Calls")
        else:
            self.phone.tab(place)
        if place == "List":
            self.phone.wait_for("Household list")

    def pace(self) -> float:
        """Seconds from one question to the next, with nothing going on."""
        begun = self.clock()
        if not self.until(lambda: len(self.between.asked(begun)) >= 6, 60):
            raise Fault(f"the open app asked the Portal {len(self.between.asked(begun))} times in 60 s")
        asked = self.between.asked(begun)
        return statistics.median(b - a for a, b in zip(asked, asked[1:]))

    def ten(self, name: str, times: int = 0) -> str:
        (place, every), times = PLACES[name], times or TIMES
        self.go(place)
        pace, rings = self.pace(), []
        if pace < every - 0.3:
            raise Unproven(f"on {place} the phone asks every {pace:.1f} s, not every {every} s: this would prove too little")
        for number in range(times):
            begun = self.clock()
            self.until(lambda: self.between.asked(begun), 10)
            self.phone.pause(every * number / times)        # the first one comes right after a question: the longest wait
            rings.append(self.call())
            if number == 0 and rings[0].screen is not None:
                self.phone.wait(f"{NAME} calls, with a button to answer", lambda s: s.has(NAME) and s.has("Portal audio call") and
                                s.buttons("Answer"), 8, fault=True)
                self.results.note("REPORT", name, f"{self.phone.evidence(name)}")
            self.hang_up()
        words = f"asked every {pace:.1f} s; "
        try:
            return words + verdict(rings)
        except Fault as error:
            raise Fault(words + str(error)) from error

    def second_away(self) -> str:
        """Another Portal in the list that does not answer at all, as one without power."""
        self.phone.stop()
        before = self.phone.add_away("Cellar")
        try:
            self.phone.open()
            told = self.ten("ring/on-home")
            tries = self.phone.away_tries()
            if not tries:
                raise Unproven(f"the phone never tried the second Portal; {told}")
            return f"{told}; the other one was tried {tries} times"
        finally:
            self.phone.stop()
            self.phone.sessions(before)
            self.phone.open()

    # ---- just left, just opened ----

    def opened_again(self) -> str:
        """The app was away long enough for the Portal to forget the phone."""
        rings = []
        for wait in SOON:
            self.phone.leave()
            self.phone.pause(8)
            self.phone.bring()
            self.phone.pause(wait)
            rings.append(self.call())
            self.hang_up()
        return f"called {', '.join(map(str, SOON))} s after opening: {verdict(rings)}"

    def left(self) -> str:
        """The switch is off, so a phone whose app was left does not ring, and the Portal must say so soon."""
        self.phone.leave()
        self.phone.pause(1.5)
        ring = self.call(screen=False)
        if ring.rang is not None:
            raise Fault(f"“{SWITCH}” is off, the app was left 1.5 s before, and it rang: {ring}")
        reason = self.portal.calling().get("ended", {}).get("reason")
        if ring.gave_up is None or ring.gave_up > GIVES_UP or reason != "OFFLINE":
            raise Fault(f"the Portal does not say in time that the phone is away: {ring}, {reason}")
        self.phone.pause(KEPT)          # else the next check begins with this one's ring
        return f"it does not ring, as the switch says; the Portal says after {ring.gave_up:.1f} s that it is not there"

    def no_late_ring(self) -> str:
        """The same once more, and then the app is opened: nobody is calling any more."""
        self.phone.leave()
        self.phone.pause(1.5)
        ring = self.call(screen=False)
        if ring.gave_up is None:
            raise Unproven(f"the Portal did not give up: {ring}")
        opened = self.clock()
        self.phone.bring()
        if not self.until(lambda: len(self.between.asked(opened)) >= 2, 15):
            raise Unproven("the opened app did not ask the Portal")
        self.phone.pause(1)
        if late := self.between.rang(opened):
            detail = f"opened after the Portal had given up, the phone rang {late - opened:.1f} s later, for a call that is over; the Portal's answer: {self.between.handed}"
            picture = self.phone.evidence("late ring")
            if self.phone.calling():
                self.phone.press("Decline")
            raise Fault(f"{detail} ({picture})")
        return "the opened app stays quiet"

    def calls_again(self) -> str:
        """The Portal gave up, the person calls once more, and then the app is opened: this second call is real and must ring."""
        self.phone.leave()
        self.phone.pause(1.5)
        if self.call(screen=False).gave_up is None:
            raise Unproven("the Portal did not give up")
        self.portal.call(self.between.call_id)
        self.phone.bring()
        self.until(lambda: self.portal.calling().get("call", {}).get("phase") != "DIALING", 6)
        told = self.portal.calling()
        if told.get("call", {}).get("phase") != "RINGING":
            raise Fault(f"the second call does not ring: {told.get('ended') or told.get('call')}; the Portal's answer: {self.between.handed}")
        if not self.until(self.phone.calling, 5):
            raise Fault("the second call rings without a screen")
        return f"the second call rings; the Portal's answer: {self.between.handed}"

    # ---- answering ----

    def answered(self) -> str:
        ring = self.call()
        if ring.screen is None:
            raise Fault(f"no call to answer: {ring}")
        self.phone.press("Answer")
        phase = self.goes_on("answered on the phone")
        self.phone.press("End")
        return f"{phase}; {self.over()}"

    def goes_on(self, when: str) -> str:
        """The Portal's own word. Without a way for the sound it stays at CONNECTING and ends after 15 s: this is told, not hidden."""
        told = self.until(lambda: self.portal.calling().get("call", {}).get("phase") in UP and self.portal.calling(), 6)
        if not told:
            raise Fault(f"{when}, the Portal has {self.portal.calling()}")
        self.until(lambda: self.portal.calling().get("call", {}).get("phase") == "LIVE", 3)
        call = self.portal.calling().get("call")
        if not call:
            raise Fault(f"{when}, then the call ended by itself: {self.portal.calling().get('ended')}; "
                        f"the Portal's answers to the phone's offers of sound: {self.between.offers}")
        return f"{when}: {call['phase']}"

    def over(self) -> str:
        """After "End" on the phone."""
        ended = self.until(lambda: self.portal.calling().get("ended"), 6)
        if not ended:
            raise Fault("“End” on the phone did not end the call on the Portal")
        if ended["reason"] != "HUNG_UP":
            raise Unproven(f"the call was over before “End” was pressed: {ended['reason']}")
        return "“End” on the phone ends it on the Portal"

    # ---- "Ring when closed" is on ----

    def closed_on(self) -> str:
        self.go("Calls")
        on, box = self.phone.switch(SWITCH)
        if on:
            raise Fault("the switch was on already; it must be off at first")
        self.phone.tap(box)
        self.phone.wait_for(LISTENS, 15, fault=True)
        self.listening = True
        return "off at first; now it listens"

    listening = False

    def must_listen(self) -> None:
        if not self.listening:
            raise Unproven("“Ring when closed” could not be turned on")

    def closed_left(self) -> str:
        self.must_listen()
        rings = []
        for wait in SOON:
            self.phone.bring()
            self.phone.pause(5)
            self.phone.leave()
            self.phone.pause(wait)
            rings.append(self.call(screen=False))
            if rings[-1].rang is not None and not self.until(lambda: INCOMING in self.phone.notices(), 5):
                raise Fault("the phone told the Portal that it rings, but there is no notice of a call")
            self.portal.end_call()
            if not self.until(lambda: INCOMING not in self.phone.notices(), 10):
                raise Fault("the notice of the call stays after the Portal has hung up")
        return f"called {', '.join(map(str, SOON))} s after leaving, with its notice: {verdict(rings)}"

    def closed_opened_again(self) -> str:
        self.must_listen()
        return self.opened_again()

    def answered_when_swept(self) -> Ring:
        """A timer has ended and its notice is there; the app is swept away and a call is answered from its notice."""
        phone, portal = self.phone, self.portal
        phone.clear_notices()
        phone.page("‹ Timers", "Timers")
        portal.start_timer(TIMER, 8_000)
        phone.wait_for(TIMER, 12)
        if not self.until(lambda: phone.told(DONE), 30):
            raise Unproven("the phone has no notice of the finished timer")
        portal.end_timers()                         # its own ringing would cover the Portal's call screen, which ends a call
        phone.go_home_page()
        phone.sweep_away()
        ring = self.call(screen=False)
        if ring.rang is None:
            raise Fault(f"with the app swept away it does not ring: {ring}")
        phone.shade(True)
        phone.press_in_shade("Answer")
        if not self.until(phone.calling, 6):
            raise Fault("“Answer” in the notice does not open the call screen")
        return ring

    def notice(self) -> str:
        """During the call the notice of the timer is tapped."""
        self.must_listen()
        phone = self.phone
        ring = self.answered_when_swept()
        phone.shade(True)
        phone.press_in_shade(DONE)
        if not self.until(lambda: phone.calling() and phone.has_main(), 6):
            raise Fault(f"after the tap on the timer's notice the call is not in front: {phone.in_front()}")
        count = phone.call_screens()
        if count != 1:
            raise Fault(f"{count} call screens")
        phase = self.goes_on("after the tap on the notice")
        phone.press("End")
        ended = self.over()
        self.no_call_screen()
        phone.wait("the page Timers", lambda s: s.starting("‹ Timers"), 12, fault=True)
        return f"rang after {ring.rang:.1f} s; one call screen; {phase}; {ended}; then the page Timers"

    def after_notice_in_call(self) -> str:
        return self.next_has_screen(over=False)

    def after_notice_when_over(self) -> str:
        return self.next_has_screen(over=True)

    def next_has_screen(self, over: bool) -> str:
        """A call answered with the app swept away has its page at the bottom of the task, and a tapped notice puts the app's own page on
        top of it. `over`: the tap comes while the call page still tells that the call is over. The next call must have a screen."""
        self.must_listen()
        phone, portal = self.phone, self.portal
        self.answered_when_swept()
        phone.shade(True)
        if over:
            portal.end_call()
            self.phone.pause(1)                     # the phone hears it within a second and then tells it for 4 s
        phone.press_in_shade(DONE)
        in_front, below = phone.in_front(), phone.call_screens()
        portal.end_call()
        self.phone.pause(8)
        if not phone.has_main():
            raise Unproven(f"the tapped notice did not open the app; right after the tap in front: {in_front}")
        after = f"tapped {'on the page of the ended call' if over else 'during the call'}, in front then {in_front}, call pages {below}; " \
                f"8 s after the end {phone.call_screens()}"
        ring = self.call()
        if ring.rang is None:
            raise Fault(f"{after}; the next call does not ring: {ring}")
        if ring.screen is not None:
            return f"{after}; the next call: {ring}"
        picture = phone.evidence("no call screen")
        phone.shade(True)
        try:
            phone.press_in_shade("Answer")
        except Unproven:
            pass                                    # it stays there however often it is tapped: the Portal tells below what came of it
        works = self.until(lambda: portal.calling().get("call", {}).get("phase") in UP, 6)
        raise Fault(f"{after}; the next call rings without a screen ({picture}); “Answer” in its notice "
                    f"{'answers it' if works else 'does nothing'}, in front {phone.in_front()}; {self.way_out()}")

    def way_out(self) -> str:
        """What a person can do about it, the mildest first."""
        tried = []
        for what, does in (("leaving and opening the app", self.phone.leave), ("swiping the app away", self.phone.sweep_away),
                           ("a forced stop", self.phone.stop)):
            self.portal.end_call()
            self.phone.shade(False)
            self.phone.pause(6)
            does()
            self.phone.pause(2)
            if self.phone.in_front().startswith("com.portalinstaller/"):
                self.phone.leave()
            self.phone.bring()
            self.phone.pause(6)
            ring = self.call()
            if ring.screen is not None:
                return f"{what} helps" + (f", {' and '.join(tried)} did not" if tried else "")
            tried.append(what)
        return f"nothing helped: {', '.join(tried)}"

    # ---- can this test fail at all? ----

    def red(self) -> None:
        with self.results.check(RED[0], go_on=True) as seen:
            self.quiet()
            for held in (0.0, HELD, 0.0):
                self.between.hold = held
                try:
                    told = self.ten("ring/on-home", 3)
                except Fault as error:
                    if not held:
                        raise Unproven(f"it fails also without a fault: {error}") from error
                    seen.append(f"with every answer {HELD:.0f} s late it fails, as it must: {error}")
                else:
                    if held:
                        raise Fault(f"every answer came {HELD:.0f} s late and the check did not notice: {told}")
                finally:
                    self.between.hold = 0.0
                    self.quiet()
