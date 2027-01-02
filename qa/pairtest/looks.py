# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""Pictures of a connected video call in every size: with the camera on and off, while somebody is added, and a drop-in from a room with a
long name. That all buttons are there, whole, and no word lies over another is measured; whether a word is cut with “…” is for the eye."""
from device import SCREENS
from longer import LongerTest
from results import Fault, Unproven

CALLS = tuple((size, scale) for size in ("upright", "small") for scale in (1.0, 1.1, 1.3)) + (("plus", 1.0),)
ADDS = (("plus", 1.0), ("small", 1.0))
ROOMS = {20: "Kit room of 20 chars", 28: "Kit room of twenty-eight, so"}
NAMES = {"duo-looks": (*(f"duo-looks/call-{size}-{scale}" for size, scale in CALLS), *(f"duo-looks/add-{size}-{scale}" for size, scale in ADDS),
                       *(f"duo-looks/drop-in-from-{length}" for length in ROOMS))}
WORDS = ("Mute", "Unmute", "Camera off", "Camera on", "Auto frame", "To phone", "Volume", "Add person", "End",       # under the buttons
         "Nobody can see you")                          # in the own picture, above its label
GAP = 4                                                 # dp between two words side by side, else they read as one


def close(one, other, gap: float) -> bool:
    """In one line with less than `gap` between them, or one over the other."""
    return (min(one.bottom, other.bottom) - max(one.top, other.top) > 2 and
            max(one.left, other.left) - min(one.right, other.right) < gap)


class LooksTest(LongerTest):
    pictures = True                                     # there is no camera: the launcher's own moving picture

    def run(self, part: str) -> None:
        works = (*(lambda at=at: self.call(*at) for at in CALLS), *(lambda at=at: self.adds(*at) for at in ADDS),
                 *(lambda length=length: self.drop_in(length) for length in ROOMS))
        for room in (self.a, self.b):
            self.helper(room)
        try:
            self.results.group(f"{part}/", lambda: self.each(NAMES[part], works))
        finally:
            self.line.path.unlink(missing_ok=True)

    def each(self, names: tuple, works: tuple) -> None:
        for name, work in zip(names, works):            # none needs the one before
            with self.results.check(name, go_on=True) as seen:
                seen.append(work())

    def begins(self, size: str, scale: float, name: str = "") -> None:
        """B is of this size, and A has this name, before the launchers start. One that is stopped cannot end its call any more."""
        for room in (self.a, self.b):
            room.end_call()
        if (self.b.app.size, self.b.app.scale) != (size, scale):
            self.b.app.stop()
            self.b.app.set_size(size, scale)
        if name:
            self.called(name)
        self.quiet()

    def apart(self, where: str) -> str:
        """The words under the buttons: none over another one, each on the screen."""
        words = [n for n in self.screen(self.b).nodes if n.text in WORDS and not n.box.empty]
        if len(words) < 5:
            raise Unproven(f"{where}: only {[n.text for n in words]} can be measured")
        gap = GAP * SCREENS[self.b.app.size][2] / 160
        pairs = [(a, b) for i, a in enumerate(words) for b in words[i + 1:] if a.text != b.text and close(a.box, b.box, gap)]
        # fields of one width side by side: each word stands somewhere in its own, and how far apart they are only the picture shows
        fields = [(a.text, b.text) for a, b in pairs if abs(a.box.width - b.box.width) <= 1 and not a.box.overlap(b.box)]
        if fields:
            self.results.note("LOOK", self.results.plan[0], f"{where}: are these words apart? {fields} launcher-b/{self.b.app.photo(where)}")
        if near := [(a.text, b.text) for a, b in pairs if (a.text, b.text) not in fields]:
            raise Fault(f"{where}: one word lies over the other, or less than {GAP} dp beside it: {near} [launcher-b/{self.b.app.photo(where)}]")
        if out := [n.text for n in words if not n.box.inside(self.b.app.display)]:
            raise Fault(f"{where}: not whole on the screen: {out} [launcher-b/{self.b.app.photo(where)}]")
        return f"{len(words)} words apart"

    def call(self, size: str, scale: float) -> str:
        self.begins(size, scale)
        self.answered(self.a, self.b, video=True)
        self.b.app.pause(4)
        where = f"call-{size}-{scale}"
        told = [self.whole(where, ("Mute", "Camera off", "Add person", "End")), self.apart(where)]
        self.b.tell("camera&on=0")
        self.b.app.wait("“Camera on”", lambda s: s.has("Camera on"), 8)
        self.b.app.pause(2)
        told.append(f"camera off: {self.apart(where + ', camera off')} [launcher-b/{self.b.app.photo(where + ' camera off')}]")
        if self.b.phase() != "LIVE":
            raise Unproven(f"{where}: the call is over: {self.b.calling().get('ended')}")
        return "; ".join(told)

    def adds(self, size: str, scale: float) -> str:
        self.begins(size, scale)
        self.answered(self.a, self.b, video=True)
        self.b.app.pause(2)
        before = set(self.b.app.look().texts)
        self.b.app.press("Add person")
        self.b.app.pause(2)
        picture = f"launcher-b/{self.b.app.photo(f'add {size} {scale}')}"
        new = [text for text in self.b.app.look().texts if text not in before]
        if len(new) < 2:
            raise Unproven(f"“Add person” opens nothing: {new} [{picture}]")
        self.results.note("LOOK", f"duo-looks/add-{size}-{scale}", f"every word whole? {picture}")
        return f"shows {new[:6]} [{picture}]"

    def drop_in(self, length: int) -> str:
        """The big Portal with large letters, and the long name of the room that drops in."""
        self.begins("plus", 1.3, ROOMS[length])
        self.drops_in(self.b)
        self.b.app.pause(3)
        return self.whole(f"drop-in-from-{length}", ("Keep going", "End"))
