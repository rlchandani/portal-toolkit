# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_ring.py: no device. The calls run against a model of both sides with a clock of its own; without a fault
everything must PASS, and every check must FAIL for at least one planted fault."""
import contextlib
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import between              # noqa: E402
import phone                # noqa: E402
import ring                 # noqa: E402
from portal import NAME     # noqa: E402
from results import Fault, Results, Unproven                # noqa: E402
from screen import Screen   # noqa: E402
from test_pairtest import node, screen                      # noqa: E402


class World:
    """The phone, the Portal and what is between them: one object plays all three."""
    call_id, hold, handed, offers = "ph0123456789abcdef", 0.0, "", ()

    def __init__(self, *wrong):
        self.wrong, self.now, self.next = wrong, 0.0, 0.0
        self.open, self.main, self.at, self.on, self.front, self.shaded = True, True, "Home", False, "main", False
        self.moments, self.waiting = [], []             # waiting: the Portal's messages for the phone
        self.phase, self.ended, self.began, self.id = "", None, 0.0, 0
        self.ringing, self.own, self.shut, self.timer, self.second = False, "", 0.0, False, False
        self.buried = False                             # an ended call's page is left under the app's own

    # ---- time ----

    def clock(self):
        self.pause(0.01)
        return self.now

    def pause(self, seconds):
        end = self.now + seconds
        while self.now < end:
            self.now = min(end, self.now + 0.05)
            self.tick()

    def every(self):
        if not self.open:
            return 0.1 if self.on and "deaf-when-closed" not in self.wrong else 0
        slow = 4.6 if f"slow-{self.at}" in self.wrong or self.second and "one-loop" in self.wrong else 0
        return slow or (1.5 if f"eager-{self.at}" in self.wrong else 0) or (1.5 if self.at == "Calls" else 2.0)

    def tick(self):
        if self.phase == "DIALING" and self.now - self.began >= 4 and "never-gives-up" not in self.wrong:
            self.phase, self.ended = "", "OFFLINE"
        if self.shut and self.now >= self.shut:
            self.shut = 0.0
            if self.front == "call":
                self.front = "main" if self.main else "home"
        every = self.every()
        if every and self.now >= self.next:
            self.next = self.now + every
            self.moments.append((self.now, "asked"))
            waiting, self.waiting = self.waiting, []
            if self.hold < 4:
                for what in waiting:
                    self.hears(what)

    def hears(self, what):
        kind, number, at = what
        if kind == "end":
            if self.own == number:
                self.closes()
            return
        if at < self.now - (30 if "late" in self.wrong else 4):
            return                                      # nobody rings for a call that is over
        if self.own and self.own != number:             # it still rings for the one before
            if self.phase == "DIALING" and number == self.id:
                self.phase, self.ended = "", "BUSY"
            return
        self.moments += [(self.now, "given"), (self.now, "rings")]
        self.ringing, self.own = True, number
        if self.open and not self.buried:
            self.front = "call"
        if self.phase == "DIALING" and number == self.id:
            self.phase = "RINGING"

    def closes(self):
        self.ringing, self.own = False, ""
        if "screen-stays" not in self.wrong:
            self.shut = self.now + 4

    # ---- between ----

    def times(self, what, since):
        return [t for t, w in self.moments if w == what and t > since]

    def asked(self, since):
        return self.times("asked", since)

    def given(self, since):
        return next(iter(self.times("given", since)), None)

    def rang(self, since):
        return next(iter(self.times("rings", since)), None)

    # ---- the Portal ----

    def call(self, _):
        self.id += 1
        self.phase, self.ended, self.began = "DIALING", None, self.now
        self.waiting.append(("ring", self.id, self.now))

    def calling(self, *_):
        """Both the Portal's word and the phone's: told apart by who asks (Handset and Room below)."""
        return {**({"call": {"phase": self.phase}} if self.phase else {}), **({"ended": {"reason": self.ended}} if self.ended else {})}

    def end_call(self):
        if self.phase:
            self.waiting.append(("end", self.id, self.now))
        self.phase, self.ended = "", None

    def sound(self):
        return ""

    def start_timer(self, *_):
        self.timer = True

    def end_timers(self):
        pass


class Handset:
    """The phone's hands and eyes."""
    def __init__(self, world):
        self.world, self.pause = world, world.pause

    def nothing(self, *_, **__):
        return None
    clear_notices = go_home_page = wifi = ready = only_at_home = stop = nothing

    def calling(self):
        return self.world.front == "call"

    def shade(self, down):
        self.world.shaded = down

    def bring(self):
        w = self.world
        if not w.open:
            w.next = w.now
        w.open = w.main = True
        w.front = "call" if w.own else "main"
    open = bring

    def again(self):
        self.world.ringing, self.world.own, self.world.buried = False, "", False
        self.bring()

    def leave(self):
        self.world.open, self.world.front = "rings-when-off" in self.world.wrong and not self.world.on, "home"

    def sweep_away(self):
        self.leave()
        self.world.main = False
        if "buried-for-good" not in self.world.wrong:
            self.world.buried = False

    def tab(self, place):
        self.world.at = place

    def page(self, _, place):
        self.world.at = place

    def switch(self, _):
        return self.world.on, (0, 0, 1, 1)

    def tap(self, _):
        self.world.on = "switch-dead" not in self.world.wrong

    def notices(self):
        return [phone.INCOMING] if self.world.ringing and "no-notice" not in self.world.wrong else []

    def told(self, _):
        return self.world.timer

    def has_main(self):
        return self.world.main

    def call_screens(self):
        count = int(self.world.front == "call" or self.world.buried)
        return count * (2 if "two-screens" in self.world.wrong else 1)

    def in_front(self):
        return self.world.front

    def add_away(self, _):
        self.world.second = True
        return "before"

    def sessions(self, _):
        self.world.second = False

    def away_tries(self):
        return 7

    def evidence(self, _):
        return "shots/x.png"

    def look(self):
        w = self.world
        words = [NAME, "Portal audio call", "Answer"] if w.front == "call" else [f"‹ {w.at}", ring.TIMER]
        if w.on:
            words.append(ring.LISTENS)
        return screen(*(node(t, (10, 500 + 90 * i, 900, 560 + 90 * i), True) for i, t in enumerate(words)))

    def wait(self, what, wanted, seconds=0, fault=False):
        found = wanted(self.look())
        if not found:
            raise (Fault if fault else Unproven)(f"not there: {what}")
        return found

    def wait_for(self, label, seconds=0, fault=False):
        if label != "Household list":
            self.wait(label, lambda s: s.has(label), seconds, fault)

    def press_in_shade(self, title):
        self.press(title)
        if title == "Answer" and self.world.buried:
            raise Unproven("“Answer” among the notices does nothing")

    def press(self, label, find=None):
        w = self.world
        if label == "Answer" and "answer-dead" not in w.wrong:
            w.ringing, w.front, w.phase = False, "main" if w.buried else "call", w.phase if w.buried else "CONNECTING"
        elif label == "End" and "end-dead" not in w.wrong:
            w.phase, w.ended = "", "HUNG_UP"
            w.closes()
        elif label == "Decline":
            w.closes()
        elif label.endswith("is done"):
            w.main = True
            w.at = "Home" if "wrong-page" in w.wrong else "Timers"
            live, w.open = bool(w.own), True
            w.front = "call" if live and "covers-call" not in w.wrong else "main"
            w.buried = "covers-call" in w.wrong if live else "buries" in w.wrong and bool(w.shut)


