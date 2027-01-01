# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""What only two connected Portals can show: a timer that ends while they are connected, a drop-in of more than three minutes, and the small
Portal upright with large letters. What a single Portal can show, calls that ring and nobody at the other end, is not here."""
import secrets

from busy import ATTIC, ATTIC_NAME, DINNER, BusyTest
from device import PACKAGE, SCREENS
from results import Fault, Unproven

NAMES = {"duo-timer": ("duo-timer/on-home", "duo-timer/during-a-drop-in", "duo-timer/in-a-call"),
         "duo-late": ("duo-late/told-together",),
         "duo-small": ("duo-small/call", "duo-small/drop-in", "duo-small/drop-in-and-the-door")}
TIMER = "Kettle"
AGAIN = 60.0                # s: a timer that nobody stops rings a second time
SILENT = 75.0               # s: so long nothing may be heard after Stop
LATE = 185.0                # s: longer than three minutes
STAYS = 15.0
FINGER = 48                 # dp


class LongerTest(BusyTest):
    def run(self, part: str) -> None:
        works = {"duo-timer": (self.timer_on_home, self.timer_in_a_drop_in, self.timer_in_a_call), "duo-late": (self.late,),
                 "duo-small": (self.small_call, self.small_drop_in, self.small_door)}[part]
        try:
            self.results.group(f"{part}/", lambda: self.all(NAMES[part], works))
        finally:
            self.line.path.unlink(missing_ok=True)

    # ---- a timer ----

    ringing = ()

    @staticmethod
    def timer_is(number: str, state: str, left: int, change: int) -> dict:
        return {"i": number, "n": TIMER, "r": ATTIC_NAME, "o": ATTIC, "d": 60000, "rem": left, "s": state, "q": change, "by": ATTIC}

    def no_timers(self) -> None:
        """A check that ended early leaves its timer ringing; the launcher would show it again as soon as the next one is stopped."""
        for number in self.ringing:
            self.tells("timer_update", self.timer_is(number, "done", 0, 99))
            if not self.until(lambda: self.state(self.b, number) in ("done", "unknown"), 5):
                raise Unproven(f"the timer of an earlier check still rings in {self.b.name}")
        self.ringing = []

    def timer(self) -> str:
        """Somebody's timer that ends in six seconds; B hears of it and tells A when it ends."""
        number = secrets.token_hex(6)
        self.ringing.append(number)
        self.tells("timer_set", self.timer_is(number, "run", 6000, 1))
        for room in (self.b, self.a):
            if not self.until(lambda: self.state(room, number) == "ring", 20):
                raise Unproven(f"the timer does not ring in {room.name}: {self.state(room, number)}")
        return number

    @staticmethod
    def state(room, number: str) -> str:
        return next((t["state"] for t in room.has("timers")["timers"] if t["id"] == number), "unknown")

    def chimes(self, after: int) -> int:
        """How many short sounds of the launcher have started since; the sound of a call is of another kind."""
        user = self.b.app.device.shell(f"stat -c %u /data/data/{PACKAGE}")
        return sum(str(who) == user and kind == "MediaPlayer" for _, who, kind in self.sounds(after))

    def newest(self) -> int:
        return max((n for n, *_ in self.sounds()), default=0)

    def stops(self, number: str, where: str) -> str:
        """Somebody in B's room taps Stop. The timer ends in both rooms, and is not heard again."""
        box = self.stop_of_timer()
        if not box:
            raise Fault(f"{where}, the timer has no Stop: {self.shown()[:12]}")
        self.b.app.device.shell("input tap {} {}".format(*box.center))
        for room in (self.b, self.a):
            if not self.until(lambda: self.state(room, number) == "done", 5):
                raise Fault(f"{where}, after Stop the timer is “{self.state(room, number)}” in {room.name}")
        self.b.app.pause(5)                     # what has begun may end
        after, begun = self.newest(), self.clock()
        while self.clock() - begun < SILENT:
            if heard := self.chimes(after):
                raise Fault(f"{where}, {self.clock() - begun:.0f} s after Stop the timer is heard again: {heard} sounds")
            self.b.app.pause(5)
        if any(TIMER in w for w in self.shown()):
            raise Fault(f"{where}, the stopped timer is still on the screen: {self.shown()[:12]}")
        return f"Stop ends it in both rooms; nothing is heard for {SILENT:.0f} s"

    def stop_of_timer(self):
        """The card has a sentence that begins with Stop too; what can be tapped there is the whole card."""
        return min(self.screen(self.b).buttons("", matches=lambda text: text.startswith("Stop")), key=lambda box: box.width * box.height, default=None)

    def timer_on_home(self) -> str:
        """Shows that a second ring would be noticed, and that Stop is found."""
        self.begin_here()
        self.no_timers()
        before = self.newest()
        number = self.timer()
        if not self.until(lambda: any(TIMER in w for w in self.shown()), 6):
            raise Unproven(f"no card for the timer on Home: {self.shown()[:10]}")
        self.b.app.pause(10)
        first, middle = self.chimes(before), self.newest()
        if not first or not self.until(lambda: self.chimes(middle), AGAIN + 15):
            raise Unproven(f"{first} sounds when the timer ended, and no second ring within {AGAIN + 15:.0f} s")
        self.b.app.pause(8)
        return f"on Home it rings ({first} sounds) and a second time; {self.stops(number, 'on Home')}"

    def timer_in_a_drop_in(self) -> str:
        """Somebody at the door first: that line must be there again when the timer is stopped."""
        self.no_timers()
        self.fresh()
        self.drops_in(self.b)
        self.rings()
        number = self.timer()
        where = "during a drop-in"
        seen = self.until(lambda: (words := self.shown()) and TIMER in " ".join(words) and words, 6) or self.shown()
        picture = f"launcher-b/{self.b.app.photo('timer in a drop-in')}"
        if self.covered():
            raise Fault(f"{where} a timer ends, and a card lies over the whole page: {seen[:10]} [{picture}]")
        gone = [b for b in ("End", "Drop-in from") if not any(b in w for w in seen)]
        if gone:
            raise Fault(f"{where} a timer ends, and {gone} cannot be reached: {seen[:10]} [{picture}]")
        if not any(TIMER in w for w in seen):
            raise Fault(f"{where}, nothing on the page tells of the timer: {seen[:12]} [{picture}]")
        told = self.stops(number, where)
        if self.b.phase() != "LIVE":
            raise Fault(f"{where}, the drop-in did not outlast the timer: {self.b.calling().get('ended')}")
        if not self.of_door(self.shown()):
            raise Fault(f"{told}, but the line for the door did not come back: {self.shown()[:12]}")
        return f"{where}: the page stays whole; {told}; the door is told again [{picture}]"

    def timer_in_a_call(self) -> str:
        """A call that somebody has answered: a card may lie over it. But Stop works, and the call goes on."""
        self.no_timers()
        self.fresh()
        self.answered(self.a, self.b)
        number = self.timer()
        if not self.until(lambda: any(TIMER in w for w in self.shown()), 6):
            raise Fault(f"in a call nothing tells of the timer: {self.shown()[:12]}")
        picture = f"launcher-b/{self.b.app.photo('timer in a call')}"
        told = self.stops(number, "in a call")
        if self.b.phase() != "LIVE":
            raise Fault(f"the call did not outlast the timer: {self.b.calling().get('ended')}")
        return f"in a call: {told}; the call goes on [{picture}]"

    # ---- a long drop-in ----

    def late(self) -> str:
        """The door and a call for dinner, both more than three minutes ago: told together, and not as a card for somebody still waiting."""
        self.begin_here()
        self.drops_in(self.b)
        self.rings()
        self.tells("dinner_call", {"s": secrets.token_hex(6), "k": "p", "p": "dinner", "fn": ATTIC_NAME, "ph": False, "rt": ATTIC})
        begun = self.clock()
        while self.clock() - begun < LATE:
            if self.b.phase() != "LIVE":
                raise Unproven(f"the drop-in ended after {self.clock() - begun:.0f} s: {self.b.calling().get('ended')}")
            self.b.app.pause(5)
        self.a.tell("hangup")

        def both():
            words = self.shown()
            return words if self.of_door(words) and any(DINNER.lower() in w.lower() for w in words) else None
        seen = self.until(both, 8)
        picture = f"launcher-b/{self.b.app.photo('after a long drop-in')}"
        if not seen:
            raise Fault(f"after {LATE:.0f} s the door and the dinner are not told together: {self.shown()[:12]} [{picture}]")
        if self.card(seen):
            raise Fault(f"after {LATE:.0f} s the card says somebody is at the door [{picture}]")
        came = self.clock()
        while self.clock() - came < STAYS - 2:          # one look takes a second or two
            if not both():
                raise Fault(f"told for {self.clock() - came:.0f} s only, not {STAYS:.0f} [{picture}]")
            self.b.app.pause(1)
        return f"{[w for w in seen if self.of_door([w]) or DINNER.lower() in w.lower()][:4]}, for {STAYS:.0f} s [{picture}]"

    # ---- the small Portal ----

    pictures = False

    def quiet(self) -> None:
        """The emulators have no camera: the launcher sends its own moving picture instead. It forgets that with every start."""
        super().quiet()
        if self.pictures:
            for room in (self.a, self.b):
                room.frames(True)

    def small(self) -> None:
        """B is a small Portal, upright, with large letters, before its launcher starts."""
        self.pictures = True
        self.fresh()
        if self.b.app.size != "upright":
            self.b.app.stop()
            self.b.app.set_size("upright", 1.3)
            self.quiet()

    def whole(self, where: str, labels: tuple, told=None) -> str:
        """Every button can be hit and lies over no other one; the line for the door, if there is one, over none of them."""
        screen = self.screen(self.b)
        picture = f"launcher-b/{self.b.app.photo(where)}"
        self.results.note("LOOK", next(n for n in self.results.plan if n.endswith(where)), f"every word, button and picture whole? {picture}")
        if self.card(screen.texts) or self.covered():
            raise Fault(f"{where}: the card for the door lies over the page [{picture}]")
        if missing := [label for label in labels if not screen.buttons("", matches=lambda text: text.startswith(label))]:
            raise Fault(f"{where}: {missing} cannot be reached: {screen.texts[:16]} [{picture}]")
        boxes = {n.box: n.text or n.desc for n in screen.nodes if n.clickable and not n.box.empty and n.box.width < self.b.app.display.width}
        finger = FINGER * SCREENS[self.b.app.size][2] / 160
        if thin := {word: box for box, word in boxes.items() if min(box.width, box.height) < finger}:
            raise Fault(f"{where}: too small for a finger: {thin} [{picture}]")
        pairs = [(a, b) for a in boxes for b in boxes if a < b and a.overlap(b) and not a.inside(b) and not b.inside(a)]
        if pairs:
            raise Fault(f"{where}: one lies over the other: {pairs} [{picture}]")
        if told:
            lines = [n for n in screen.nodes if not n.box.empty and self.of_door([n.text])]
            if not lines:
                raise Fault(f"{where}: nothing tells of the door: {screen.texts[:16]} [{picture}]")
            if over := [boxes[box] for box in boxes for n in lines if n.box.overlap(box) and not n.box.inside(box)]:
                raise Fault(f"{where}: the line for the door lies over {over} [{picture}]")
        return f"{where}: {len(boxes)} buttons, all whole [{picture}]"

    def small_call(self) -> str:
        for room in (self.a, self.b):
            self.helper(room)
        self.hear()
        self.small()
        self.answered(self.a, self.b, video=True)
        self.b.app.pause(3)
        return self.whole("call", ("Mute", "Camera", "End"))

    def small_drop_in(self) -> str:
        self.small()
        self.drops_in(self.b)
        self.b.app.pause(3)
        return self.whole("drop-in", ("Keep going", "End"))

    def small_door(self) -> str:
        if self.b.phase() != "LIVE":
            raise Unproven("the drop-in is over")
        self.rings()
        self.b.app.pause(2)
        return self.whole("drop-in-and-the-door", ("Keep going", "End"), told=True)
