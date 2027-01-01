# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_mute.py: no device and no sound server."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import mute                 # noqa: E402
from results import Results # noqa: E402

OPENING, THERE = "  {:.3f}  1  1 I HearthpaneCallMedia: camera 0 opening\n", "  {:.3f}  1  1 I HearthpaneCallMedia: camera first frame\n"
MARK = "  {:.3f}  1  1 I KitMute : x\n"


class Parts(unittest.TestCase):
    def test_speech(self):
        steps = mute.speech()
        self.assertEqual({len(step) for step in steps}, {int(mute.RATE * mute.STEP) * 2})
        loud = [mute.loudness(step) >= mute.LOUD for step in steps]
        self.assertTrue(0.5 < sum(loud) / len(loud) < 0.95)             # syllables and gaps
        self.assertEqual(mute.loudness(bytes(640)), 0)

    def test_within(self):
        camera = OPENING.format(10) + THERE.format(10.8)
        for marks, seen in (((10.1, 10.2), True), ((9.9, 10.1), True), ((10.7, 10.9), True), ((10.9, 11.0), False), ((9.0, 9.5), False)):
            self.assertEqual(mute.within(camera + "".join(MARK.format(at) for at in marks)), seen, marks)
        self.assertFalse(mute.within(OPENING.format(10) + MARK.format(10.1) + MARK.format(10.2)))       # it never came
        self.assertFalse(mute.within(camera))


    def test_closing(self):
        done = "  {:.3f}  1  1 I org.webrtc.Logging: Camera2Session: Stop done\n"
        mark = "  {:.3f}  1  1 I KitMute : closes\n"
        self.assertAlmostEqual(mute.closing(done.format(9) + mark.format(10) + done.format(11.5) + done.format(14)), 1.5)
        self.assertEqual(mute.closing(done.format(9) + mark.format(10)), -1)


