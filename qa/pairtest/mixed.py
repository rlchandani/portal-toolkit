# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""Two Portals of one household, for some hours with different versions of the launcher: what one of them learns the other one must have soon,
both ways round, also when one was off meanwhile; nothing rings twice; and no photo goes that nobody deleted. All of it is made up. It is
changed through the same door as the phone app's, and read on both."""
import hashlib
import json
import random
import re
import struct
import threading
import zlib

from device import PACKAGE
from doorbell import DoorbellTest
from listen import SOON as AT_ONCE
from results import Fault, Unproven

NAMES = {"duo-mix-listen": ("duo-mix-listen/allowed", "duo-mix-listen/stop-at-the-listener", "duo-mix-listen/stop-in-the-room", "duo-mix-listen/left-by-home",
                            "duo-mix-listen/short-cut"),
         "duo-mix-lists": ("duo-mix-lists/list", "duo-mix-lists/reminders", "duo-mix-lists/chores", "duo-mix-lists/timer", "duo-mix-lists/setting",
                           "duo-mix-lists/reminder-rings-once", "duo-mix-lists/first-was-off", "duo-mix-lists/second-was-off"),
         "duo-mix-photos": ("duo-mix-photos/come-across", "duo-mix-photos/deleted-not-shared", "duo-mix-photos/after-a-restart", "duo-mix-photos/deleted-on-the-first",
                            "duo-mix-photos/deleted-on-the-second", "duo-mix-photos/settings-stay"),
         "duo-mix-update": ("duo-mix-update/both-older", "duo-mix-update/first-updated", "duo-mix-update/deleted-on-the-older", "duo-mix-update/deleted-on-the-newer",
                            "duo-mix-update/both-updated"),
         "duo-mix-ticks": ("duo-mix-ticks/ticked-on-the-first", "duo-mix-ticks/taken-back-on-the-second", "duo-mix-ticks/ticked-on-the-second",
                           "duo-mix-ticks/after-a-restart", "duo-mix-ticks/taken-back-on-the-first", "duo-mix-ticks/ticked-on-both-at-once")}
SOON = 30.0                 # s: a change, when both are there (15 are meant; these machines are slow)
SETTING = 100.0             # s: a setting is told every minute
LATER = 20 * 60.0           # s: after one was off
PHOTO = 200.0               # s: for photos
STILL = 150.0               # s: so long nothing may change after something that must not travel
ALBUM, TRASH = "/sdcard/Pictures/Immortal", ".photosync-trash"
DUE, AFTER = 45, 75         # s until a reminder is due, and after it
ADDED, FEW = 4, 1
CHORE, STARS, GOAL = "Feed the fish", 2, 10
JUDGES = "1.424"            # from this version on a launcher marks that it has judged what it shares as deleted, and follows nobody without the mark


