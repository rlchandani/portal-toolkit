# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""A call that is dialled on the Portal itself, with taps as a person's, and what its page says when nothing comes of it: declined, not
answered, nobody there, taken back, and ended by the other side. Afterwards no microphone is open."""
from device import SCREENS
from listen import ListenTest
from results import Fault, Unproven

FITS = {f"duo-dialled/declined-{size}-{scale}": (size, scale) for size in ("upright", "small") for scale in (1.0, 1.3)}
NAMES = {"duo-dialled": ("duo-dialled/declined-plus-1.0", *FITS, "duo-dialled/not-answered", "duo-dialled/other-portal-is-off", "duo-dialled/taken-back",
                         "duo-dialled/ended-by-the-other-side")}
COUNTS = ("Closing in ", "Closes by itself")      # what is seen, and what a screen reader says
RINGS, FINGER = 45.0, 48


class DialledTest(ListenTest):
    def run(self, part: str) -> None:
        declined = [lambda look=look: self.declined(*look) for look in (("plus", 1.0), *FITS.values())]
        try:
            self.results.group(f"{part}/", lambda: self.all(NAMES[part], (*declined, self.not_answered, self.off, self.taken_back, self.ended_there)))
        finally:
            self.line.path.unlink(missing_ok=True)

    def all(self, names: tuple, works: tuple) -> None:
        for name, work in zip(names, works):            # none needs the one before
            with self.results.check(name, go_on=True) as seen:
                seen.append(work())

    # ---- steps ----

    def begin(self, size: str = "plus", scale: float = 1.0) -> None:
        for room in (self.a, self.b):
            room.end_call()
        if (self.a.app.size, self.a.app.scale) != (size, scale):
            self.a.app.stop()
            self.a.app.set_size(size, scale)
        self.quiet()                                    # starts both, and waits until they hear each other
        for room in (self.a, self.b):
            room.frames(True)                           # no camera in an emulator; else the page would speak of that

    def dial(self) -> None:
        self.a.app.start("CallsActivity", "--es tab rooms")
        self.a.app.press(f"Video call {self.b.name}")

    def rung(self) -> None:
        self.dial()
        if not self.until(lambda: self.b.phase() == "RINGING", 10):
            raise Fault(f"dialled on {self.a.name}, and {self.b.name} does not ring: {self.a.calling().get('ended') or self.a.phase()}")

    def page(self, title: str, seconds: float = 8):
        return self.a.app.wait(f"“{title}”", lambda s: s.has(title) and s, seconds, fault=True)

    def buttons(self, screen, labels: tuple, picture: str) -> str:
        """Each is there once, whole, and over none of the others."""
        app, boxes = self.a.app, {}
        for label in labels:
            found = screen.buttons(label)
            if len(found) != 1:
                raise Fault(f"“{label}” is there {len(found)} times: {screen.texts[:12]} [{picture}]")
            boxes[label] = found[0]
        finger = FINGER * SCREENS[app.size][2] / 160
        if bad := [word for word, box in boxes.items() if min(box.width, box.height) < finger or not box.inside(app.display)]:
            raise Fault(f"too small for a finger, or not whole on the screen: {bad} [{picture}]")
        words = list(boxes)
        if over := [(a, b) for i, a in enumerate(words) for b in words[i + 1:] if boxes[a].overlap(boxes[b])]:
            raise Fault(f"one lies over the other: {over} [{picture}]")
        return f"{', '.join(labels)} whole"

    def nobody_records(self) -> None:
        self.a.app.pause(1)
        if open_ := [room.name for room in (self.a, self.b) if self.microphone(room)]:
            raise Fault(f"the call is over, and the microphone is open in {open_}")

    # ---- how it ends ----

    def declined(self, size: str, scale: float) -> str:
        self.begin(size, scale)
        self.rung()
        self.b.app.press("Decline")
        screen = self.page(f"{self.b.name} can’t talk right now")
        picture = f"launcher/{self.a.app.photo(f'declined {size} {scale}')}"
        if not any(screen.starting(words) for words in COUNTS):
            raise Unproven(f"no countdown is found where there is one, so its absence after an error would say nothing: {screen.texts[:12]} [{picture}]")
        told = self.buttons(screen, ("Try again", "Message" if size == "upright" else "Leave a message", "Close"), picture)
        self.results.note("LOOK", f"duo-dialled/declined-{size}-{scale}", f"every word whole, no “…”? {picture}")
        self.nobody_records()
        return f"{told} [{picture}]"

    def not_answered(self) -> str:
        self.begin()
        self.rung()
        begun = self.clock()
        screen = self.page(f"{self.b.name} didn’t answer", RINGS + 15)
        took, picture = self.clock() - begun, f"launcher/{self.a.app.photo('not answered')}"
        if took < RINGS - 8:
            raise Fault(f"it rang for {took:.0f} s only [{picture}]")
        if self.b.phase():
            raise Fault(f"{self.b.name} still rings: {self.b.phase()}")
        told = self.buttons(screen, ("Try again", "Leave a message", "Close"), picture)
        self.nobody_records()
        return f"after {took:.0f} s; {told}; {self.b.name} has stopped ringing [{picture}]"

    def off(self) -> str:
        """The other launcher is not running. It is told, and stays there to be read."""
        self.begin()
        self.b.app.stop()
        try:
            self.dial()
            self.page("Their Portal is offline", 12)
            picture = f"launcher/{self.a.app.photo('other one is off')}"
            for wait in (0, 12):
                self.a.app.pause(wait)
                screen = self.a.app.look()
                if not screen.has("Their Portal is offline"):
                    raise Fault(f"the page closes too soon to be read [{picture}]")
                if any(screen.starting(words) for words in COUNTS):
                    raise Fault(f"after an error it counts down [{picture}]")
        finally:
            self.b.app.home()
            self.b.fleet.connect()
        return f"told, no countdown, still there after 12 s [{picture}]"

    def taken_back(self) -> str:
        self.begin()
        self.rung()
        self.a.app.press("Cancel")
        begun = self.clock()
        if not self.until(lambda: not self.b.phase(), 5):
            raise Fault(f"{self.a.name} took it back, and {self.b.name} still rings")
        took = self.clock() - begun
        if self.a.phase():
            raise Fault(f"{self.a.name} took it back and is still calling: {self.a.phase()}")
        self.nobody_records()
        return f"{self.b.name} stops ringing {took:.1f} s later"

    def ended_there(self) -> str:
        """Answered with a tap, and ended with a tap on the Portal that was called."""
        self.begin()
        self.rung()
        self.b.app.press("Answer")
        if not self.until(lambda: self.a.phase() == self.b.phase() == "LIVE", 16):
            raise Unproven(f"not connected: {[room.phase() or room.calling().get('ended') for room in (self.a, self.b)]}")
        self.a.app.pause(3)
        self.b.app.press("End call")                    # its word is “End”; this is its name
        self.page(f"Call with {self.b.name} ended", 6)
        picture = f"launcher/{self.a.app.photo('ended there')}"
        self.nobody_records()
        return f"{self.a.name} says that the call has ended; no microphone is open [{picture}]"
