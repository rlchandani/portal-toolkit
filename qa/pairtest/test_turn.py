# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_turn.py: no device."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import turn                 # noqa: E402
from results import Results # noqa: E402


class Model(turn.TurnTest):
    """`ends`: the process ends at this turn, counted over all; `stuck`: the screen does not follow; `large`: it ends at the large size."""
    def __init__(self, results, out, ends=0, stuck=False, large=False):
        app = mock.Mock()
        app.photo.return_value = "x.png"
        app.device.shell.return_value = "java.lang.IllegalArgumentException"
        room = mock.Mock(app=app)
        super().__init__(room, room, results, out)
        self.ends, self.stuck, self.pid, self.crashes, self.way, self.turns, self.line = ends, stuck, 100, 0, 0, 0, mock.Mock()

        def set_size(size):
            if size == "plus" and large:
                self.end()
        app.set_size.side_effect = set_size

    def end(self):
        self.pid, self.crashes = self.pid + 1, self.crashes + 1

    def turn(self, way):
        if way != self.way:
            self.turns += 1
            if self.turns == self.ends:
                self.end()
        self.way = way

    def state(self):
        return str(self.pid), self.crashes, turn.SIZES[0 if self.stuck else self.way]


class Turn(unittest.TestCase):
    def outcome(self, **wrong):
        names = list(turn.NAMES["duo-turn"])
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(names, Path(folder), lambda _: "x.png")
            Model(results, Path(folder), **wrong).run("duo-turn")
            return [results.found[name][0] for name in names]

    def test_all(self):
        self.assertEqual(self.outcome(), ["PASS"] * 4)
        self.assertEqual(self.outcome(ends=3), ["FAIL", "PASS", "PASS", "PASS"])
        self.assertEqual(self.outcome(ends=20), ["PASS", "FAIL", "PASS", "PASS"])
        self.assertEqual(self.outcome(large=True), ["PASS", "PASS", "PASS", "FAIL"])
        self.assertEqual(self.outcome(stuck=True)[:3], ["NOT RUN"] * 3)


if __name__ == "__main__":
    unittest.main()
