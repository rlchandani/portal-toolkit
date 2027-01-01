# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_trio.py: no device."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import trio                 # noqa: E402
from results import Fault, Results # noqa: E402
from screen import Screen   # noqa: E402


def outcome(wrong=""):
    names, now, lists = list(trio.NAMES["duo-phone"]), [0.0], {"Kit room": [], "Kit den": []}
    calling = []

    def passes(seconds):
        now[0] += seconds

    def clock():
        now[0] += 0.1
        return now[0]

    def post(_, body, __):
        for room in lists:
            lists[room].append(body["actions"][0]["text"])
        return {"results": [{"status": "refused" if wrong == "refused" else "applied"}]}
    rooms, betweens = [], []
    for name in lists:
        room, between = mock.Mock(), mock.Mock(call_id="c", rang=lambda begun: now[0])
        room.name = name
        room.has.side_effect = lambda _, name=name: {"items": [{"text": t} for t in lists[name]]}
        room.fleet.post.side_effect = post
        room.knows.return_value = wrong != "two households"
        room.call.side_effect = lambda _: calling.append(1) if wrong != "silent" else None
        room.end_call.side_effect = lambda: calling.clear() if wrong != "stays" else None
        rooms.append(room)
        betweens.append(between)
    phone = mock.Mock(pause=passes, calling=lambda: bool(calling))
    if wrong == "no second":
        phone.pair.side_effect = lambda *_, at=trio.ADDRESS, **__: (_ for _ in ()).throw(Fault("refused")) if at == trio.SECOND else None
    with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
        results = Results(names, Path(folder), lambda _: "x.png")
        test = trio.TrioTest(tuple(rooms), phone, tuple(betweens), results, Path(folder))
        test.clock = clock
        test.steps = mock.Mock()
        test.steps.add_to_list.side_effect = lambda word: [lists[name].append(word) for name in lists if wrong != "one only" or name == "Kit room"]
        test.run("duo-phone")
        return "".join(results.found[name][0][0] for name in names)


class Trio(unittest.TestCase):
    def test_the_menu_has_each_name_twice(self):
        def row(name, top, height):
            return (f'<node text="" content-desc="" class="android.view.View" clickable="true" enabled="true" bounds="[0,{top}][700,{top + height}]">'
                    f'<node text="{name}" content-desc="" class="android.widget.TextView" clickable="false" enabled="true" '
                    f'bounds="[100,{top + 5}][400,{top + height - 5}]"/></node>')
        title = '<node text="Send changes to" content-desc="" class="android.widget.TextView" clickable="false" enabled="true" bounds="[0,700][700,780]"/>'
        rows = row("Kit room", 100, 120) + row("Kit room", 900, 180)
        self.assertEqual(trio.viewed(Screen(f"<hierarchy>{title}{rows}</hierarchy>"), "Kit room").top, 100)
        self.assertIsNone(trio.viewed(Screen(f"<hierarchy>{title}{row('Kit room', 900, 180)}</hierarchy>"), "Kit room"))
        self.assertIsNone(trio.viewed(Screen(f"<hierarchy>{rows}</hierarchy>"), "Kit room"))

    def test_all(self):
        self.assertNotEqual(trio.SECOND, trio.ADDRESS)
        for wrong, seen in (("", "PPPPPPP"), ("no second", "PFNNNNN"), ("two households", "PPFPPPP"), ("one only", "PPPPFPP"), ("refused", "PPPPPNP"), ("silent", "PPPPPPF"), ("stays", "PPPPPPF")):
            with self.subTest(wrong):
                self.assertEqual(outcome(wrong), seen)


if __name__ == "__main__":
    unittest.main()