def outcome(*wrong, times=4, part="ring"):
    world = World(*wrong)
    with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
        results = Results(list(ring.NAMES[part]), Path(folder), lambda _: "shots/x.png")
        test = ring.RingTest(Handset(world), world, world, results, Path(folder), "launcher")
        test.clock, test.ready, test.contact = world.clock, lambda: None, lambda: None
        old, ring.TIMES = ring.TIMES, times
        try:
            test.run(part)
        finally:
            ring.TIMES = old
        return results.found


FAULTS = {
    "slow-Home": ["ring/on-home"], "slow-List": ["ring/on-list"], "slow-Calls": ["ring/on-calls"], "one-loop": [ring.AWAY],
    "screen-stays": ["ring/on-home", "ring/opened-again"], "rings-when-off": ["ring/left"], "never-gives-up": ["ring/left"],
    "late": ["ring/no-late-ring", "ring/called-twice"], "end-dead": ["ring/answered"], "answer-dead": ["ring/answered"], "switch-dead": ["ring/when-closed-on"],
    "deaf-when-closed": ["ring/when-closed-left", "ring/notice-during-call"], "no-notice": ["ring/when-closed-left"],
    "two-screens": ["ring/notice-during-call"], "covers-call": ["ring/notice-during-call", "ring/screen-after-notice-in-call"], "buries": ["ring/screen-after-notice-when-over"], "wrong-page": ["ring/notice-during-call"]}


