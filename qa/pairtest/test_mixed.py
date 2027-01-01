# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_mixed.py: no device. Two rooms of a few lines that tell each other everything, and ways in which they do not."""
import contextlib
import io
import sys
import tempfile
import unittest
import zlib
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import mixed                # noqa: E402
from results import Results # noqa: E402


class Room:
    def __init__(self, name, test, out):
        self.name, self.test, self.on, self.chimes = name, test, True, 0
        self.state = {"list": {}, "reminders": {}, "chores": {}, "timers": {}}
        self.app = mock.Mock(pause=test.passes, out=out)
        self.app.now.side_effect = lambda: (round(test.now * 1000), 0)
        self.app.stop.side_effect = lambda: setattr(self, "on", False)
        self.app.home.side_effect = lambda: self.back()
        self.fleet = mock.Mock()

    def back(self):
        self.on = True
        other = self.test.b if self is self.test.a else self.test.a
        if self.test.wrong != "stays behind":
            self.state = {k: {**v} for k, v in other.state.items()}
        if self.test.wrong == "rings again":
            self.chimes += 1

    def has(self, what):
        s = self.state[what]
        if what == "list":
            return {"items": [{"id": n, "text": t, "done": d} for n, (t, d) in s.items()]}
        if what == "chores":
            return {"state": {"kids": [k for k in s if k[0] == "k"], "chores": [k for k in s if k[0] == "c"]}, "digest": str(sorted(s))}
        return {what: list(s.values())}


class Model(mixed.MixedTest):
    def __init__(self, results, out, wrong):
        self.wrong, self.now, self.numbers = wrong, 0.0, 0
        a, b = Room("Kit room", self, out), Room("Kit den", self, out)
        super().__init__(a, b, results, out)
        self.line, self.values = mock.Mock(), {a: {}, b: {}}
        self.albums, self.bins = {a: set(), b: set()}, {a: 0, b: 0}

        (out / "version").write_text("2")
        self.newer, self.versions, self.old = out, {a: "1", b: "1"}, set()
        if wrong == "same":
            self.newer = None

    def version(self, room):
        return self.versions[room]

    def judged(self, room):
        return self.versions[room] >= mixed.JUDGES

    def install(self, room):
        self.versions[room] = "2"
        if self.wrong == "update loses":
            self.albums[room].discard("13")
        if self.wrong == "old ones return":
            self.albums[room] |= self.old
        if self.wrong == "takes the neighbour's":
            self.albums[self.b if room is self.a else self.a].discard("14")

    def follows(self, deleter, other):
        return not (self.wrong == "keeps" and self.versions[deleter] < self.versions[other])

    def passes(self, seconds):
        self.now += seconds

    def clock(self):
        self.now += 0.5
        return self.now

    def wall(self):
        return self.now

    def quiet(self):
        pass

    hear = quiet

    def both(self, room):
        """Who learns of a change that is made here."""
        deaf = self.wrong == "one way" and room is self.b
        return [r for r in (self.a, self.b) if r is room or r.on and not deaf]

    def post(self, room, path, body):
        self.numbers += 1
        number, act = f"n{self.numbers}", body.get("action")
        answer = {}
        for r in self.both(room):
            s = r.state[path]
            if path == "list":
                change = body["actions"][0]
                old = s.get(change.get("id"), ("", False))
                if change["op"] == "remove":
                    s.pop(change["id"], None)
                else:
                    s[change.get("id", number)] = {"add": (change.get("text"), False), "tick": (old[0], True), "untick": (old[0], False), "rename": (change.get("text"), old[1])}[change["op"]]
                answer = {"results": [{"status": "applied"}]}
            elif path == "reminders":
                if act == "add":
                    s[number] = {"id": number, "title": body["title"], "due": body["due"], "done": False, "seq": 1}
                    if body["due"] / 1000 - self.now < 100:
                        r.chimes += 2 if self.wrong == "rings twice" and r is self.b else 1
                elif act == "done":
                    s[body["id"]] = {**s[body["id"]], "done": True}
                else:
                    s.pop(body["id"], None)
            elif path == "chores":
                if act == "chore_delete":
                    s.pop(body["id"], None)
                else:
                    s[(body.get("kid") or body.get("chore"))["id"]] = True
            else:
                t = s.setdefault(body.get("id", number), {"id": number, "state": "run", "paused": False, "remainingMs": 600_000})
                t.update({"start": {}, "pause": {"paused": True, "state": "pause"}, "resume": {"paused": False, "state": "run"},
                          "add": {"remainingMs": t["remainingMs"] + 60_000 if r is room or t is not None else 0}, "cancel": {"state": "cancel"}}[act])
                answer = {"timer": {"id": body.get("id", number)}}
        return answer

    # ---- ticks: both have the same set of them, if all is well ----

    def ticks_begin(self):
        self.done, self.stars = {self.a: False, self.b: False}, {self.a: 0, self.b: 0}
        return self.tapped(self.a, True)

    def board(self, room):
        return self.done[room], f"{self.stars[room]} / {mixed.GOAL} ★"

    def same_ticks(self):
        pass

    def tap_tile(self, *rooms):
        for room in rooms[:1]:
            for r in (self.a, self.b):
                if self.wrong == "no ticks" and r is not room:
                    continue
                self.done[r] = not self.done[r]
                self.stars[r] = mixed.STARS * self.done[r] * (2 if self.wrong == "twice" and len(rooms) > 1 else 1)

    def ticks_stay(self):
        if self.wrong == "forgets ticks":
            self.done[self.b], self.stars[self.b] = False, 0
        return super().ticks_stay()

    def chimed(self, room):
        return room.chimes

    def joined(self):
        pass

    def set(self, room, key, value):
        for r in self.both(room):
            self.values[r][key] = value

    def has_set(self, room, key):
        return self.values[room].get(key, False) and not (self.wrong == "forgets" and self.now > self.restarts + 1 and key == "photoSyncDeletes")

    restarts = 1e9

    def put(self, room, seed):
        for r in self.both(room):
            self.albums[r].add(f"{seed:02}")
        return f"{seed:02}"

    def album(self, room):
        if self.wrong == "loses" and self.now > 600 and room is self.b:
            return self.albums[room] - {"04"}
        return set(self.albums[room])

    def trash(self, room):
        return self.bins[room]

    def look_now(self, room):
        return {"photos": len(self.albums[room])}

    def delete(self, room, photo):
        other = self.b if room is self.a else self.a
        self.old.add(photo)
        self.albums[room].discard(photo)
        if not self.follows(room, other):
            return
        if self.wrong == "comes back":
            self.albums[room].add(photo)
        if self.values[room].get("photoSyncDeletes") or self.wrong == "shares anyway":
            self.albums[other].discard(photo)
            self.bins[other] += self.wrong != "no trash"

    def settings_stay(self):
        self.restarts = self.now
        return super().settings_stay()


