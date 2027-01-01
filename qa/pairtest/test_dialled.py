# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_dialled.py: no device."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import dialled              # noqa: E402
from results import Fault, Results # noqa: E402
from screen import Box, Screen # noqa: E402


def page(title, *buttons, at=(0, 220, 440)) -> Screen:
    return Screen(f'<hierarchy><node text="{title}" class="x" clickable="false" enabled="true" bounds="[0,0][700,90]"/>' + "".join(
        f'<node text="{b}" class="x" clickable="true" enabled="true" bounds="[{x},200][{x + 200},300]"/>' for b, x in zip(buttons, at)) + "</hierarchy>")


class Model(dialled.DialledTest):
    def __init__(self, results, out, wrong):
        self.wrong, self.now, self.state, self.ended, self.at, self.there = wrong, 0.0, "", "", 0.0, True
        a, b = mock.Mock(), mock.Mock()
        a.name, b.name = "Kit room", "Kit den"
        for room in (a, b):
            room.app.pause = self.passes
            room.app.photo.return_value = "x.png"
            room.app.size, room.app.scale, room.app.display = "plus", 1.0, Box(0, 0, 800, 800)
            room.phase.side_effect = lambda: self.look() and self.state
        a.app.press.side_effect = lambda label: self.over("taken") if label == "Cancel" else self.begins()
        b.app.press.side_effect = lambda label: {"Decline": lambda: self.over("declined"), "Answer": lambda: setattr(self, "state", "LIVE"),
                                                 "End call": lambda: self.over("ended")}[label]()
        b.app.stop.side_effect = lambda: setattr(self, "there", False)
        b.app.home.side_effect = lambda: setattr(self, "there", True)
        a.app.look.side_effect = self.look
        a.app.wait.side_effect = self.waits
        self.runs = True                # a launcher that was stopped answers nothing until it is started again
        a.app.stop.side_effect = lambda: setattr(self, "runs", False)
        a.app.home.side_effect = lambda *_: setattr(self, "runs", True)
        for room in (a, b):
            room.end_call.side_effect = self.hear
        a.app.set_size.side_effect = lambda size, scale: (setattr(a.app, "size", size), setattr(a.app, "scale", scale))
        super().__init__(a, b, results, out)
        self.line = mock.Mock()

    def passes(self, seconds):
        self.now += seconds

    def clock(self):
        self.now += 0.2
        return self.now

    def begins(self):
        self.at, self.state, self.ended = self.now, "RINGING" if self.there else "DIALING", ""

    def over(self, how):
        if how == "taken" and self.wrong == "rings on":
            return
        self.state, self.ended, self.at = "", how, self.now

    def look(self):
        if self.state == "RINGING" and self.now - self.at > (20 if self.wrong == "short" else 45):
            self.over("silent")
        if self.state == "DIALING" and self.now - self.at > 4:
            self.over("off")
        label = "Message" if self.a.app.size == "upright" else "Leave a message"
        if self.ended == "declined":
            return page("Kit den can’t talk right now", "Try again", label, "Close", "Closing in 5 s", at=(0, 150, 440, 600) if self.wrong == "overlap" and self.a.app.scale == 1.3 else (0, 220, 440, 600))
        if self.ended == "silent":
            return page("Kit den didn’t answer", "Try again", label, "Close")
        if self.ended == "off" and not (self.wrong == "closes" and self.now - self.at > 8):
            return page("Their Portal is offline", "Try again", *(["Closing in 5 s"] if self.wrong == "counts" else []))
        return page("Call with Kit den ended") if self.ended == "ended" else page("Home")

    def waits(self, what, wanted, seconds, fault=False):
        end = self.now + seconds
        while self.now < end:
            if found := wanted(self.look()):
                return found
            self.now += 0.5
        raise Fault(what)

    def quiet(self):
        self.runs, self.state, self.ended = True, "", ""

    def hear(self):
        if not self.runs:
            raise ConnectionError("nobody answers")

    def microphone(self, room):
        return self.wrong == "records" and room is self.b


class Dialled(unittest.TestCase):
    def outcome(self, wrong=""):
        names = list(dialled.NAMES["duo-dialled"])
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(names, Path(folder), lambda _: "x.png")
            Model(results, Path(folder), wrong).run("duo-dialled")
            self.said = results.found
            return "".join(results.found[name][0][0] for name in names)

    def test_all(self):
        for wrong, seen in (("", "PPPPPPPPP"), ("overlap", "PPFPFPPPP"), ("short", "PPPPPFPPP"), ("closes", "PPPPPPFPP"), ("counts", "PPPPPPFPP"), ("rings on", "PPPPPPPFP"),
                            ("records", "FFFFFFPFF")):
            with self.subTest(wrong):
                self.assertEqual(self.outcome(wrong), seen, self.said)


if __name__ == "__main__":
    unittest.main()
