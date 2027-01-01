# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""Somebody rings at the door while a Portal is in a call. The ring comes as it comes in a home, as a signed message of the household, here
from this machine. What the Portal shows is read beside its accessibility service, which shows the card; a picture of the card stays black,
for it may have the door's camera in it."""
import hashlib
import hmac
import json
import secrets
import socket

from duo import Room
from listen import ListenTest
from results import Fault, Unproven

NAMES = {"duo-doorbell": ("duo-doorbell/on-home", "duo-doorbell/while-it-rings", "duo-doorbell/after-the-ring", "duo-doorbell/during-a-drop-in",
                          "duo-doorbell/after-the-drop-in", "duo-doorbell/no-camera-in-a-call")}
PORT = 50122
CARD = "someone’s at the door"
WORDS = ("doorbell", "at the door")
SOON = 6.0                  # seconds until it is seen; one look takes more than one
STAYS = 12.0                # so long it is watched after a call; 15 s are promised, and a look takes some of them


def message(key: str, now: int, kind: str, body: dict, sender: str = "kit-front-door") -> bytes:
    """A signed message of the household, as the launchers send them to each other."""
    signed = "IMMORTAL_HH/1|" + json.dumps({"t": kind, "f": sender, "ts": now, "n": secrets.token_hex(12), "b": body}, separators=(",", ":"))
    return f"{signed}|{hmac.new(bytes.fromhex(key), signed.encode(), hashlib.sha256).hexdigest()}".encode()


