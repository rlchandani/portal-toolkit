# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""How long a microphone stays open after the listener has gone in a way that the listened-to room may not hear of. This measures and does not
judge: listen.py has the limits. Every way is a part of its own, for it may take most of an hour."""
from listen import ListenTest
from results import Unproven

WAYS = ("another-tool", "line-cut", "launcher-ended")
NAMES = {f"duo-stays-{way}": (f"duo-stays-{way}/allowed", f"duo-stays-{way}/closes-after") for way in WAYS}
WATCH = 45 * 60.0           # s
EVERY = 2.0                 # s between two looks


class StaysTest(ListenTest):
    def run(self, part: str) -> None:
        self.way = part.removeprefix("duo-stays-")
        try:
            self.results.group(f"{part}/", lambda: self.all(NAMES[part], (self.allowed, self.measured)))
        finally:
            self.line.path.unlink(missing_ok=True)

    def goes(self) -> None:
        if self.way == "another-tool":
            self.other_tool()
        elif self.way == "line-cut":
            self.line_dead(True)
        else:
            self.a.app.stop()               # as an update or a crash ends it

    def measured(self) -> str:
        self.quiet()
        self.listens()
        self.a.app.pause(5)
        if not self.microphone(self.b) or self.windows(self.b) <= self.before:
            raise Unproven(f"it did not last until {self.a.name} goes: {self.told(self.b)}")
        self.goes()
        begun = self.clock()
        mic = banner = None
        try:
            while (at := self.clock() - begun) < WATCH and (mic is None or banner is None):
                if mic is None and not self.microphone(self.b):
                    self.a.app.pause(1)                         # one look can be wrong
                    mic = None if self.microphone(self.b) else at
                if banner is None and self.windows(self.b) <= self.before:
                    banner = at
                self.a.app.pause(EVERY)
        finally:
            if self.way == "line-cut":
                self.line_dead(False)
        picture = f"launcher-b/{self.b.app.photo('in the end')}"

        def said(moment) -> str:
            return f"still there after {WATCH / 60:.0f} min" if moment is None else f"after {moment:.0f} s"
        words = f"{self.a.name} goes by {self.way}: {self.b.name}'s microphone closes {said(mic)}, its banner {said(banner)}"
        self.results.note("REPORT", f"duo-stays-{self.way}/closes-after", f"{words} [{picture}]")
        return words
