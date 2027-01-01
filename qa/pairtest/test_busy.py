# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_busy.py: no device."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import busy                 # noqa: E402
from results import Results # noqa: E402

LOG = """  playback activity as reported through PlayerBase
01-01 11:00:01:100 new player piid:7 uid/pid:10116/3947 type:android.media.MediaPlayer attr:AudioAttributes: usage=USAGE_ALARM
01-01 11:00:01:200 player piid:7 state:started
01-01 11:00:02:100 new player piid:15 uid/pid:10116/3947 type:android.media.MediaPlayer attr:AudioAttributes: usage=USAGE_ALARM
01-01 11:00:02:200 player piid:15 state:started
01-01 11:00:03:100 new player piid:23 uid/pid:10050/4001 type:android.media.AudioTrack attr:AudioAttributes: usage=USAGE_ALARM
01-01 11:00:03:200 player piid:23 state:started
01-01 11:00:03:300 new player piid:31 uid/pid:10116/3947 type:android.media.MediaPlayer attr:AudioAttributes: usage=USAGE_ALARM
"""


class Players(unittest.TestCase):
    def test_started(self):
        self.assertEqual(busy.started(LOG, 7), [(15, 10116, "MediaPlayer"), (23, 10050, "AudioTrack")])
        self.assertEqual(busy.started("nothing"), [])


class Model(busy.BusyTest):
    def __init__(self, results, out, wrong):
        app = mock.Mock(pause=self.passes)
        app.photo.return_value = "x.png"
        app.builds = out
        app.look.side_effect = lambda: mock.Mock(texts=["Kit den", "Kit den has your request" if wrong == "asked" else "Kit den can’t be listened to now"])
        room = mock.Mock(app=app)
        room.name = "Kit den"
        room.phase.side_effect = lambda: self.page
        super().__init__(room, room, results, out)
        self.wrong, self.now, self.page, self.line, self.open, self.soon = wrong, 0.0, "", mock.Mock(), False, False
        room.ring.side_effect = lambda _: setattr(self, "page", "RINGING")

    def passes(self, seconds):
        self.now += seconds

    def clock(self):
        self.now += 0.5
        return self.now

    def tells(self, kind, _):
        if kind == "call_ring":
            self.page = "RINGING"

    def asks(self, seconds=6.0):
        if self.wrong == "deaf":
            return []
        return ["busy"] if self.page and self.wrong != "asked" else ["seen"]

    def shown(self):
        return ["Kit attic wants to listen in"] if not self.page or self.wrong == "asked" else ["Kit room"]

    def calls_everyone(self):
        return self.wrong != "no card", 2 if self.page and self.wrong == "twice" else 1, 0 if self.page and self.wrong != "speaks" else 1, []

    def row(self, *_):
        return "box"

    def fresh(self):
        self.page, self.open = "", False

    quiet = fresh

    def hear(self):
        pass

    def helper(self, _):
        pass

    def b_id(self):
        return "b"

    def answered(self, *_):
        self.page = "LIVE"

    def listens(self):
        self.open, self.since = True, self.now

    since = 0.0

    def microphone(self, _):
        return self.open and not (self.wrong == "ends" and self.now - self.since > 30)

    def untouched(self, soon):
        self.soon, self.since = soon, self.now

    def awake(self):
        return self.wrong == "never dark" or not self.soon or self.now - self.since < busy.TIMEOUT or self.open and self.wrong != "dark"


class Busy(unittest.TestCase):
    def outcome(self, part, wrong=""):
        names = list(busy.NAMES[part])
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(names, Path(folder), lambda _: "x.png")
            Model(results, Path(folder), wrong).run(part)
            return "".join(results.found[name][0][0] for name in names)

    def test_all(self):
        for part, wrong, seen in (("duo-ask", "", "PPPP"), ("duo-ask", "asked", "PFFF"), ("duo-ask", "deaf", "NNNN"),
                                  ("duo-announce", "", "PP"), ("duo-announce", "speaks", "PF"), ("duo-announce", "twice", "PF"), ("duo-announce", "no card", "NN"),
                                  ("duo-timeout", "", "PP"), ("duo-timeout", "dark", "PF"), ("duo-timeout", "ends", "PF"), ("duo-timeout", "never dark", "NN")):
            with self.subTest(f"{part} {wrong}"):
                self.assertEqual(self.outcome(part, wrong), seen)


if __name__ == "__main__":
    unittest.main()