class Flow(unittest.TestCase):
    def test_good(self):
        self.assertEqual({n: t for n, t in outcome().items() if t[0] != "PASS"}, {})

    def test_every_fault_is_found(self):
        proven = set()
        for fault, names in FAULTS.items():
            with self.subTest(fault):
                found = outcome(fault)
                self.assertEqual({n: found[n] for n in names if found[n][0] != "FAIL"}, {})
                self.assertNotIn("mistake in the kit", str(found))
            proven |= set(names)
        # opened again is the same step with the switch on and off; the red one fails when the check does NOT notice
        self.assertEqual(set(ring.NAMES["ring"]) - proven, {"ring/when-closed-opened-again", *ring.RED})

    def test_a_late_ring_spoils_nothing_else(self):
        found = outcome("late")
        self.assertEqual([name for name, told in found.items() if told[0] != "PASS"], ["ring/no-late-ring", "ring/called-twice"])
        self.assertIn("BUSY", found["ring/called-twice"][1])
        self.assertIn("for a call that is over", found["ring/no-late-ring"][1])

    def test_the_way_out_is_told(self):
        name = "ring/screen-after-notice-when-over"
        self.assertIn("swiping the app away helps, leaving and opening the app did not", outcome("buries")[name][1])
        self.assertIn("nothing helped", outcome("buries", "buried-for-good")[name][1])

    def test_only_the_closed_app(self):
        found = outcome(part="ring-closed")
        self.assertEqual((set(found), {told[0] for told in found.values()}), (set(ring.CLOSED), {"PASS"}))

    def test_the_red_one_needs_a_ring_that_is_late(self):
        self.assertIn("as it must: asked every", outcome()["red/ring"][1])
        self.assertEqual(outcome("slow-Home")["red/ring"][0], "NOT RUN")


