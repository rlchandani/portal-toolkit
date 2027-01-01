# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_listen.py: no device. What Android says, and a model of a room that closes its microphone or does not."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import listen               # noqa: E402
from device import PACKAGE  # noqa: E402
from results import Results # noqa: E402


class Android(unittest.TestCase):
    def test_who_records(self):
        self.assertTrue(listen.recording("RECORD_AUDIO: allow; time=+3s102ms ago (running)"))
        self.assertFalse(listen.recording("RECORD_AUDIO: allow; time=+3s102ms ago; duration=+9s"))
        dump = ("x\nRecordActivityMonitor dump time: 1:00\n  session:9 -- source client=MIC, dev=MIC -- uid:10116\n"
                "RecordActivityMonitor recording activity received by AudioService events log\n  rec start source client=CAMCORDER\n")
        self.assertEqual(listen.recorders(dump), ["MIC"])
        self.assertEqual(listen.recorders("nothing here"), [])

    def test_windows_on_top(self):
        def window(number, kind, surface="true"):
            return f"  Window #{number} Window{{a u0 x}}:\n    package={PACKAGE}\n    mAttrs={{ty={kind}}}\n    mHasSurface={surface}\n"
        self.assertEqual(listen.overlays(window(0, "ACCESSIBILITY_OVERLAY") + window(1, "BASE_APPLICATION")), 1)
        self.assertEqual(listen.overlays(window(0, "ACCESSIBILITY_OVERLAY", "false")), 0)
        self.assertEqual(listen.overlays(window(0, "2032") + window(1, "2032") + window(2, "2038")), 2)
        self.assertEqual(listen.own_windows(window(0, "2032")), [("x", "2032", True)])


class Model(listen.ListenTest):
    """Seconds until the microphone closes after each way of leaving, from `delays`."""
    def __init__(self, results, out, **delays):
        app = mock.Mock(pause=self.pass_time)
        app.photo.return_value = "x.png"
        room = mock.Mock(app=app)
        room.name = "Kit room"
        super().__init__(room, room, results, out)
        self.delays, self.now, self.open, self.closing, self.line = delays, 0.0, False, None, mock.Mock()
        self.line.path.unlink = lambda missing_ok: None

    def pass_time(self, seconds):
        self.now += seconds

    def clock(self):
        self.now += 0.1
        if self.closing is not None and self.now >= self.closing:
            self.open = False
        return self.now

    def hear(self):
        pass

    def quiet(self):
        self.open, self.closing = False, None

    def listens(self):
        self.open = True

    def microphone(self, _):
        return self.open

    def windows(self, _):
        return int(self.open and "no_banner" not in self.delays)

    def told(self, _):
        return "-"

    def line_dead(self, dead):
        self.dead, self.cuts = dead, self.cuts + dead
        if dead and self.delays.get("gap") == "ends":
            self.open = False

    dead, cuts = False, 0        # the first cut is the one of line-cut-and-left

    def arrives(self, seconds=3.0):
        self.now += seconds
        if self.delays.get("gap") == "blind":
            return 9000.0
        return 9000.0 if self.open and not self.dead and not (self.delays.get("gap") == "mute" and self.cuts > 1) else 100.0

    def goes(self, way):
        self.closing = self.now + self.delays.get(way, 1.0)

    def home_key(self):
        self.goes("cut" if self.dead else "home")

    def other_tool(self):
        self.goes("tool")

    def frame(self):
        self.goes("frame")


def outcome(**delays):
    with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
        results = Results(list(listen.NAMES["duo-listen"]), Path(folder), lambda _: "x.png")
        test = Model(results, Path(folder), **delays)
        test.helper = lambda _: None
        test.run("duo-listen")
        return [word for word, _ in results.found.values()]


class Flow(unittest.TestCase):
    def test_all(self):
        self.assertEqual(outcome(cut=78.0), ["PASS"] * 6)
        self.assertEqual(outcome(tool=1e9), ["PASS", "PASS", "FAIL", "PASS", "PASS", "PASS"])
        self.assertEqual(outcome(home=12.0)[1], "FAIL")
        self.assertEqual(outcome(cut=95.0)[4], "FAIL")
        self.assertEqual(outcome(no_banner=1)[0], "FAIL")
        self.assertEqual(outcome(gap="ends")[5], "FAIL")
        self.assertEqual(outcome(gap="mute")[5], "FAIL")        # the microphone is open, and nothing arrives
        self.assertEqual(outcome(gap="blind")[5], "NOT RUN")


if __name__ == "__main__":
    unittest.main()
