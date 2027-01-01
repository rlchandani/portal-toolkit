# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_longer.py: no device."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import longer               # noqa: E402
from results import Results # noqa: E402
from screen import Box, Screen # noqa: E402

WIDE = Box(0, 0, 800, 1280)


def page(*things) -> Screen:
    """(word, left, top, right, bottom, whether it can be tapped)"""
    return Screen("<hierarchy>" + "".join(f'<node text="{w}" class="x" clickable="{str(tap).lower()}" enabled="true" bounds="[{a},{b}][{c},{d}]"/>'
                                          for w, a, b, c, d, tap in things) + "</hierarchy>")


class Model(longer.LongerTest):
    def __init__(self, results, out, wrong):
        app = mock.Mock(pause=self.passes, size="upright", display=WIDE)
        app.photo.return_value = "x.png"
        app.device.shell.side_effect = self.taps
        room = mock.Mock(app=app)
        room.name = "Kit den"
        room.phase.side_effect = lambda: self.mode and "LIVE"
        room.tell.side_effect = lambda _: setattr(self, "mode", "") or setattr(self, "over", self.now)
        super().__init__(room, room, results, out)
        self.wrong, self.now, self.mode, self.rung, self.door, self.dinner, self.line, self.over = wrong, 0.0, "", None, False, False, mock.Mock(), 0.0

    def passes(self, seconds):
        self.now += seconds

    def clock(self):
        self.now += 0.5
        return self.now

    def taps(self, command):
        if command.startswith("input tap 660 245") and self.wrong != "dead stop":
            self.left -= 1
            self.rung, self.stopped = self.now if self.left else None, self.now
        return ""

    stopped = 0.0

    left = 0                    # timers that an earlier check left ringing

    def timer(self):
        self.rung = self.now
        self.ringing.append("1")
        self.left += 1
        return "1"

    def state(self, *_):
        return "ring" if self.rung is not None else "done"

    def sounds(self, after=0):
        return [(int(self.now), 1, "x")]

    def newest(self):
        return self.now

    def chimes(self, after):
        if self.rung is not None:
            return int(self.now > self.rung + 60 or after <= self.rung) if self.wrong != "one ring" else int(after <= self.rung)
        return int(self.wrong == "rings on" and self.now > self.stopped + 55)

    def rings(self, camera=""):
        self.door = True

    def tells(self, kind, _):
        self.dinner = kind == "dinner_call"
        if kind == "timer_update":
            self.rung, self.left = None, 0

    def screen(self, _):
        end = ("End", 600, 20, 780, 110, True)
        keep = ("Keep going", 300, 20, 560, 110, True)
        bar = ("Drop-in from Kit room", 0, 120, 790, 160, False)
        if self.mode == "drop" and self.wrong == "covers" and (self.rung is not None or self.door):
            return page(("Kettle", 50, 500, 700, 600, False), ("Someone’s at the door", 50, 300, 700, 400, False), ("Stop", 50, 700, 300, 800, True), ("Dismiss", 400, 700, 700, 800, True))
        things = []
        if self.mode == "call":
            things = [("Mute", 20, 1100, 200, 1220, True), ("Camera off", 190 if self.wrong == "overlap" else 220, 1100, 400, 1220, True), end]
        elif self.mode == "drop":
            things = [keep if self.wrong != "thin" else ("Keep going", 300, 20, 330, 110, True), end, bar]
        elif self.over:
            door = self.door and not (self.wrong == "short" and self.now - self.over > 9)
            return page(*([("Doorbell at 11:02", 9, 9, 700, 60, False)] if door else []), *([("11:03 · Dinner’s ready", 9, 70, 700, 120, False)] if self.dinner and self.wrong != "one only" else []), ("Home", 0, 1200, 90, 1280, True))
        if self.rung is not None:
            things += [("Kettle", 50, 200, 500, 290, False), ("Stop here stops it in every room", 0, 190, 790, 300, True), ("Stop", 560, 200, 760, 290, True)]
        elif self.door and not (self.wrong == "door lost" and self.stopped):
            things.append(("11:02 · Doorbell", 50, 60 if self.wrong == "line over" else 200, 500, 290, False))
        return page(*things or [("Home", 0, 1200, 90, 1280, True)])

    def covered(self):
        return self.wrong in ("covers", "hides") and self.mode == "drop" and (self.rung is not None or self.door)

    def nodes(self, room):
        return self.screen(room).nodes

    def fresh(self):
        self.mode, self.rung, self.door, self.dinner, self.over, self.stopped = "", None, False, False, 0.0, 0.0

    quiet = fresh

    def hear(self):
        pass

    def helper(self, _):
        pass

    def drops_in(self, _):
        self.mode = "drop"

    def answered(self, *_, video=False):
        self.mode = "call"


class Longer(unittest.TestCase):
    def outcome(self, part, wrong=""):
        names = list(longer.NAMES[part])
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(names, Path(folder), lambda _: "x.png")
            Model(results, Path(folder), wrong).run(part)
            self.said = results.found
            return "".join(results.found[name][0][0] for name in names)

    def test_all(self):
        for part, wrong, seen in (("duo-timer", "", "PPP"), ("duo-timer", "covers", "PFP"), ("duo-timer", "hides", "PFP"), ("duo-small", "hides", "PPF"), ("duo-timer", "dead stop", "FNN"), ("duo-timer", "rings on", "FNN"),
                                  ("duo-timer", "one ring", "NNN"), ("duo-timer", "door lost", "PFP"),
                                  ("duo-late", "", "P"), ("duo-late", "one only", "F"), ("duo-late", "short", "F"),
                                  ("duo-small", "", "PPP"), ("duo-small", "overlap", "FNN"), ("duo-small", "thin", "PFF"), ("duo-small", "covers", "PPF"),
                                  ("duo-small", "line over", "PPF")):
            with self.subTest(f"{part} {wrong}"):
                self.assertEqual(self.outcome(part, wrong), seen, self.said)


if __name__ == "__main__":
    unittest.main()
