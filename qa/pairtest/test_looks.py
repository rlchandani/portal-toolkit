# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_looks.py: no device."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import looks                # noqa: E402
from results import Results # noqa: E402
from screen import Box, Screen # noqa: E402

CALL, DROP = ("Mute", "Camera off", "Auto frame", "Volume", "Add person", "End"), ("Keep going", "End")


class Model(looks.LooksTest):
    def __init__(self, results, out, wrong):
        self.wrong, self.mode, self.runs, self.camera, self.adding = wrong, "", True, True, False
        a, b = mock.Mock(), mock.Mock()
        a.name, b.name = "Kit room", "Kit den"
        b.app.size, b.app.scale, b.app.display = "plus", 1.0, Box(0, 0, 1280, 1280)
        b.app.photo.return_value = "x.png"
        b.app.set_size.side_effect = lambda size, scale: (setattr(b.app, "size", size), setattr(b.app, "scale", scale))
        for room in (a, b):             # a launcher that was stopped answers nothing until it is started again
            room.app.stop.side_effect = lambda: setattr(self, "runs", False)
        b.app.look.side_effect = lambda: self.screen(b)
        b.app.press.side_effect = lambda _: setattr(self, "adding", wrong != "no list")
        b.app.wait.side_effect = lambda what, wanted, *_, **__: self.assert_(wanted(self.screen(b)), what)
        b.tell.side_effect = lambda _: setattr(self, "camera", False)
        b.phase.side_effect = lambda: self.mode and "LIVE"
        for room in (a, b):
            room.end_call.side_effect = lambda: self.assert_(self.runs, "asked while it is stopped") or setattr(self, "mode", "")
        super().__init__(a, b, results, out)
        self.line = mock.Mock()

    @staticmethod
    def assert_(true, what):
        if not true:
            raise AssertionError(what)

    def helper(self, _):
        pass

    def quiet(self):
        self.runs = True

    def covered(self):
        return False

    def answered(self, *_, **__):
        self.mode, self.camera, self.adding = "call", True, False

    def drops_in(self, _):
        self.mode = "drop"
        self.long = max(getattr(self, "long", 0), len(self.a.name))

    def screen(self, _):
        words = [w if self.camera or w != "Camera off" else "Camera on" for w in (CALL if self.mode == "call" else DROP)]
        if self.wrong == "no end":
            words.remove("End")
        rows = ""
        for i, word in enumerate(words):
            left = 20 + i * 140
            wide = 140 if self.wrong == "fields" else {"touch": 160, "nearly": 138}.get(self.wrong, 110) if self.b.app.scale == 1.3 and word.startswith("Camera") else 110
            rows += (f'<node text="" content-desc="{word}" class="x" clickable="true" enabled="true" bounds="[{left},600][{left + 90},690]"/>'
                     f'<node text="{word}" content-desc="" class="x" clickable="false" enabled="true" bounds="[{left},700][{left + wide},730]"/>')
        if self.adding:
            rows += "".join(f'<node text="{t}" content-desc="" class="x" clickable="false" enabled="true" bounds="[0,{y}][90,{y + 9}]"/>' for t, y in (("Who?", 10), ("Nobody", 30)))
        return Screen(f"<hierarchy>{rows}</hierarchy>")


class Looks(unittest.TestCase):
    def outcome(self, wrong=""):
        names = list(looks.NAMES["duo-looks"])
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(names, Path(folder), lambda _: "x.png")
            test = Model(results, Path(folder), wrong)
            test.run("duo-looks")
            self.said, self.long = {name: results.found[name] for name in names}, test.long
            return "".join(results.found[name][0][0] for name in names)

    def test_all(self):
        self.assertEqual([len(name) for name in looks.ROOMS.values()], list(looks.ROOMS))
        for wrong, seen in (("", "PPPPPPPPPPP"), ("touch", "PPFPPFPPPPP"), ("nearly", "PPFPPFPPPPP"), ("fields", "PPPPPPPPPPP"), ("no end", "FFFFFFFPPFF"), ("no list", "PPPPPPPNNPP")):
            with self.subTest(wrong):
                self.assertEqual(self.outcome(wrong), seen, self.said)
        self.assertEqual(self.long, 28)


if __name__ == "__main__":
    unittest.main()
