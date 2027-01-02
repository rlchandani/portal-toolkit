# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_power.py: no device."""
import contextlib
import io
import re
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import power                # noqa: E402
from results import Results, Unproven # noqa: E402

STOP = "  {:.3f}  1  1 I am_on_stop_called: [0,com.immortal.launcher.HomeActivity,STOP_ACTIVITY_ITEM]\n"


class Words(unittest.TestCase):
    def test_opened_ago(self):
        self.assertAlmostEqual(power.opened_ago("RECORD_AUDIO: allow; time=+3m14s580ms ago; duration=+14s580ms"), 194.58)
        self.assertAlmostEqual(power.opened_ago("RECORD_AUDIO: allow; time=+1h0m2s5ms ago"), 3602.005)
        with self.assertRaises(Unproven):
            power.opened_ago("No operations.")

    def test_stopped(self):
        self.assertTrue(power.stopped(STOP.format(1000.4), 1000, 1005))
        self.assertFalse(power.stopped(STOP.format(999.4) + STOP.format(1006), 1000, 1005))


class Timers(unittest.TestCase):
    def test_ends_in_both_rooms(self):
        """The one that rings in the listening room has to go too: its card lies over the page."""
        for deaf, seen in ((None, None), ("10.1", "Kit den"), ("10.2", "Kit room")):
            a, b = mock.Mock(line="10.2"), mock.Mock(line="10.1", key="ab" * 32)
            a.name, b.name, b.app.now.return_value = "Kit room", "Kit den", (1000, 0)
            states = {"10.1": "ring", "10.2": "ring"}
            a.has.side_effect, b.has.side_effect = (lambda _, at=at: {"timers": [{"id": "t1", "state": states[at]}]} for at in ("10.2", "10.1"))
            test = power.PowerTest(a, b, mock.Mock(), Path("/nowhere"))
            test.ringing, now = ["t1"], [0.0]
            test.clock = lambda: now.append(now[-1] + 1) or now[-1]
            with mock.patch.object(power.socket, "socket") as line:
                line.return_value.__enter__.return_value.sendto.side_effect = lambda _, to: states.update({to[0]: "done"} if to[0] != deaf else {})
                if seen:
                    with self.assertRaisesRegex(Unproven, seen):
                        test.no_timers()
                else:
                    test.no_timers()
                    self.assertEqual(test.ringing, [])


class Model(power.PowerTest):
    def __init__(self, results, out, wrong):
        self.wrong, self.now, self.open, self.said, self.events, self.due, self.opened, self.lost_at, self.tries = wrong, 1000.0, False, "", "", None, 0.0, 0.0, 0
        a, b = mock.Mock(), mock.Mock()
        a.name, b.name = "Kit room", "Kit den"
        for room in (a, b):
            room.app.pause = self.passes
            room.app.photo.return_value = "x.png"
        b.app.device.shell.side_effect = self.shell
        b.app.now.side_effect = lambda: (int(self.now) * 1000, 0)
        a.app.look.side_effect = lambda: mock.Mock(texts=[self.said])
        super().__init__(a, b, results, out)
        self.line = mock.Mock()

    def passes(self, seconds):
        self.now += seconds

    def clock(self):
        self.now += 0.01
        return self.now

    def helper(self, _):
        pass

    def hear(self):
        pass

    def broadcasts(self):
        self.open, self.said, self.events, self.due, self.rate, self.opened, self.lost_at = True, "Listening to 10.0.4.16", "", None, 33000.0, self.now, 0.0

    def records(self):
        self.open, self.said, self.events, self.due, self.opened = True, "", "", None, self.now

    def no_timers(self):
        self.card = False

    card = False

    def words(self):
        """The card of a timer that still rings lies over the page."""
        return [] if self.card and self.wrong != "sees through" and self.now - self.due > 12 else super().words()

    def started(self):
        self.tries, self.card = self.tries + 1, True
        self.due = self.now + power.TIMER

    def microphone(self, _):
        self.now += 0.05
        if self.wrong == "opens again" and self.lost_at and self.now - self.lost_at > 100:
            return True
        return self.open

    def arrives(self, _=3.0):
        self.now += 3
        return 33000.0 if self.open and self.said.startswith("Listening") or self.wrong == "sound goes on" else 200.0

    def shell(self, command, **_):
        if command == "getevent -p":
            return 'add device 1: /dev/input/event3\n  name:     "Lid"\nadd device 2: /dev/input/event7\n  name:     "Power Button"\n  events:\n'
        if command.startswith("sleep"):
            assert "sendevent /dev/input/event7 1 116 1;" in command, command
            self.now += float(re.search(r"sleep ([\d.]+)", command)[1]) + (0.2 if self.wrong != "slow" else 1.3)
            self.events = f"  {self.now:.3f}  1  1 I PowerManagerService: Going to sleep due to power_button (uid 1000)\n"
            lit = self.due is not None
            if lit and self.due > self.now:
                self.events += f"  {self.due:.3f}  1  1 I PowerManagerService: Waking up from Asleep\n"
            if self.wrong == "always stopped" or not lit:
                self.events += STOP.format(self.now + 0.2)
            if not (self.wrong == "known fault" and lit):
                self.open, self.lost_at = False, self.now
                self.said = "" if self.wrong == "silent" else "Connection lost, reconnecting…"
        if "appops" in command:
            ago = 20 if self.wrong == "for a moment" else self.now - self.opened
            return f"RECORD_AUDIO: allow; time=+{int(ago)}s0ms ago; duration=+5s0ms"
        return self.events


class Power(unittest.TestCase):
    def outcome(self, wrong=""):
        names = list(power.NAMES["duo-power"])
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(names, Path(folder), lambda _: "x.png")
            Model(results, Path(folder), wrong).run("duo-power")
            self.said = results.found
            return "".join(results.found[name][0][0] for name in names)

    def test_all(self):
        for wrong, seen in (("", "PPPPPP"), ("slow", "PPPPPP"), ("known fault", "PPPFPF"), ("sound goes on", "PFNFPP"), ("silent", "PFNFPP"),
                            ("opens again", "PPFFPP"), ("for a moment", "PPFFPP"), ("always stopped", "PPPNPN")):
            with self.subTest(wrong):
                self.assertEqual(self.outcome(wrong), seen, self.said)


if __name__ == "__main__":
    unittest.main()
