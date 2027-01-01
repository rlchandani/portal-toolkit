# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_doorbell.py: no device."""
import contextlib
import hashlib
import hmac
import io
import json
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import doorbell             # noqa: E402
from results import Results # noqa: E402
from screen import Box      # noqa: E402

KEY = "00112233445566778899aabbccddeeff" * 2
CARD = ["Someone’s at the door", "Hall", "Dismiss"]


class Wire(unittest.TestCase):
    def test_signed(self):
        wire = doorbell.message(KEY, 1234, "doorbell_alert", {"r": "Küche"}).decode()
        signed, _, seal = wire.rpartition("|")
        self.assertEqual(seal, hmac.new(bytes.fromhex(KEY), signed.encode(), hashlib.sha256).hexdigest())
        magic, _, text = signed.partition("|")
        said = json.loads(text)
        self.assertEqual((magic, said["t"], said["ts"], said["b"]), ("IMMORTAL_HH/1", "doorbell_alert", 1234, {"r": "Küche"}))
        self.assertLess(len(wire), 1400)


class Model(doorbell.DoorbellTest):
    """A launcher of a few lines. `wrong`: covers (the card lies over a call), silent (nothing on the page), forgets (nothing afterwards),
    short (only for five seconds), camera (offered in a call), lost (the message does not arrive), buttons (the page loses them)."""
    def __init__(self, results, out, wrong):
        app = mock.Mock(pause=self.passes)
        app.photo.return_value = "x.png"
        app.now.return_value = (1000, 0)
        room = mock.Mock(app=app, key=KEY)
        room.name = "Kit den"
        room.tell.side_effect = self.ends
        room.phase.side_effect = lambda: self.page and {"ring": "RINGING"}.get(self.page, "LIVE")
        room.has.side_effect = lambda _: {} if wrong == "lost" else {"events": self.heard}
        super().__init__(room, room, results, out)
        self.wrong, self.now, self.page, self.door, self.heard, self.line, self.over = wrong, 0.0, "", None, [], mock.Mock(), 0.0

    def passes(self, seconds):
        self.now += seconds

    def clock(self):
        self.now += 0.5
        return self.now

    def send(self, wire):
        self.door = json.loads(wire.decode().split("|", 1)[1].rpartition("|")[0])["b"]
        self.heard.append(self.door["i"])

    def ends(self, action):
        if action == "hangup":
            self.page, self.over = "", self.now

    def nodes(self, _):
        page = {"": ["Home"], "ring": ["Kit room", "Answer", "Decline"], "drop": ["Drop-in with Kit room" if self.wrong == "other bar" else "Drop-in from Kit room", "End"], "call": ["Kit room", "End"]}[self.page]
        camera = ["Open camera"] if self.door and self.door["c"] and (self.page != "call" or self.wrong == "camera") else []
        if self.door and not self.page:
            gone = self.over and (self.wrong == "forgets" or self.wrong == "short" and self.now - self.over > 5)
            page = page if gone else CARD + camera
        elif self.door and self.wrong == "covers":
            page = CARD + camera
        elif self.door and self.wrong != "silent":
            page = (["Kit room"] if self.wrong == "buttons" else page) + ["11:02 · Doorbell"] + camera
        return [mock.Mock(text=word, desc="", box=Box(0, 0, 9, 9)) for word in page]

    def covered(self):
        return any(n.text == "Dismiss" for n in self.nodes(None)) or self.wrong == "hides" and self.page == "ring"

    def dismissed(self):
        self.door = None

    def fresh(self):
        self.page, self.door, self.over = "", None, 0.0

    quiet = fresh

    def hear(self):
        pass

    def helper(self, _):
        pass

    def drops_in(self, _):
        self.page = "drop"

    def answered(self, *_):
        self.page = "call"


class Doorbell(unittest.TestCase):
    def outcome(self, wrong=""):
        names = list(doorbell.NAMES["duo-doorbell"])
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(names, Path(folder), lambda _: "x.png")
            test = Model(results, Path(folder), wrong)
            test.a.ring.side_effect = lambda _: setattr(test, "page", "ring")
            test.run("duo-doorbell")
            return [results.found[name][0][0] for name in names]

    def test_all(self):
        for wrong, seen in (("", "PPPPPP"), ("covers", "PFPFPP"), ("silent", "PFPFPF"), ("forgets", "PPFPFP"), ("short", "PPFPFP"),
                            ("camera", "PPPPPF"), ("buttons", "PFPFPP"), ("lost", "NNNNNN"), ("hides", "PFPPPP"), ("other bar", "PPPNNP")):
            with self.subTest(wrong):
                self.assertEqual("".join(self.outcome(wrong)), seen)


if __name__ == "__main__":
    unittest.main()
