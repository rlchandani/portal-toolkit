# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_alarm.py: no device."""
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

import alarm                # noqa: E402
from results import Results # noqa: E402

LOG = """         1000.100  1937  1957 I PowerManagerService: Waking up from Asleep (uid=1000, reason=WAKE_REASON_APPLICATION)
         1059.500  1937  1957 I PowerManagerService: Going to sleep due to power_button (uid 1000)...
         1060.300  1937  1957 I PowerManagerService: Waking up from Asleep (uid=10116, reason=WAKE_REASON_APPLICATION)
"""


class Moment(unittest.TestCase):
    def test_slept(self):
        gap = alarm.slept(LOG, 1060.0)
        self.assertEqual(tuple(round(s, 1) for s in gap), (0.5, 0.8))
        self.assertTrue(alarm.met(gap))
        self.assertFalse(alarm.met(alarm.slept(LOG, 1120.0)))
        self.assertFalse(alarm.met(alarm.slept(LOG, 1059.0)))           # after the alarm
        self.assertFalse(alarm.met(alarm.slept(LOG.rpartition("         1060")[0], 1060.0)))      # never lit again

    def test_late(self):
        def log(done, ms, paused, stopped=None):
            lines = [f"   {paused:.3f}  1  1 I am_on_paused_called: [0,com.immortal.launcher.CallActivity,performPause]",
                     f"   {done:.3f}  1  1 I power_screen_broadcast_done: [0,{ms},1]",
                     f"   {done + 0.1:.3f}  1  1 I power_screen_broadcast_done: [1,20,1]"]
            if stopped:
                lines.append(f"   {stopped:.3f}  1  1 I am_on_stop_called: [0,com.immortal.launcher.CallActivity,LIFECYCLER_STOP_ACTIVITY]")
            return "\n".join(lines)
        self.assertEqual(alarm.late(log(1061.0, 200, 1060.5, 1062.0), 1060.0), "surely")
        self.assertEqual(alarm.late(log(1061.0, 200, 1060.5), 1060.0), "surely")            # the page is never stopped
        self.assertEqual(alarm.late(log(1061.0, 900, 1060.5, 1062.0), 1060.0), "possible")
        self.assertEqual(alarm.late(log(1060.2, 100, 1060.5, 1062.0), 1060.0), "no")        # before the page was paused
        self.assertEqual(alarm.late(log(1063.0, 100, 1060.5, 1062.0), 1060.0), "no")        # after it was stopped
        self.assertEqual(alarm.late("", 1060.0), "no")


class Model(alarm.AlarmTest):
    def __init__(self, results, out, wrong):
        app = mock.Mock(pause=self.passes)
        app.photo.return_value = "x.png"
        app.now.side_effect = lambda: (round(self.now * 1000), 0)
        app.device.shell.side_effect = self.shell
        room = mock.Mock(app=app)
        room.name = "Kit den"
        room.phase.side_effect = lambda: self.mode
        room.calling.return_value = {"ended": {"peer": "Kit room", "reason": "HUNG_UP"}}
        super().__init__(room, room, results, out)
        self.wrong, self.now, self.mode, self.open, self.line, self.log, self.tries = wrong, 0.0, "", False, mock.Mock(), "", 0

    def passes(self, seconds):
        self.now += seconds

    def clock(self):
        self.now += 0.5
        return self.now

    def called(self):
        self.tries += 1
        if self.wrong == "no calls" and self.tries > 1:
            raise alarm.Unproven("no call")
        self.due, self.mode, self.open = self.now + 30, "LIVE", True
        return round(self.due * 1000)

    def shell(self, command, **_):
        if command.startswith("while"):
            self.now = self.due
            took = 3.4 if self.wrong == "slow" else 1.8                 # until the key is pressed
            gap = alarm.EARLY - float(re.search(r"done; sleep ([\d.]+)", command)[1]) - took
            gap = 3.0 if self.wrong == "misses" or self.wrong == "misses some" and self.tries % 3 == 0 else gap
            self.log = f" {self.due - gap:.3f}  1 1 I PowerManagerService: Going to sleep due to power_button\n {self.due + 0.3:.3f}  1 1 I PowerManagerService: Waking up from Asleep\n"
            if not (self.wrong == "goes on" and self.tries == 5):
                self.mode, self.open = "", self.wrong == "records"
        return self.log

    def microphone(self, _):
        return self.open

    def shown(self):
        if self.wrong == "hangs up":
            self.mode = ""
        return ["Kit alarm", "Snooze 9 minutes"] if self.wrong != "silent" else ["Home", "Kit alarm"]

    def helper(self, _):
        pass

    def hear(self):
        pass


class Alarm(unittest.TestCase):
    def outcome(self, wrong=""):
        names = list(alarm.NAMES["duo-alarm"])
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(names, Path(folder), lambda _: "x.png")
            Model(results, Path(folder), wrong).run("duo-alarm")
            self.said = results.found
            return "".join(results.found[name][0][0] for name in names)

    def test_all(self):
        for wrong, seen in (("", "PP"), ("goes on", "PF"), ("records", "PF"), ("misses", "PN"), ("misses some", "PP"), ("hangs up", "FP"), ("silent", "NP"), ("no calls", "PN"), ("slow", "PP")):
            with self.subTest(wrong):
                self.assertEqual(self.outcome(wrong), seen, self.said)


if __name__ == "__main__":
    unittest.main()
