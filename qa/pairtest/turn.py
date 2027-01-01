# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""The small Portal is turned, as Android itself turns it: nothing but the rotation changes. The launcher starts when the screen is small
already, so that it never sees another size. The last check does change the size: older launchers end there, and if that is not seen on
them, the checks before it prove nothing."""
from device import PACKAGE
from duo import DuoTest
from results import Fault, Unproven

NAMES = {"duo-turn": ("duo-turn/on-home", "duo-turn/in-tools", "duo-turn/lamp-open", "duo-turn/to-the-large-size")}
TURNS = 10
EACH = 5.0                  # seconds from one turn to the next
READY = 20.0                # the launcher prepares its tools in the background after the start
SIZES = ("1280x800", "800x1280")


class TurnTest(DuoTest):
    def run(self, part: str) -> None:
        try:
            self.results.group(f"{part}/", lambda: self.all(NAMES[part], (self.home, self.tools, self.lamp, self.large)))
        finally:
            self.line.path.unlink(missing_ok=True)

    def all(self, names: tuple, works: tuple) -> None:
        for name, work in zip(names, works):
            with self.results.check(name, go_on=True) as seen:
                seen.append(work())

    def begin(self, tab: str) -> None:
        app = self.a.app
        app.stop()
        self.turn(0)
        app.set_size("small")
        app.home(tab)
        app.pause(READY)

    def turn(self, way: int) -> None:
        self.a.app.device.shell(f"settings put system accelerometer_rotation 0; settings put system user_rotation {way}")

    def state(self) -> tuple:
        """(process, how many crashes Android has noted, size of the screen as it is turned now)"""
        shell = self.a.app.device.shell
        crashes = shell("logcat -d -b crash | grep -c 'FATAL EXCEPTION'", must=False)
        size = shell("dumpsys window displays | grep -o 'cur=[0-9]*x[0-9]*' | head -n 1", must=False)
        return shell(f"pidof {PACKAGE}", must=False), int(crashes) if crashes.isdigit() else -1, size.removeprefix("cur=")

    def same(self, before: tuple, when: str) -> tuple:
        now = self.state()
        if now[:2] != before[:2]:
            said = self.a.app.device.shell("logcat -d -b crash -v raw | grep -A2 'FATAL EXCEPTION' | tail -n 1", must=False)
            raise Fault(f"the launcher ended {when}: process {before[0]} before, {now[0] or 'none'} now; {now[1] - before[1]} new crashes: {said[:200]}")
        return now

    def turned(self, where: str) -> str:
        before = self.state()
        if not before[0] or before[1] < 0 or before[2] != SIZES[0]:
            raise Unproven(f"not ready to be turned: {before}")
        try:
            for number in range(1, TURNS + 1):
                self.turn(number % 2)
                self.a.app.pause(EACH)
                now = self.same(before, f"{where}, at turn {number} of {TURNS}")
                if now[2] != SIZES[number % 2]:
                    raise Unproven(f"{where}, turn {number}: the screen is {now[2]}, not {SIZES[number % 2]}")
                if number == 1:
                    picture = self.a.app.photo(f"turned {where}")
        finally:
            self.turn(0)
        return f"{where}: {TURNS} turns between {SIZES[0]} and {SIZES[1]}, {EACH:.0f} s apart, always process {before[0]} and no crash [launcher/{picture}]"

    def home(self) -> str:
        self.begin("home")
        return self.turned("on Home")

    def tools(self) -> str:
        self.begin("tools")
        return self.turned("in Tools")

    def lamp(self) -> str:
        self.begin("tools")
        self.a.app.press("Lamp")
        self.a.app.pause(3)
        return self.turned("with Lamp open")

    def large(self) -> str:
        """Not a turn: no Portal does this by itself."""
        self.begin("home")
        before = self.state()
        self.a.app.set_size("plus")
        self.a.app.pause(EACH)
        self.same(before, "when the small screen became a large one")
        return f"still process {before[0]} after the small screen became a large one"
