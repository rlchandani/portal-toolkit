# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""One phone with two Portals of a household, which may have different launchers. The phone brings the household's key to both, as at home:
nobody seeds it here. So that the two Portals hear each other afterwards shows that both have the same one."""
import time

from pairtest import PairTest
from phone import ADDRESS
from results import Fault, Unproven

NAMES = {"duo-phone": ("duo-phone/pairs-the-first", "duo-phone/pairs-the-second", "duo-phone/one-household", "duo-phone/shows-each",
                       "duo-phone/list-reaches-both", "duo-phone/list-of-both", "duo-phone/each-rings-the-phone")}
SECOND = ADDRESS.replace("8723", "8725")        # the phone's own port for the other Portal
RINGS = 20.0


def viewed(screen, name: str):
    """The Portal to look at, in the open menu. Further down the same names stand once more, for who gets changes."""
    ends = [node.box.top for node in screen.nodes if node.text == "Send changes to"]
    return next((box for box in screen.buttons(name) if ends and box.top < ends[0]), None)


class TrioTest:
    clock = staticmethod(time.monotonic)

    def __init__(self, rooms: tuple, phone, betweens: tuple, results, apks):
        self.rooms, self.phone, self.betweens, self.results = rooms, phone, betweens, results
        self.steps = PairTest(phone, rooms[0], betweens[0], results, apks, "")
        self.apks = apks

    def run(self, part: str) -> None:
        works = (self.first, self.second, self.household, self.shows_each, self.reaches_both, self.of_both, self.rings)
        self.results.group(f"{part}/", lambda: self.all(NAMES[part], works))

    def all(self, names: tuple, works: tuple) -> None:
        for number, (name, work) in enumerate(zip(names, works)):
            with self.results.check(name, go_on=number > 1) as seen:            # without both pairings nothing else can be
                seen.append(work())

    def until(self, find, seconds: float):
        end = self.clock() + seconds
        while not (found := find()) and self.clock() < end:
            self.phone.pause(0.5)
        return found

    # ---- steps ----

    def first(self) -> str:
        self.phone.install(self.apks / "candidate.apk", fresh=True)
        self.phone.open()
        self.steps.first_pairing()
        return f"{self.rooms[0].name}, connected"

    def second(self) -> str:
        phone = self.phone
        phone.press("Active Portal")
        phone.press("Add a Portal")
        phone.pair(self.rooms[1].pin(), at=SECOND)
        phone.wait(f"{self.rooms[1].name} in the header", lambda s: s.has(self.rooms[1].name), 30, fault=True)
        phone.connected()
        return f"{self.rooms[1].name}, connected"

    def household(self) -> str:
        """They hear only what is signed with their own household's key."""
        a, b = self.rooms
        begun = self.clock()
        for room in self.rooms:
            room.tell("announce")
        if not self.until(lambda: a.knows(b) and b.knows(a), 60):
            raise Fault("both are paired with this phone, and they do not hear each other: not one household")
        return f"the two hear each other {self.clock() - begun:.0f} s later"

    def shows(self, room) -> None:
        phone = self.phone
        phone.press("Active Portal")
        phone.press(room.name, lambda s: viewed(s, room.name))
        phone.wait("the menu closes", lambda s: not s.has("View Portal"), 5, fault=True)
        phone.wait(f"{room.name} in the header", lambda s: s.has(room.name), 15, fault=True)
        phone.connected()

    def shows_each(self) -> str:
        for room in (*self.rooms, *self.rooms):
            self.shows(room)
        return "twice from one to the other, connected each time"

    def reaches_both(self) -> str:
        self.steps.add_to_list("Pears")
        for room in self.rooms:
            if not self.until(lambda room=room: any(i["text"] == "Pears" for i in room.has("list")["items"]), 30):
                raise Fault(f"“Pears” from the phone is not on {room.name}")
        return "one item from the phone, on both"

    def of_both(self) -> str:
        """The phone asks for the list when its page is opened and when it is told to, never by itself."""
        words = []
        for room in self.rooms:
            words.append(f"Plums of {room.name}")
            change = {"aid": "a1", "op": "add", "text": words[-1], "at": round(time.time() * 1000)}
            told = room.fleet.post("/remote/list", {"device": "Kit phone", "actions": [change]}, room.fleet.as_phone())
            if [r["status"] for r in told["results"]] != ["applied"]:
                raise Unproven(f"the list of {room.name} refuses an item: {told['results']}")
            self.phone.pause(1.5)               # the later change wins, by its time
        for room in self.rooms:
            if not self.until(lambda room=room: set(words) <= {i["text"] for i in room.has("list")["items"]}, 30):
                raise Fault(f"{room.name} has not the items of both")
        self.phone.tab("List")
        self.phone.press("Sync now")
        for word in words:
            self.phone.wait_for(word, 30, fault=True)
        return f"{words} on the phone, after “Sync now”"

    def rings(self) -> str:
        told = []
        for room, between in zip(self.rooms, self.betweens):
            self.phone.bring()
            if not between.call_id:
                raise Unproven(f"the phone has no number for calls with {room.name} yet")
            begun = self.clock()
            room.call(between.call_id)
            if not self.until(lambda: between.rang(begun), RINGS) or not self.until(self.phone.calling, 5):
                raise Fault(f"{room.name} calls the phone, and it does not ring: {room.calling().get('ended') or room.phase()}")
            told.append(f"{room.name} after {between.rang(begun) - begun:.1f} s")
            room.end_call()
            if not self.until(lambda: not self.phone.calling(), 20):
                raise Fault(f"{room.name} has hung up, and the phone's call page stays")
            self.phone.pause(3)
        return f"rings: {', '.join(told)}; each call page closes when that Portal hangs up"
