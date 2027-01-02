# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""The end of a broadcast, as the Portal that listens to it learns of it: somebody taps Stop, leaves the page, or the screen goes off. Each time
it should be told that it is over, and not try to come back. Afterwards both can do it again, without a new start."""
import re

from listen import SOUND
from power import LOST, SOON, UNITS, PowerTest, opened_ago
from results import Fault, Unproven

NAMES = {"duo-goodbye": ("duo-goodbye/stop", "duo-goodbye/another-page", "duo-goodbye/screen-off")}
ENDED = "ended its broadcast"
TOLD = 8.0                  # s: so long it may take until the listener says it
MINUTE = 60.0
PORT = 8724                 # where a broadcast is listened to


def tries(table: str) -> int:
    """How often a connection to a broadcast was begun, in "iptables -L OUTPUT -v -x -n"."""
    counts = [int(line.split()[0]) for line in table.splitlines() if f"dpt:{PORT}" in line]
    if not counts:
        raise Unproven(f"nothing counts the connections: {table[:200]}")
    return sum(counts)


def ended_ago(appops: str) -> float:
    """Seconds since the microphone was closed, in "cmd appops get ... RECORD_AUDIO": how long ago it was opened, less how long it was open."""
    found = re.search(r"; duration=\+((?:\d+(?:ms|[dhms]))+)", appops)
    if not found:
        raise Unproven(f"Android does not say how long the microphone was open: {appops[:160]}")
    return opened_ago(appops) - sum(int(number) * UNITS[unit] for number, unit in re.findall(r"(\d+)(ms|[dhms])", found[1]))


class GoodbyeTest(PowerTest):
    def run(self, part: str) -> None:
        for room in (self.a, self.b):
            self.helper(room)
        self.hear()
        self.a.app.device.shell(f"iptables -I OUTPUT -p tcp --dport {PORT} --syn")       # counts only
        works = (lambda: self.ends("Stop", lambda: self.b.app.press("Stop broadcasting")),
                 lambda: self.ends("another page", lambda: self.b.app.press("Timers")), lambda: self.ends("the screen goes off", self.press_key))
        try:
            self.results.group(f"{part}/", lambda: self.each(NAMES[part], works))
        finally:
            self.line.path.unlink(missing_ok=True)

    def connections(self) -> int:
        return tries(self.a.app.device.shell("iptables -L OUTPUT -v -x -n"))

    def closing(self, begun: float):
        """Seconds from `begun` until B's microphone was closed, by Android's own record: asking may take longer than the closing."""
        if not self.until(lambda: not self.microphone(self.b), 20):
            return None
        asked = self.clock()
        told = self.b.app.device.shell("cmd appops get com.immortal.launcher.debug RECORD_AUDIO", must=False)
        return max(0.0, asked - begun - ended_ago(told))

    def says(self) -> list:
        return [text for text in self.a.app.look().texts if ENDED in text or LOST in text]

    def ends(self, how: str, act) -> str:
        before = self.connections()
        self.broadcasts()
        if self.connections() <= before:
            raise Unproven("the listener's connection was not counted")
        act()
        begun, wrong = self.clock(), []
        closed = self.closing(begun)
        if closed is None or closed > SOON:
            wrong.append(f"{self.b.name}'s microphone is open for {'longer than 20' if closed is None else f'{closed:.1f}'} s")
        said = self.until(self.says, TOLD) or []
        # with a dark screen for a minute the emulator turns its Wi-Fi off; and nobody has to touch the page for what follows
        self.b.app.device.shell("input keyevent KEYCODE_WAKEUP")
        first, heard = self.connections(), {text for text in said}
        while self.clock() - begun < MINUTE:
            heard.update(self.says())
            self.a.app.pause(3)
        again = self.connections() - first
        picture = self.pictures_of(f"after {how}")
        if not any(ENDED in text for text in said):
            wrong.append(f"{self.a.name} is not told that it is over, it says {said}")
        if any(LOST in text for text in heard):
            wrong.append(f"{self.a.name} takes it for a lost connection")
        if again:
            wrong.append(f"{self.a.name} tries {again} times within a minute to come back")
        words = f"{how}: microphone closed after {'-' if closed is None else f'{closed:.1f}'} s; {self.a.name} says {sorted(heard)}, {again} new connections in a minute"
        try:
            words = f"{words}; {self.once_more()}"
        except Unproven as error:
            wrong.append(f"and then it does not work again: {error}")
        if wrong:
            raise Fault(f"{'; '.join(wrong)}. {words} [{picture}]")
        return f"{words} [{picture}]"

    def once_more(self) -> str:
        """Nobody starts a launcher anew: B broadcasts again, and A listens again."""
        a, b = self.a.app, self.b.app
        b.device.shell("input keyevent KEYCODE_WAKEUP")
        b.pause(1)
        self.tool(self.b, "Intercom", "Broadcast this room")
        b.press("Start broadcasting")
        b.wait("the broadcast", lambda s: s.has("Stop broadcasting"), 10)
        if a.look().has("Stop listening"):                  # it still tries to come back
            a.press("Stop listening")
        a.tap(a.seek("“Listen” below the address", lambda s: self.below(s) or a.button(s, "Listen again")))
        a.wait(f"“Listening to {self.b.wifi}”", lambda s: s.has(f"Listening to {self.b.wifi}"), 12)
        sound = self.arrives()
        if sound < SOUND or not self.microphone(self.b):
            raise Unproven(f"{sound:.0f} bytes a second reach {self.a.name}")
        return f"broadcast and heard once more, {sound:.0f} bytes a second"
