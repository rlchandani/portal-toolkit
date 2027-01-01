# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_stays.py: no device."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import stays                # noqa: E402
from results import Results # noqa: E402


class Model(stays.StaysTest):
    def __init__(self, results, out, lasts, blinks):
        app = mock.Mock(pause=self.passes)
        app.photo.return_value = "x.png"
        room = mock.Mock(app=app)
        room.name = "Kit den"
        super().__init__(room, room, results, out)
        self.lasts, self.blinks, self.now, self.gone, self.line, self.looks = lasts, blinks, 0.0, None, mock.Mock(), 0

    def passes(self, seconds):
        self.now += seconds

    def clock(self):
        self.now += 0.1
        return self.now

    def quiet(self):
        pass

    allowed = listens = quiet

    def goes(self):
        self.gone = self.now

    def line_dead(self, _):
        pass

    def microphone(self, _):
        self.looks += 1
        return (self.gone is None or self.now - self.gone < self.lasts) and not (self.blinks and self.looks == 5)

    def windows(self, _):
        return int(self.gone is None or self.now - self.gone < self.lasts + 10)


class Stays(unittest.TestCase):
    def said(self, lasts, blinks=False):
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(list(stays.NAMES["duo-stays-line-cut"]), Path(folder), lambda _: "x.png")
            Model(results, Path(folder), lasts, blinks).run("duo-stays-line-cut")
            return results.found["duo-stays-line-cut/closes-after"]

    def test_all(self):
        self.assertRegex(self.said(300)[1], r"microphone closes after 30[0-4] s, its banner after 31[0-4] s")
        self.assertRegex(self.said(300, True)[1], r"microphone closes after 30[0-4] s")        # one wrong look does not count
        self.assertIn("still there after 45 min", self.said(1e9)[1])
        self.assertEqual(self.said(1e9)[0], "PASS")                                             # it measures, it does not judge


if __name__ == "__main__":
    unittest.main()