class Model(mute.MuteTest):
    def __init__(self, results, out, wrong):
        self.wrong, self.now, self.live_, self.ringing, self.mic_, self.frames, self.text, self.still, self.late, self.sends = wrong, 100.0, False, None, True, [], "", False, 0.0, []
        self.calls = 0
        a, b = mock.Mock(), mock.Mock()
        a.name, b.name, a.wifi = "Kit room", "Kit den", "A"
        for room in (a, b):
            room.app.pause = self.passes
            room.app.photo.return_value = "x.png"
            room.end_call.side_effect = self.over
            room.accept.side_effect = self.picks_up
            room.calling.side_effect = lambda: {"call": {"micOn": self.mic_}} if self.live_ or self.ringing else {}
            room.phase.side_effect = lambda room=room: "LIVE" if self.live_ else "RINGING" if self.ringing is room else ""
        a.ring.side_effect = lambda *_: setattr(self, "ringing", b)
        b.ring.side_effect = lambda *_: setattr(self, "ringing", a)
        a.tell.side_effect = self.told_
        a.app.device.shell.side_effect = self.shell
        super().__init__(a, b, results, out)
        self.line = mock.Mock()
        self.line.media.side_effect = lambda begun, _: [one for one in self.sends if one[0] >= begun]
        self.sound = mock.Mock(speaks=False, since=lambda moment: [one for one in self.frames if one[0] >= moment])

    def open(self):
        """Whether A's sound goes out now."""
        return self.live_ and (self.mic_ or self.now < self.late or self.wrong == "never mutes") and not (self.wrong == "stays mute" and self.calls > 1 and self.was)

    was, ended = False, -10.0

    def passes(self, seconds):
        end = self.now + seconds
        while self.now < end:
            self.now += 0.05
            if self.still and self.wrong == "waits for the camera":
                self.late = self.now + 0.1
            after = self.wrong == "sends after the end" and not self.still and self.now < self.ended + 1.5
            goes_out = after or (self.live_ and (self.open() or self.wrong != "sends nothing while muted")) or self.still or self.wrong == "never closes"
            if goes_out:
                speech = self.sound.speaks and (self.open() if self.live_ else after or self.wrong == "waits for the camera")
                self.sends += [(self.now, "A", "B", "media", 90 if speech and self.wrong != "same size" else 20, 111), (self.now, "A", "B", "media", 900, 96)]
            self.frames.append((self.now, 3000.0 if self.sound.speaks and self.open() and self.wrong != "no sound" else 0.0))

    def clock(self):
        self.passes(0.05)
        return self.now

    wall = clock

    def quiet(self):
        pass

    def hear(self):
        pass

    def over(self):
        self.was = self.was or not self.mic_
        self.live_, self.ringing = False, None

    def picks_up(self):
        self.live_, self.ringing = True, None
        if self.wrong == "forgets":
            self.mic_ = True

    def answered(self, *_, video=False):
        self.calls += 1
        self.live_, self.mic_ = True, True
        if video:
            self.camera()
        return "rings"

    def camera(self):
        self.text += OPENING.format(self.now) + THERE.format(self.now + 0.6)

    def closes(self):
        took = 0.2 if self.wrong == "quick camera" else 1.6
        self.text += f"  {self.now + took:.3f}  1  1 I org.webrtc.Logging: Camera2Session: Stop done\n"
        if self.wrong == "waits for the closing" and not self.quick:
            self.late = self.now + took

    quick = False           # the camera was only just turned on

    def told_(self, what):
        if what.startswith("mic"):
            if self.wrong == "late" and what.endswith("0"):
                self.late = self.now + 1.2
            self.mic_ = what.endswith("1") and not (self.wrong == "back is lost" and "opening" in self.text)
        elif what == "camera&on=1":
            self.camera()
        elif what == "camera&on=0":
            self.closes()
        elif what == "hangup":
            self.closes()
            self.ended = self.now
            self.over()

    def shell(self, command, **_):
        if command.startswith("log -t"):
            self.quick = "closes" not in command
            self.text += MARK.replace("x\n", command.rpartition(" ")[2] + "\n").format(self.now + (5 if self.wrong == "too slow" else 0))
        elif command.startswith("pidof"):
            return "412"
        elif command.startswith("kill"):
            assert command.endswith(" 412"), command
            self.still = "STOP" in command
        elif command.startswith("cat /proc/412/stat"):
            return "412 (cameraserver) T 1" if self.still else "412 (cameraserver) S 1"
        return self.text if command.startswith("logcat") else ""


class Mute(unittest.TestCase):
    def outcome(self, wrong=""):
        names = list(mute.NAMES["duo-mute"])
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(names, Path(folder), lambda _: "x.png")
            test = Model(results, Path(folder), wrong)
            test.run("duo-mute")
            self.assertFalse(test.still, "the camera service stands still for ever")
            self.said = results.found
            return "".join(results.found[name][0][0] for name in names)

    def test_all(self):
        for wrong, seen in (("", "PPPPPPPPPPPP"), ("no sound", "NNNNNNNNNNNN"), ("never mutes", "PFPFFFPFFNNP"), ("forgets", "PPPPFPPPPPPP"), ("stays mute", "PPPFFNNNNNNN"),
                            ("waits for the camera", "PPPPPFPFFFFF"), ("back is lost", "PPPPPFFPPPFN"), ("too slow", "PPPPPPNPNNPP"), ("never closes", "PPPPPPPPPPPF"),
                            ("same size", "NNNNNNNNNNNN"), ("late", "PFPPPNPNNNNP"), ("sends nothing while muted", "PPPPPPPPPPPP"), ("sends after the end", "PPPPPPPPPFPP"), ("quick camera", "PPPPPPPPNNPP"), ("waits for the closing", "PPPPPPPPFPFP")):
            with self.subTest(wrong):
                self.assertEqual(self.outcome(wrong), seen, {name: found for name, found in self.said.items()})


if __name__ == "__main__":
    unittest.main()