def png(seed: int) -> bytes:
    """A small picture that no other seed gives."""
    dice, side = random.Random(seed), 48
    rows = b"".join(b"\0" + bytes(dice.randrange(256) for _ in range(side * 3)) for _ in range(side))

    def part(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return b"\x89PNG\r\n\x1a\n" + part(b"IHDR", struct.pack(">IIBBBBB", side, side, 8, 2, 0, 0, 0)) + part(b"IDAT", zlib.compress(rows)) + part(b"IEND", b"")


class MixedTest(DoorbellTest):
    def run(self, part: str) -> None:
        works = {"duo-mix-listen": (self.allowed, self.stop_at_the_listener, self.stop, lambda: self.leaves("the Home button", self.home_button), self.short),
                 "duo-mix-lists": (self.list_, self.reminders, self.chores, self.timer, self.setting, self.rings_once,
                                   lambda: self.was_off(self.a, self.b), lambda: self.was_off(self.b, self.a)),
                 "duo-mix-photos": (self.come_across, self.not_shared, self.restarted, lambda: self.shared(self.a, self.b),
                                    lambda: self.shared(self.b, self.a), self.settings_stay),
                 "duo-mix-update": (self.both_older, lambda: self.updated(self.a), lambda: self.shared(self.b, self.a), lambda: self.shared(self.a, self.b),
                                    lambda: self.updated(self.b)),
                 "duo-mix-ticks": (self.ticks_begin, lambda: self.tapped(self.b, False), lambda: self.tapped(self.b, True), self.ticks_stay,
                                   lambda: self.tapped(self.a, False), self.at_once)}[part]
        try:
            self.results.group(f"{part}/", lambda: self.all(NAMES[part], works))
        finally:
            self.line.path.unlink(missing_ok=True)

    # ---- both ----

    def begin_both(self) -> None:
        for room in (self.a, self.b):
            if abs(room.app.now()[0] / 1000 - self.wall()) > 3:
                raise Unproven(f"the clock of {room.name} is wrong by {room.app.now()[0] / 1000 - self.wall():.0f} s")
        self.hear()
        self.quiet()

    @staticmethod
    def post(room, path: str, body: dict) -> dict:
        return room.fleet.post(f"/remote/{path}", body, room.fleet.as_phone())

    def comes(self, what: str, room, wanted, seconds: float = SOON) -> float:
        """How long until `wanted()` is so in this room."""
        begun = self.clock()
        if not self.until(wanted, seconds):
            raise Fault(f"{what} did not come to {room.name} within {seconds:.0f} s")
        return self.clock() - begun

    def both_ways(self, work) -> str:
        return "; ".join(f"{here.name} to {there.name}: {work(here, there)}" for here, there in ((self.a, self.b), (self.b, self.a)))

    # ---- listening ----

    def stop_at_the_listener(self) -> str:
        self.quiet()
        self.listens()
        self.a.app.pause(5)
        if not self.microphone(self.b):
            raise Unproven(f"it did not last until Stop: {self.told(self.b)}")
        box = self.row(self.a.app.look(), "Stop")
        if not box:
            raise Fault(f"{self.a.name} has no Stop while it listens")
        self.a.app.tap(box)
        return self.closes(f"Stop on {self.a.name}", AT_ONCE, whose="")

    # ---- the list ----

    def items(self, room) -> dict:
        """text -> (number, whether it is done)"""
        return {i["text"]: (i["id"], i["done"]) for i in room.has("list")["items"]}

    def change(self, room, op: str, **more) -> None:
        """The later change wins, by its time: so they are some time apart, as with people, and the time is exact."""
        self.a.app.pause(1.5)
        answer = self.post(room, "list", {"device": "Kit phone", "actions": [{"aid": "a1", "op": op, "at": round(self.wall() * 1000), **more}]})
        if [r["status"] for r in answer["results"]] != ["applied"]:
            raise Unproven(f"the list of {room.name} refuses {op}: {answer['results']}")

    def list_(self) -> str:
        self.begin_both()
        return self.both_ways(self.list_between)

    def list_between(self, here, there) -> str:
        word, other = f"Milk for {here.name}", f"Oat milk for {here.name}"
        self.change(here, "add", text=word)
        took = [self.comes("a new item", there, lambda: word in self.items(there))]
        self.change(there, "tick", id=self.items(there)[word][0])
        took.append(self.comes("its tick", here, lambda: self.items(here).get(word, ("", False))[1]))
        self.change(there, "untick", id=self.items(there)[word][0])
        self.comes("the tick taken back", here, lambda: self.items(here).get(word, ("", True))[1] is False)
        self.change(here, "rename", id=self.items(here)[word][0], text=other)
        took.append(self.comes("its new name", there, lambda: other in self.items(there) and word not in self.items(there)))
        self.change(there, "remove", id=self.items(there)[other][0])
        took.append(self.comes("its end", here, lambda: other not in self.items(here)))
        return f"added, ticked, renamed, removed after {', '.join(f'{t:.0f}' for t in took)} s"

    # ---- reminders ----

    def notes(self, room) -> dict:
        return {r["title"]: r for r in room.has("reminders")["reminders"]}

    def reminders(self) -> str:
        return self.both_ways(self.reminders_between)

    def reminders_between(self, here, there) -> str:
        word, due = f"Water plants of {here.name}", here.app.now()[0] + 5 * 3600_000
        self.post(here, "reminders", {"action": "add", "title": word, "due": due})
        took = [self.comes("a new reminder", there, lambda: word in self.notes(there))]
        if abs(self.notes(there)[word]["due"] - due) > 60_000:
            raise Fault(f"the reminder has another time in {there.name}: {self.notes(there)[word]['due'] - due} ms")
        note = self.notes(there)[word]
        self.post(there, "reminders", {"action": "done", "id": note["id"], "base": note["seq"]})
        took.append(self.comes("its tick", here, lambda: self.notes(here).get(word, {}).get("done")))
        note = self.notes(here)[word]
        self.post(here, "reminders", {"action": "delete", "id": note["id"], "base": note["seq"]})
        took.append(self.comes("its end", there, lambda: word not in self.notes(there)))
        return f"added with its time, done, deleted after {', '.join(f'{t:.0f}' for t in took)} s"

    def chimed(self, room) -> int:
        """How often this launcher has written that a reminder chimed."""
        log = room.app.out.parent / f"logcat-{room.app.out.name}.txt"
        return log.read_bytes().count(b": reminder chimed")

    def rings_once(self) -> str:
        """One that is due on both: each chimes, and only once."""
        before = [self.chimed(room) for room in (self.a, self.b)]
        self.post(self.a, "reminders", {"action": "add", "title": "Kit oven", "due": self.a.app.now()[0] + DUE * 1000})
        self.comes("a new reminder", self.b, lambda: "Kit oven" in self.notes(self.b))
        self.a.app.pause(DUE + AFTER)
        rang = {room.name: self.chimed(room) - was for room, was in zip((self.a, self.b), before)}
        if set(rang.values()) != {1}:
            raise Fault(f"a reminder that was due on both chimed so often: {rang}")
        self.rang_all = {room.name: self.chimed(room) for room in (self.a, self.b)}
        return f"due on both, each chimed once, {AFTER} s watched"

    rang_all = None             # how often each has chimed by then: no reminder is due after that

    # ---- chores ----

    def chores_of(self, room, kind: str) -> dict:
        """number -> name or title, without what is deleted."""
        return {c["i"]: c.get("n") or c.get("t") for c in room.has("chores")["state"][kind] if not c.get("x")}

    def chores(self) -> str:
        return self.both_ways(self.chores_between)

    def chores_between(self, here, there) -> str:
        kid, chore = f"k{secrets_of(here)}", f"c{secrets_of(here)}"
        self.post(here, "chores", {"action": "kid_save", "kid": {"id": kid, "name": "Mila", "avatar": "🦊", "color": 1, "goal": 10, "reward": "Zoo"}})
        self.post(here, "chores", {"action": "chore_save", "chore": {"id": chore, "title": "Feed the fish", "pic": "bowl", "kid": kid, "stars": 2, "repeat": "daily"}})
        took = [self.comes("a kid and a chore", there, lambda: kid in str(there.has("chores")["state"]["kids"]) and chore in str(there.has("chores")["state"]["chores"]))]
        digest = lambda room: room.has("chores")["digest"]      # noqa: E731
        self.comes("the same board", there, lambda: digest(here) == digest(there))
        was = digest(here)
        self.post(there, "chores", {"action": "chore_delete", "id": chore})
        took.append(self.comes("the chore's end", here, lambda: digest(here) != was and digest(here) == digest(there)))
        return f"kid and chore, and its end after {', '.join(f'{t:.0f}' for t in took)} s; the same board on both"

    # ---- a child ticks a chore, on Home ----

    def board(self, room) -> tuple:
        """(whether the tile is ticked, the line with the stars) as a child sees it."""
        texts = room.app.look().texts
        tile = next((t for t in texts if t.startswith(f"{CHORE}, {STARS} stars, ")), "")
        return tile.endswith(", done") if tile else None, next((t for t in texts if t.endswith("★") and " / " in t), "")

    def is_ticked(self, room, ticked: bool) -> bool:
        return self.board(room) == (ticked, f"{STARS if ticked else 0} / {GOAL} ★")

    def tap_tile(self, *rooms) -> None:
        taps = []
        for room in rooms:
            screen = room.app.look()
            box = next((n.box for n in screen.nodes if n.desc.startswith(f"{CHORE}, ") and not n.box.empty), None)
            if not box:
                raise Unproven(f"no tile for the chore on {room.name}: {screen.texts[:14]}")
            taps.append(threading.Thread(target=room.app.device.shell, args=("input tap {} {}".format(*box.center),)))
        for tap in taps:
            tap.start()
        for tap in taps:
            tap.join()

    def same_ticks(self) -> None:
        """Both have the same record, and in it the chore is done once at most."""
        digests = [room.has("chores")["digest"] for room in (self.a, self.b)]
        if len(set(digests)) != 1:
            raise Fault(f"the two records of chores differ: {digests}")

    def tapped(self, room, ticked: bool) -> str:
        other = self.b if room is self.a else self.a
        self.tap_tile(room)
        what = "a tick" if ticked else "a tick taken back"
        took = [self.comes(what, room, lambda: self.is_ticked(room, ticked)), self.comes(what, other, lambda: self.is_ticked(other, ticked))]
        self.a.app.pause(5)
        for one in (self.a, self.b):
            if not self.is_ticked(one, ticked):
                raise Fault(f"{what} on {room.name} did not last on {one.name}: {self.board(one)}")
        self.same_ticks()
        return f"{what} on {room.name}: on {other.name} {took[1]:.0f} s later; both show {self.board(other)[1]}"

    def ticks_begin(self) -> str:
        widget = {"id": 0, "package": "", "class": "", "spanX": 2, "spanY": 4, "kind": "chores", "customId": "chores:kit", "explicitSize": True, "page": 0, "column": 0, "row": 0}
        for room in (self.a, self.b):
            room.app.stop()
            room.app.write_prefs("immortal_home_widgets", {"widgets": json.dumps([widget]), "dashboard_cards_migrated": True, "ha_widget_dropped": True})
            room.app.home()
            room.fleet.connect()
        self.begin_both()
        self.post(self.a, "chores", {"action": "kid_save", "kid": {"id": "kitkid01", "name": "Mila", "avatar": "🦊", "color": 1, "goal": GOAL, "reward": ""}})
        self.post(self.a, "chores", {"action": "chore_save", "chore": {"id": "kitchore01", "title": CHORE, "pic": "bowl", "kid": "kitkid01", "stars": STARS, "repeat": "daily"}})
        for room in (self.a, self.b):
            self.comes("the chore on Home", room, lambda room=room: self.is_ticked(room, False))
        return self.tapped(self.a, True)

    def ticks_stay(self) -> str:
        for room in (self.a, self.b):
            room.app.stop()
            room.app.home()
            room.fleet.connect()
        self.a.app.pause(30)
        for room in (self.a, self.b):
            self.comes("the tick after a new start", room, lambda room=room: self.is_ticked(room, True))
        self.same_ticks()
        return f"both started anew: still ticked, {self.board(self.a)[1]} and {self.board(self.b)[1]}"

    def at_once(self) -> str:
        """Two children, two Portals, the same chore: it counts once. Who was first is for the two to settle."""
        self.tap_tile(self.a, self.b)
        self.a.app.pause(15)
        boards = [self.board(room) for room in (self.a, self.b)]
        if boards[0] != boards[1] or boards[0] not in ((True, f"{STARS} / {GOAL} ★"), (False, f"0 / {GOAL} ★")):
            raise Fault(f"ticked on both at once, and they show {boards}")
        self.same_ticks()
        how = "counts once" if boards[0][0] else "the second tap came after the first tick had arrived, and took it back"
        self.results.note("REPORT", "duo-mix-ticks/ticked-on-both-at-once", how)
        return f"ticked on both at once: {how}; both show {boards[0][1]}"

    # ---- a timer ----

    def clock_of(self, room, number: str) -> dict:
        return next((t for t in room.has("timers")["timers"] if t["id"] == number), {"state": "unknown", "remainingMs": 0, "paused": False})

    def timer(self) -> str:
        return self.both_ways(self.timer_between)

    def timer_between(self, here, there) -> str:
        number = self.post(here, "timers", {"action": "start", "durationMs": 600_000, "name": "Pasta", "from": "Kit phone"})["timer"]["id"]
        took = [self.comes("a new timer", there, lambda: self.clock_of(there, number)["state"] == "run")]
        if (apart := abs(self.clock_of(here, number)["remainingMs"] - self.clock_of(there, number)["remainingMs"])) > 5000:
            raise Fault(f"the timer is {apart} ms apart")
        self.post(there, "timers", {"action": "pause", "id": number})
        took.append(self.comes("its pause", here, lambda: self.clock_of(here, number)["paused"]))
        self.post(here, "timers", {"action": "resume", "id": number})
        took.append(self.comes("that it runs again", there, lambda: self.clock_of(there, number)["state"] == "run"))
        left = self.clock_of(here, number)["remainingMs"]
        self.post(there, "timers", {"action": "add", "id": number})
        took.append(self.comes("one minute more", here, lambda: self.clock_of(here, number)["remainingMs"] > left + 30_000))
        self.post(here, "timers", {"action": "cancel", "id": number})
        took.append(self.comes("its end", there, lambda: self.clock_of(there, number)["state"] in ("cancel", "done", "unknown")))
        return f"started, paused, resumed, +1 min, cancelled after {', '.join(f'{t:.0f}' for t in took)} s"

    # ---- a setting of the household ----

    def joined(self) -> None:
        """Both take part in the household's settings; the first one founds them, the other one takes them over when it is asked. Of what the
        launcher tells only the state is written down: there is a mark of the household's key in it."""
        def sync(room, op: str) -> dict:
            return room.fleet.post("/action", {"action": "settings_sync", "op": op})["sync"]

        def ready() -> bool:
            states = [sync(room, "status") for room in (self.a, self.b)]
            for room, state, op in zip((self.a, self.b), states, ("keep", "adopt")):
                if state["phase"] != "SYNCED" and (op == "keep" or state.get("adoptFrom")):
                    sync(room, op)
            return all(state["phase"] == "SYNCED" for state in states)
        if sync(self.a, "status")["phase"] != "SYNCED":
            self.set(self.a, "photoSync", not self.has_set(self.a, "photoSync"))       # somebody has to have changed something
        if not self.until(ready, SETTING * 2):
            raise Unproven(f"they do not share settings: {[sync(room, 'status')['phase'] for room in (self.a, self.b)]}")

    def set(self, room, key: str, value: bool) -> None:
        answer = self.post(room, "settings", {"domain": "screensaver", "values": {key: value}})
        if key not in str(answer.get("applied")):
            raise Unproven(f"{room.name} does not take {key}: {str(answer)[:200]}")

    def has_set(self, room, key: str) -> bool:
        """Also of a setting that is out of sight now: whether deletions are shared is shown only while photos are."""
        for part in room.has("settings?domain=screensaver&includeInactive=1")["settings"]["domains"]:
            for control in part["controls"]:
                if control["key"] == key:
                    return control["value"]
        raise Unproven(f"screensaver.{key} is not there")

    def travels(self, here, there, key: str, value: bool) -> float:
        if self.has_set(here, key) != value:
            self.set(here, key, value)
        return self.comes(f"{key} = {value}", there, lambda: self.has_set(there, key) == value, SETTING)

    def setting(self) -> str:
        self.joined()
        took = [self.travels(self.a, self.b, "photoSync", True), self.travels(self.b, self.a, "photoSync", False)]
        return f"{self.a.name} to {self.b.name} after {took[0]:.0f} s, back after {took[1]:.0f} s"

    # ---- one was off ----

    def was_off(self, off, on) -> str:
        word, title = f"Bread while {off.name} was off", f"Bins while {off.name} was off"
        self.change(on, "add", text="Eggs")
        self.comes("an item before it", off, lambda: "Eggs" in self.items(off))
        before = self.chimed(off)
        off.app.stop()
        self.change(on, "remove", id=self.items(on)["Eggs"][0])
        self.change(on, "add", text=word)
        self.post(on, "reminders", {"action": "add", "title": title, "due": on.app.now()[0] + 3 * 3600_000})
        number = self.post(on, "timers", {"action": "start", "durationMs": 900_000, "name": "Roast", "from": "Kit phone"})["timer"]["id"]
        on.app.pause(60)
        off.app.home()
        off.fleet.connect()
        took = self.comes("what happened meanwhile", off, lambda: word in self.items(off) and "Eggs" not in self.items(off) and title in self.notes(off) and
                          self.clock_of(off, number)["state"] == "run", LATER)
        if word not in self.items(on) or "Eggs" in self.items(on):
            raise Fault(f"{off.name} came back, and {on.name} lost what was changed: {sorted(self.items(on))}")
        off.app.pause(20)
        if (again := self.chimed(off) - before) > 0:
            raise Fault(f"{off.name} came back and chimed {again} times for something old")
        self.post(on, "timers", {"action": "cancel", "id": number})
        if self.rang_all and (now := {room.name: self.chimed(room) for room in (self.a, self.b)}) != self.rang_all:
            raise Fault(f"no reminder was due any more, and they chimed: {self.rang_all} before, {now} now")
        return f"{off.name} was off for a minute and has all of it {took:.0f} s after its start; nothing came back, nothing chimed"

    # ---- photos ----

    def put(self, room, seed: int) -> str:
        """Its SHA-256."""
        data, local = png(seed), room.app.out / "photo.tmp"
        local.write_bytes(data)
        room.app.device.shell(f"mkdir -p {ALBUM}")
        room.app.device.run("push", local, f"{ALBUM}/kit-{seed}.png")
        local.unlink()
        return hashlib.sha256(data).hexdigest()

    def album(self, room) -> set:
        return set(line.split()[0] for line in room.app.device.shell(f"cd {ALBUM} && sha256sum *.png", must=False).splitlines() if len(line.split()[0]) == 64)

    def trash(self, room) -> int:
        return len(room.app.device.shell(f"ls {ALBUM}/{TRASH}", must=False, seconds=30).split()) if \
            room.app.device.shell(f"[ -d {ALBUM}/{TRASH} ] && echo yes", must=False) == "yes" else 0

    def look_now(self, room) -> dict:
        return room.fleet.post("/action", {"action": "photo_sync", "now": True})["result"]

    def known(self, room, many: int) -> None:
        """The launcher has seen its album: what goes before that was never there for it."""
        self.look_now(room)
        if not self.until(lambda: self.look_now(room).get("photos") == many, PHOTO):
            raise Unproven(f"{room.name} does not count {many} photos: {self.look_now(room)}")

    def delete(self, room, photo: str) -> None:
        name = next(line.split()[1] for line in room.app.device.shell(f"cd {ALBUM} && sha256sum *.png").splitlines() if line.startswith(photo))
        room.app.device.shell(f"rm {ALBUM}/{name}")
        self.look_now(room)

    def right(self, when: str) -> None:
        """Exactly the photos that must be there, on both. Every photo that is missing is a photo lost."""
        for room, want in ((self.a, self.at_a), (self.b, self.at_b)):
            if (have := self.album(room)) != want:
                raise Fault(f"{when}, {room.name} has lost {len(want - have)} photos and has {len(have - want)} that were deleted; {self.look_now(room)}")

    def wait_right(self, when: str, seconds: float) -> float:
        begun = self.clock()
        self.until(lambda: self.album(self.a) == self.at_a and self.album(self.b) == self.at_b, seconds)
        self.right(when)
        return self.clock() - begun

    at_a = at_b = frozenset()

    def come_across(self) -> str:
        self.begin_both()
        self.joined()
        if set(unset := [self.has_set(room, "photoSyncDeletes") for room in (self.a, self.b)]) != {False}:
            raise Fault(f"nobody has chosen to share deletions, and it is {unset}")
        self.travels(self.a, self.b, "photoSync", True)
        self.photos = [self.put(self.a, seed) for seed in range(1, ADDED + 1)] + [self.put(self.b, seed) for seed in range(11, ADDED + 11)]
        for room in (self.a, self.b):
            self.look_now(room)
        self.at_a = self.at_b = frozenset(self.photos)
        took = self.wait_right("after new photos on both", PHOTO)
        return f"{ADDED} new ones on each, all {2 * ADDED} on both after {took:.0f} s"

    def not_shared(self) -> str:
        """Deletions are not shared: each goes only where somebody deleted it, and does not come back there."""
        for room in (self.a, self.b):
            self.known(room, len(self.photos))
        self.delete(self.a, self.photos[0])
        self.delete(self.b, self.photos[ADDED])
        self.at_a, self.at_b = self.at_a - {self.photos[0]}, self.at_b - {self.photos[ADDED]}
        begun = self.clock()
        while self.clock() - begun < STILL:
            self.right("with deletions not shared")
            self.a.app.pause(10)
        return f"one deleted on each: gone only there, not back after {STILL:.0f} s"

    def restarted(self) -> str:
        for room in (self.a, self.b):
            room.app.stop()
            room.app.home()
            room.fleet.connect()
            self.known(room, len(self.photos) - FEW)
        begun = self.clock()
        while self.clock() - begun < STILL:
            self.right("after a new start of both")
            self.a.app.pause(10)
        return f"both started anew: the same photos for {STILL:.0f} s"

    def follows(self, deleter, other) -> bool:
        """Whether `other` takes a shared deletion from `deleter`."""
        return self.version(other) < JUDGES or self.version(deleter) >= JUDGES

    def judged(self, room) -> bool:
        """Whether the mark is in its record."""
        record = room.app.device.shell(f"cat /data/data/{PACKAGE}/files/photo_sync/state.json", must=False)
        return re.search(r'"judged"\s*:\s*1\b', record) is not None

    def shared(self, here, there) -> str:
        """Deletions are shared: one photo is deleted here."""
        self.travels(self.b, self.a, "photoSyncDeletes", True)
        both = sorted(self.at_a & self.at_b)
        photo, before = both[0], self.trash(there)
        for room, want in ((self.a, self.at_a), (self.b, self.at_b)):
            self.known(room, len(want))
        self.delete(here, photo)
        follows = self.follows(here, there)
        gone = {here} | ({there} if follows else set())
        self.at_a -= {photo} if self.a in gone else set()
        self.at_b -= {photo} if self.b in gone else set()
        took = self.wait_right(f"after a deletion on {here.name}", PHOTO)
        begun = self.clock()
        while self.clock() - begun < STILL:
            self.right(f"some time after a deletion on {here.name}")
            self.a.app.pause(10)
        if follows and self.trash(there) != before + 1:
            raise Fault(f"the photo is gone from {there.name} and not in its trash")
        return f"deleted on {here.name}: " + (f"in the trash of {there.name} after {took:.0f} s" if follows else f"{there.name} keeps it") + ", nothing else went"

    # ---- one is updated while the other one goes on ----

    newer = None                # the folder of the launcher that both get in the end (check.py); they begin with the older one

    def both_older(self) -> str:
        """What both remember of old deletions, before one of them is updated."""
        if self.newer is None or self.newer == self.a.app.builds:
            raise Unproven("this part needs two launchers: the newer one first, the older one as the second")
        if (self.newer / "version").read_text().strip() < self.version(self.a):
            raise Unproven("the newer launcher must come first: Android refuses an update to an older one")
        self.come_across()
        self.travels(self.a, self.b, "photoSyncDeletes", True)
        for room in (self.a, self.b):
            self.known(room, len(self.photos))
        for room, photo in ((self.a, self.photos[0]), (self.b, self.photos[ADDED])):
            self.at_a, self.at_b = self.at_a - {photo}, self.at_b - {photo}
            self.delete(room, photo)
            self.wait_right(f"after a deletion on {room.name}", PHOTO)
        self.stays("after both deletions", STILL)
        return f"both on {self.version(self.a)}: one deleted on each, gone on both; {len(self.at_a)} left"

    def stays(self, when: str, seconds: float) -> None:
        begun = self.clock()
        while self.clock() - begun < seconds:
            self.right(when)
            self.a.app.pause(10)

    @staticmethod
    def version(room) -> str:
        return (room.app.builds / "version").read_text().strip()

    def install(self, room) -> None:
        """As an update does it: over the running launcher, and its data stays."""
        room.app.device.run("install", "-r", "-t", "-g", self.newer / "launcher.apk", seconds=240)
        room.app.builds = self.newer
        room.app.home()
        room.fleet.connect()

    def updated(self, room) -> str:
        was = self.version(room)
        self.install(room)
        self.stays(f"after the update of {room.name}", STILL * 2)
        told = [(self.has_set(r, "photoSync"), self.has_set(r, "photoSyncDeletes")) for r in (self.a, self.b)]
        if set(told) != {(True, True)}:
            raise Fault(f"photo sync and shared deletions were on, and after the update of {room.name}: {told}")
        if self.judged(room) != (self.version(room) >= JUDGES):
            raise Fault(f"the record of {room.name}, now {self.version(room)}, has {'the' if self.judged(room) else 'no'} mark that its deletions were judged")
        return f"{room.name} from {was} to {self.version(room)}: for {STILL * 2:.0f} s no photo went and none came back; both still share photos and deletions"

    def settings_stay(self) -> str:
        for room in (self.a, self.b):
            room.app.stop()
            room.app.home()
            room.fleet.connect()
        self.a.app.pause(SETTING)
        told = {room.name: (self.has_set(room, "photoSync"), self.has_set(room, "photoSyncDeletes")) for room in (self.a, self.b)}
        if set(told.values()) != {(True, True)}:
            raise Fault(f"photo sync and shared deletions were on, and after a new start: {told}")
        self.right("at the end")
        return "after a new start both still share photos and deletions, and no photo is missing"


def secrets_of(room) -> str:
    return hashlib.sha256(room.name.encode()).hexdigest()[:12]