class Mixed(unittest.TestCase):
    def outcome(self, part, wrong=""):
        names = list(mixed.NAMES[part])
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(names, Path(folder), lambda _: "x.png")
            Model(results, Path(folder), wrong).run(part)
            self.said = results.found
            return "".join(results.found[name][0][0] for name in names)

    def test_picture(self):
        data = mixed.png(1)
        self.assertEqual(len(zlib.decompress(data[data.index(b"IDAT") + 4:-16])), 48 * (48 * 3 + 1))
        self.assertNotEqual(data, mixed.png(2))
        self.assertEqual(data, mixed.png(1))

    def test_all(self):
        for part, wrong, seen in (("duo-mix-lists", "", "PPPPPPPP"), ("duo-mix-lists", "one way", "FNNNNNNN"), ("duo-mix-lists", "rings twice", "PPPPPFPP"),
                                  ("duo-mix-lists", "stays behind", "PPPPPPFF"), ("duo-mix-lists", "rings again", "PPPPPPFF"),
                                  ("duo-mix-photos", "", "PPPPPP"), ("duo-mix-photos", "one way", "FNNNNN"), ("duo-mix-photos", "shares anyway", "PF"),
                                  ("duo-mix-photos", "comes back", "PF"), ("duo-mix-photos", "no trash", "PPPFFP"), ("duo-mix-photos", "forgets", "PPPPPF"),
                                  ("duo-mix-ticks", "", "PPPPPP"), ("duo-mix-ticks", "no ticks", "FNNNNN"), ("duo-mix-ticks", "twice", "PPPPPF"),
                                  ("duo-mix-ticks", "forgets ticks", "PPPF"),
                                  ("duo-mix-update", "", "PPPPP"), ("duo-mix-update", "keeps", "PPPPP"), ("duo-mix-update", "same", "NNNNN"),
                                  ("duo-mix-update", "update loses", "PF"), ("duo-mix-update", "old ones return", "PF"),
                                  ("duo-mix-update", "takes the neighbour's", "PF"),
                                  ("duo-mix-photos", "loses", "F")):
            with self.subTest(f"{part} {wrong}"):
                found = self.outcome(part, wrong)
                if wrong == "loses":
                    self.assertIn("F", found, self.said)
                else:
                    self.assertEqual(found[:len(seen)], seen, self.said)


if __name__ == "__main__":
    unittest.main()
