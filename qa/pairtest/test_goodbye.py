# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_goodbye.py: no device."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import goodbye              # noqa: E402
from results import Results, Unproven # noqa: E402

TABLE = """Chain OUTPUT (policy ACCEPT 0 packets, 0 bytes)
    pkts      bytes target     prot opt in     out     source               destination
{:8}      420            tcp  --  *      *       0.0.0.0/0            0.0.0.0/0            tcp dpt:8724 flags:0x17/0x02
     900    54000 ACCEPT     all  --  *      *       0.0.0.0/0            10.0.4.16            owner UID match 10116
"""


class Model(goodbye.GoodbyeTest):
    def __init__(self, results, out, wrong):
        self.wrong, self.now, self.open, self.said, self.count, self.trying = wrong, 0.0, False, "", 3, False
        a, b = mock.Mock(), mock.Mock()
        a.name, b.name, b.wifi = "Kit room", "Kit den", "10.0.4.16"
        for room in (a, b):
            room.app.pause = self.passes
            room.app.photo.return_value = "x.png"
        a.app.device.shell.side_effect = lambda command, **_: TABLE.format(self.count) if "-L OUTPUT" in command else ""
        a.app.look.side_effect = lambda: mock.Mock(texts=[self.said], has=lambda _: self.trying)
        a.app.tap.side_effect = lambda *_: self.connects()
        b.app.press.side_effect = lambda label: self.over(label)
        b.app.device.shell.side_effect = lambda command, **_: (
            f"RECORD_AUDIO: allow; time=+{int((self.now - self.shut) * 1000) + 9000}ms ago; duration=+9000ms" if "appops" in command else "")
        super().__init__(a, b, results, out)
        self.line = mock.Mock()

    def passes(self, seconds):
        self.now += seconds
        if self.trying and self.wrong != "says it only":
            self.count += 1

    def clock(self):
        self.now += 0.1
        return self.now

    def helper(self, *_):
        pass

    hear = tool = helper

    def connects(self):
        if self.wrong != "never again":
            self.count, self.open, self.said, self.trying = self.count + 1, True, "Listening to 10.0.4.16", False

    def broadcasts(self):
        self.count, self.open, self.said, self.trying = self.count + 1, True, "Listening to 10.0.4.16", False

    def press_key(self, _=0.0):
        self.over("key")

    def over(self, how):
        if how == "Start broadcasting":
            return
        self.open = self.wrong == "stays open"
        self.shut = self.now + (7 if self.wrong == "late" else 0.5)
        quiet = how != "Stop broadcasting" and self.wrong in ("known fault", "says it only")
        self.trying = quiet or self.wrong == "comes back"
        self.said = "Connection lost, reconnecting…" if quiet else "The other room ended its broadcast. You are no longer listening."

    shut = 0.0

    def microphone(self, _):
        return self.open or self.now < self.shut

    def arrives(self, _=3.0):
        return 33000.0 if self.open else 0.0


class Goodbye(unittest.TestCase):
    def test_tries(self):
        self.assertEqual(goodbye.tries(TABLE.format(7)), 7)
        with self.assertRaises(Unproven):
            goodbye.tries("Chain OUTPUT")

    def test_ended_ago(self):
        self.assertAlmostEqual(goodbye.ended_ago("RECORD_AUDIO: allow; time=+31s200ms ago; duration=+14s100ms"), 17.1)
        with self.assertRaises(Unproven):
            goodbye.ended_ago("No operations.")

    def outcome(self, wrong=""):
        names = list(goodbye.NAMES["duo-goodbye"])
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(names, Path(folder), lambda _: "x.png")
            Model(results, Path(folder), wrong).run("duo-goodbye")
            self.said = results.found
            return "".join(results.found[name][0][0] for name in names)

    def test_all(self):
        for wrong, seen in (("", "PPP"), ("known fault", "PFF"), ("says it only", "PFF"), ("comes back", "FFF"), ("stays open", "FFF"), ("late", "FFF"), ("never again", "FFF")):
            with self.subTest(wrong):
                self.assertEqual(self.outcome(wrong), seen, self.said)


if __name__ == "__main__":
    unittest.main()