class Words(unittest.TestCase):
    def test_verdict(self):
        good, slow, none = ring.Ring(1.0, 1.0, 1.2, None), ring.Ring(3.4, 3.5, 3.6, None), ring.Ring(None, None, None, 4.2)
        self.assertEqual(ring.verdict([good, good]), "2 of 2 rang, median 1.0 s, worst 1.0 s (screen 1.2 s, worst 1.2 s)")
        blind = ring.Ring(1.0, 1.0, None, None, True)
        for rings in ([good, slow], [good, none], [none], [good, blind]):
            self.assertRaises(Fault, ring.verdict, rings)

    def test_what_goes_between(self):
        def answer(*kinds):
            return json.dumps({"sig": "x", "payload": json.dumps({"ok": True, "msgs": [{"t": kind, "b": {"i": "1"}} for kind in kinds]})}).encode()

        def said(kind, reply):
            return json.dumps({"t": kind, "b": {"i": "1", "to": "x", "r": reply}}).encode()
        self.assertEqual(between.call_words(between.POLL, b"{}", answer("call_end", "call_ring")), "given")
        self.assertEqual(between.call_words(between.POLL, b"{}", answer("call_end")), "")
        self.assertEqual(between.call_words(between.POLL, b"{}", b'{"error": "unauthorized"}'), "")
        self.assertEqual(between.call_words(between.SEND, said("call_reply", "r"), b"{}"), "rings")
        self.assertEqual(between.call_words(between.SEND, said("call_reply", "d"), b"{}"), "")
        self.assertEqual(between.call_words(between.SEND, said("call_end", "r"), b"{}"), "")
        self.assertEqual(between.call_words("/remote/timers", b"[]", b"[]"), "")

    def test_what_a_late_ring_came_with(self):
        told = {"now": 5, "portal": {"id": "x", "name": "Kit room", "inCall": False}, "msgs": [{"t": "call_ring", "b": {"i": "1"}}, {"t": "call_end", "b": {}}]}
        said = between.handed_over(json.dumps({"payload": json.dumps(told), "sig": "s"}).encode())
        self.assertEqual(said, "messages ['call_ring', 'call_end'], inCall False, now 5")

    def test_a_pile_of_notices_is_spread_first(self):
        with tempfile.TemporaryDirectory() as folder:
            handset = phone.Phone(mock.Mock(), Path(folder), Path(folder), pause=lambda _: None)
            taps, piled, single = [], (100, 700, 900, 760), (100, 900, 900, 960)
            handset.tap = lambda box: taps.append(tuple(box))

            def look():
                rows = [node("Green pot is done", box) for box in (piled, single)[len(taps):len(taps) + 1]]
                text = "<hierarchy>" + node(box=(0, 0, 1080, 2400), inner="".join(rows)) + "</hierarchy>"
                return Screen(text.replace(phone.PACKAGE, phone.SHADE))
            handset.look_all = look
            handset.press_in_shade("Green pot is done")
            self.assertEqual(taps, [piled, single])

    def test_a_notice_that_goes_late_was_tapped(self):
        with tempfile.TemporaryDirectory() as folder:
            handset = phone.Phone(mock.Mock(), Path(folder), Path(folder), pause=lambda _: None)
            taps, seen = [], [(1, 1, 9, 9), (1, 1, 9, 9), None]
            handset.tap, handset.in_shade = taps.append, lambda _: seen.pop(0)
            handset.press_in_shade("Answer")
            self.assertEqual(len(taps), 1)
            handset.in_shade = lambda _: None
            self.assertRaises(Unproven, handset.press_in_shade, "Answer")

    def test_a_page_asked_about_too_often(self):
        found = outcome("eager-Home")
        self.assertEqual((found["ring/on-home"][0], found["ring/on-list"][0]), ("NOT RUN", "PASS"))

    def test_activities(self):
        dump = ("  * Task{1 #9 type=standard}\n    * Hist  #1: ActivityRecord{a1 u0 com.portalinstaller/.ui.calls.PhoneCallActivity t9}\n"
                "    * Hist  #0: ActivityRecord{b2 u0 com.portalinstaller/.MainActivity t9}\n"
                "  topResumedActivity=ActivityRecord{a1 u0 com.portalinstaller/.ui.calls.PhoneCallActivity t9}\n")
        self.assertEqual(phone.in_front(dump), "com.portalinstaller/.ui.calls.PhoneCallActivity")
        self.assertEqual((phone.records(dump, phone.CALL_SCREEN), phone.records(dump, ".MainActivity")), (1, 1))
        gone = "  mLastPausedActivity: ActivityRecord{d4 u0 com.portalinstaller/.ui.calls.PhoneCallActivity t9 f}}\n"
        self.assertEqual(phone.records(dump + gone, phone.CALL_SCREEN), 1)
        self.assertEqual(phone.records(dump + "    * Hist  #0: ActivityRecord{c3 u0 com.portalinstaller/.ui.calls.PhoneCallActivity t10}", phone.CALL_SCREEN), 2)
        self.assertEqual(phone.in_front(""), "")


if __name__ == "__main__":
    unittest.main()
