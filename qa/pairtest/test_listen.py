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
from results import Fault, Results      # noqa: E402
from screen import Box       # noqa: E402


class Android(unittest.TestCase):
    def test_who_records(self):
        self.assertTrue(listen.recording("RECORD_AUDIO: allow; time=+3s102ms ago (running)"))
        self.assertFalse(listen.recording("RECORD_AUDIO: allow; time=+30s102ms ago; duration=+9s"))
        self.assertTrue(listen.recording("RECORD_AUDIO: allow; time=+1m2s163ms ago; duration=+1m2s162ms"))
        self.assertTrue(listen.recording("RECORD_AUDIO: allow; time=+2m6s861ms ago; duration=+2m6s860ms"))
        self.assertFalse(listen.recording("RECORD_AUDIO: allow; time=+1m2s163ms ago; duration=+2s163ms"))
        self.assertFalse(listen.recording("No operations.\nDefault mode: allow"))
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


def button(width, word):
    """A raw picture of 200 x 80: a dark banner, on it a white button from x = 20, in its middle dark letters this wide."""
    white, dark = b"\xff\xff\xff\xff", b"\x18\x2c\x39\xff"
    first = 20 + (width - word) // 2
    row = b"".join(white if 20 <= x < 20 + width and not first <= x < first + word else dark for x in range(200))
    return (200).to_bytes(4, "little") + (80).to_bytes(4, "little") + bytes(8) + row * 80, Box(20, 10, 20 + width, 70)


class Word(unittest.TestCase):
    def test_width_of_the_word(self):
        screen = Box(0, 0, 200, 80)
        for width, word, seen in ((120, 50, 50), (120, 0, 0), (21, 0, 0), (18, 0, 0)):
            self.assertEqual(listen.ink(*button(width, word), screen, 10), seen)


class Covers(unittest.TestCase):
    def test_covers(self):
        def window(size, kind="2032", surface="true"):
            return f"  Window #1 Window{{a u0 {PACKAGE}}}:\n    mAttrs={{(0,0)({size}) ty={kind} fmt=TRANSLUCENT}}\n    mHasSurface={surface}\n"
        self.assertTrue(listen.covers(window("fillxfill")))
        self.assertFalse(listen.covers(window("wrapxwrap")))                            # a banner
        self.assertFalse(listen.covers(window("fillxfill", "BASE_APPLICATION")))        # a page
        self.assertFalse(listen.covers(window("fillxfill", surface="false")))


class Model(listen.ListenTest):
    """Seconds until the microphone closes after each way of leaving, from `delays`."""
    def __init__(self, results, out, **delays):
        app = mock.Mock(pause=self.pass_time)
        app.photo.return_value = "x.png"
        app.look.return_value = mock.Mock(package="android" if "chooser" in delays else PACKAGE, texts=["Home"])
        app.look.return_value.has.return_value = False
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

    def home_button(self):
        self.goes("cut" if self.dead else "home")

    def stop_button(self):
        return None if "no_button" in self.delays else button(self.delays.get("width", 120), self.delays.get("word", 50))[1]

    def other_tool(self):
        self.goes("tool")

    def frame(self):
        self.goes("frame")


class Stop(unittest.TestCase):
    def outcome(self, part="duo-stop", **delays):
        """The tap closes the microphone after `stop` seconds; the listener's own page follows if `told`."""
        names = list(listen.NAMES[part])
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(names, Path(folder), lambda _: "x.png")
            test = Model(results, Path(folder), **delays)
            app = test.b.app
            app.size, app.scale, app.display = "plus", 1.0, Box(0, 0, 200, 80)

            def set_size(size, scale):
                app.size, app.scale = size, scale
            app.set_size.side_effect = set_size
            app.device.binary.return_value = button(delays.get("width", 120), delays.get("word", 50))[0]
            app.device.shell.side_effect = lambda command, **_: test.goes("stop") if command.startswith("input tap") else ""
            app.look.return_value.texts = ["Kit room stopped sharing"]
            if not delays.get("told", True):
                app.wait.side_effect = Fault("did not come")
            test.helper = lambda _: None
            test.run(part)
            return [results.found[name][0] for name in names]

    def test_all(self):
        self.assertEqual(self.outcome(), ["PASS"] * 3)
        self.assertEqual(self.outcome(width=21, word=0), ["PASS", "FAIL", "PASS"])      # a strip that still works
        self.assertEqual(self.outcome(width=60, word=20), ["PASS", "FAIL", "PASS"])
        self.assertEqual(self.outcome(no_button=1), ["PASS", "FAIL", "FAIL"])
        self.assertEqual(self.outcome(stop=1e9), ["PASS", "PASS", "FAIL"])
        self.assertEqual(self.outcome(told=False), ["PASS", "PASS", "FAIL"])

    def test_sizes(self):
        self.assertEqual(len(listen.LONG), 40)
        self.assertEqual(self.outcome("duo-stop-sizes"), ["PASS"] * 15)
        self.assertEqual(self.outcome("duo-stop-sizes", width=21, word=0), ["PASS"] + ["FAIL"] * 14)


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
        self.assertEqual(outcome(home=1e9, chooser=1)[1], "NOT RUN")       # it never left
        self.assertEqual(outcome(cut=95.0)[4], "FAIL")
        self.assertEqual(outcome(no_banner=1)[0], "FAIL")
        self.assertEqual(outcome(gap="ends")[5], "FAIL")
        self.assertEqual(outcome(gap="mute")[5], "FAIL")        # the microphone is open, and nothing arrives
        self.assertEqual(outcome(gap="blind")[5], "NOT RUN")


if __name__ == "__main__":
    unittest.main()