class DoorbellTest(ListenTest):
    doors = 0

    def run(self, part: str) -> None:
        works = (self.on_home, self.while_it_rings, self.after_the_ring, self.during_a_drop_in, self.after_the_drop_in, self.no_camera)
        try:
            self.results.group(f"{part}/", lambda: self.all(NAMES[part], works))
        finally:
            self.line.path.unlink(missing_ok=True)

    # ---- the door ----

    def rings(self, camera: str = "") -> None:
        """A new door every time: the same one is not told again within half a minute."""
        self.doors += 1
        ring = secrets.token_hex(8)
        body = {"i": ring, "k": "ring", "e": f"event.kit_door_{self.doors}", "c": camera, "r": "Hall", "age": 0}
        self.send(message(self.b.key, self.b.app.now()[0], "doorbell_alert", body))
        if not self.until(lambda: ring in json.dumps(self.b.has("doorbell")), SOON):
            raise Unproven(f"the ring at the door did not reach {self.b.name}")

    def send(self, wire: bytes) -> None:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as line:
            line.sendto(wire, (self.b.line, PORT))

    # ---- what the room shows ----

    def shown(self) -> list:
        """The words on B's screen, the window on top first; what lies under a card that covers everything is not among them."""
        return [word for n in self.nodes(self.b) for word in (n.text, n.desc) if word]

    @staticmethod
    def card(words: list) -> bool:
        return any(w.lower() == CARD for w in words) and "Dismiss" in words

    @staticmethod
    def of_door(words: list) -> list:
        return [w for w in words if any(part in w.lower() for part in WORDS)]

    def dismissed(self) -> None:
        """A card that is still up would come back after the next start."""
        box = next((n.box for n in self.nodes(self.b) if n.text == "Dismiss" and not n.box.empty), None)
        if box:
            self.b.app.device.shell("input tap {} {}".format(*box.center))
            self.b.app.pause(1)

    def fresh(self) -> None:
        for room in (self.a, self.b):
            room.end_call()
        self.dismissed()
        self.quiet()

    def page_stays(self, where: str, buttons: tuple) -> str:
        """The call's page is not covered, and it tells of the door."""
        seen = self.until(lambda: (words := self.shown()) and self.of_door(words) and words, SOON) or self.shown()
        picture = f"launcher-b/{self.b.app.photo('door ' + where)}"
        if self.card(seen) or self.covered():
            raise Fault(f"{where}, the card lies over the whole page: {seen[:6]} [{picture}]")
        gone = [b for b in buttons if not any(b in w for w in seen)]
        if gone:
            raise Fault(f"{where}, {gone} cannot be reached: {seen[:12]} [{picture}]")
        if not self.of_door(seen):
            raise Fault(f"{where}, nothing on the page tells of the door: {seen[:12]} [{picture}]")
        return f"{where}: {self.of_door(seen)}, and {', '.join(buttons)} can be reached [{picture}]"

    def comes_after(self, what: str) -> str:
        """Once the call is over the door is told for some time, as a card or in a note."""
        begun = self.clock()
        first = self.until(lambda: self.of_door(self.shown()), SOON)
        if not first:
            raise Fault(f"after {what} nothing tells of the door: {self.shown()[:10]}")
        came = self.clock()
        while self.clock() - came < STAYS:
            if not self.of_door(self.shown()):
                raise Fault(f"after {what} the door was told for {self.clock() - came:.0f} s only, not {STAYS:.0f}")
            self.b.app.pause(1)
        return f"after {what}: {first[:2]}, {came - begun:.1f} s later, for {STAYS:.0f} s at least"

    # ---- steps ----

    def on_home(self) -> str:
        """Not about a call: the card, its camera button, and that both are found by this test."""
        for room in (self.a, self.b):
            self.helper(room)
        self.hear()
        self.quiet()
        if self.covered():
            raise Unproven("something covers Home before anybody rings")
        self.rings("camera.kit_door")
        if not self.until(lambda: self.card(self.shown()), SOON):
            raise Fault(f"no card on Home: {self.shown()[:10]}")
        if not self.covered():
            raise Unproven(f"the card is there, and Android's list of windows does not tell it: {self.told(self.b)}")
        seen = self.shown()
        if "Open camera" not in seen:
            raise Fault(f"the card on Home has no Open camera: {seen[:10]}")
        self.dismissed()
        if self.card(self.shown()):
            raise Fault("the card is still there after Dismiss")
        return f"{seen[:4]}, with Open camera; gone after Dismiss"

    def while_it_rings(self) -> str:
        self.fresh()
        self.a.ring(self.b)
        if not self.until(lambda: self.b.phase() == "RINGING", 8):
            raise Unproven(f"{self.b.name} does not ring")
        self.rings()
        try:
            return self.page_stays("while it rings", ("Answer", "Decline"))
        finally:
            self.rang = self.b.phase() == "RINGING"

    rang = False

    def after_the_ring(self) -> str:
        if not self.rang:
            raise Unproven(f"{self.b.name} did not ring any more")
        self.a.tell("hangup")
        return self.comes_after("the ring")

    def drops_in(self, asked: Room) -> None:
        """B lets A drop in without asking; A taps the button in the list of rooms."""
        caller = asked.knows(self.a).get("id")
        if not caller:
            raise Unproven(f"{asked.name} does not know {self.a.name}")
        asked.app.stop()
        asked.app.write_prefs("hearthpane_calling", {"dropInsOn": True, "dropInRooms": f"{caller}:c"})
        self.quiet()
        self.a.app.start("CallsActivity")
        label = f"Drop in {asked.name}"
        self.a.app.wait(f"“{label}”", lambda s: self.a.app.button(s, label), 20)
        self.a.app.press(label)
        if not self.until(lambda: self.a.phase() == self.b.phase() == "LIVE", 25):
            raise Unproven(f"the drop-in did not connect: {[room.phase() or room.calling().get('ended') for room in (self.a, self.b)]}")

    def during_a_drop_in(self) -> str:
        self.fresh()
        self.drops_in(self.b)
        words = self.shown()
        if not any("Drop-in from" in w for w in words):
            raise Unproven(f"{self.b.name} does not show the drop-in: {words[:10]}")
        self.rings()
        self.rang_in = True
        return self.page_stays("during a drop-in", ("End", "Drop-in from"))

    rang_in = False

    def after_the_drop_in(self) -> str:
        if not self.rang_in:
            raise Unproven("nobody rang at the door during the drop-in")
        self.must_be_live()
        self.a.tell("hangup")
        return self.comes_after("the drop-in")

    def no_camera(self) -> str:
        self.fresh()
        self.answered(self.a, self.b)
        self.b.app.pause(2)
        self.rings("camera.kit_door")
        seen = self.until(lambda: (words := self.shown()) and self.of_door(words) and words, SOON)
        if not seen:
            raise Fault(f"in a call nothing tells of the door: {self.shown()[:10]}")
        if "Open camera" in seen:
            raise Fault(f"in a call the door offers Open camera: {seen[:10]}")
        return f"in a call: {self.of_door(seen)}, without Open camera"
