# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_duo.py: no device. Two Portals of a few lines, and a clock of their own."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import device               # noqa: E402
import duo                  # noqa: E402
from results import Results # noqa: E402


class House:
    """What the two share: the time, one call, and what goes over the line."""
    def __init__(self, *wrong):
        self.wrong, self.now, self.caller, self.phase, self.ended, self.flows, self.since = wrong, 0.0, None, "", {}, False, 0.0

    def clock(self):
        self.now += 0.01
        return self.now

    def pause(self, seconds):
        self.now += seconds
        if self.phase == "CONNECTING":
            self.phase, self.flows, self.since = "LIVE", True, self.now
        if "drops" in self.wrong and self.phase == "LIVE" and self.now - self.since > 15:
            self.phase, self.flows = "", False


class Model:
    def __init__(self, house, name, wifi):
        self.house, self.name, self.wifi = house, name, wifi
        self.app = mock.Mock(pause=house.pause)
        self.app.photo.return_value = "x.png"

    def tell(self, action):
        h = self.house
        if action == "hangup":
            h.phase = h.phase if "never-ends" in h.wrong else ""
            h.flows = "keeps-sending" in h.wrong
            h.ended = {} if "never-ends" in h.wrong else {"reason": "HUNG_UP"}

    def knows(self, _):
        return {} if "deaf" in self.house.wrong else {"id": "x", "presence": "AVAILABLE"}

    def calling(self):
        return {"rooms": [], "ended": self.house.ended} if self.house.ended else {"rooms": []}

    def phase(self):
        h = self.house
        if h.phase == "RINGING" and h.caller is self:
            return "DIALING"
        return h.phase

    def ring(self, _, video=False):
        h = self.house
        h.caller, h.ended, h.phase = self, {}, "" if "no-ring" in h.wrong else "RINGING"

    def accept(self):
        self.house.phase = "RINGING-FOREVER" if "no-connection" in self.house.wrong else "CONNECTING"

    def end_call(self):
        self.house.phase, self.house.ended, self.house.flows = "", {}, False


def outcome(*wrong):
    house = House(*wrong)
    a, b = Model(house, "Kit room", "10.0.3.16"), Model(house, "Kit den", "10.0.4.16")
    with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
        results = Results(list(duo.NAMES["duo-call"]), Path(folder), lambda _: "x.png")
        test = duo.DuoTest(a, b, results, Path(folder))
        test.clock = test.wall = house.clock
        test.line = mock.Mock()
        test.line.media.side_effect = lambda _, wifi: [1] * (250 if house.flows and not ("one-way" in wrong and wifi == b.wifi) else 0)
        test.run("duo-call")
        return {name.partition("/")[2]: word for name, (word, _) in results.found.items()}


class Flow(unittest.TestCase):
    def test_all(self):
        self.assertEqual(set(outcome().values()), {"PASS"})
        for wrong, name in (("no-ring", "connected"), ("no-connection", "connected"), ("drops", "connected"), ("one-way", "sound"),
                            ("never-ends", "ended-there"), ("keeps-sending", "ended-there"), ("no-connection", "called-back")):
            with self.subTest(wrong):
                self.assertEqual(outcome(wrong)[name], "FAIL")
        self.assertEqual(set(outcome("deaf").values()), {"NOT RUN"})      # the line is the kit's, not the launcher's


class Root(unittest.TestCase):
    def rooted(self, silent):
        """Every word to adb, with this many waits that get no answer."""
        said, left = [], [silent]

        def run(*words, **_):
            said.append(words[0])
            if words[0] == "wait-for-device" and left[0]:
                left[0] -= 1
                raise device.Unproven("no answer")
            return "0"

        one = device.Device(["adb"])
        with mock.patch.object(one, "run", run), mock.patch.object(device.time, "sleep"):
            try:
                one.rooted()
            except device.Unproven:
                said.append("gave up")
        return said

    def test_connects_again_when_the_restart_left_it_offline(self):
        self.assertNotIn("reconnect", self.rooted(0))
        self.assertEqual(self.rooted(1), ["root", "wait-for-device", "reconnect", "wait-for-device", "shell"])
        self.assertEqual(self.rooted(3)[-1], "gave up")


if __name__ == "__main__":
    unittest.main()
