# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""Two launchers in one made-up household that really hear and call each other, each on an emulator of its own (run.sh). Household messages
are signed broadcasts on UDP 50122, the offer goes to TCP 8723, sound and picture straight between the two: so both have a network card on
one line of the runner, and an address of their own on the emulator's Wi-Fi, which is the only kind WebRTC offers. No phone here."""
import secrets
import time

import household
from connect import SOUND_EACH_SECOND, Line
from device import PACKAGE
from portal import Portal
from results import Fault, Unproven

NAMES = {"duo-call": ("duo-call/hear-each-other", "duo-call/connected", "duo-call/sound", "duo-call/ended-there", "duo-call/called-back",
                      "duo-call/ended-here")}
SAME = "10.0.2.16"              # what every emulator's Wi-Fi gives its Android
EVERYBODY = "255.255.255.255"
LISTEN = 5.0


class Room(Portal):
    """One of the two Portals."""
    def __init__(self, app, name: str, wire: str, line: str, wifi: str):
        super().__init__(app)
        self.name, self.wire, self.line, self.wifi, self.card = name, wire, line, wifi, ""
        self.key = ""

    def address(self) -> None:
        shell = self.app.device.shell
        found = shell(f"grep -l {self.wire} /sys/class/net/*/address", must=False).split("/")
        if len(found) < 5:
            raise Unproven(f"{self.name} has no card on the line between the two")
        self.card, self.shows_code = found[4], True
        # radio0 is the emulator's own way out, with the same address in both: the launcher must not take it for its own
        shell(f"ip link set radio0 down; ip link set {self.card} up; ip addr add {self.line}/24 dev {self.card}; "
              "ip rule add to 192.168.77.0/24 lookup main pref 500", must=False)

    def fresh(self, people: tuple = household.PEOPLE) -> None:
        app = self.app
        app.stop()
        now, _ = app.now()
        self.fleet.seed()
        app.write_prefs("fleet_agent", {"enabled": True, "token": self.fleet.token, "name": self.name})
        if self.key:                # else a phone brings it (trio.py)
            app.write_prefs("immortal_household", {"k": self.key})
        app.write_prefs("hearthpane_whos_there", household.prefs(now))
        app.write_prefs("immortal_chime", {"quiet_hours_on": False})
        self.people(people, now)

    def join(self, other: "Room") -> str:
        """Its own address on the Wi-Fi, and the way to the other one and to everybody over the line. There is no other way out."""
        shell = self.app.device.shell
        user = shell(f"stat -c %u /data/data/{PACKAGE}")
        shell(f"iptables -I OUTPUT -m owner --uid-owner {user} ! -o lo -j REJECT")
        for place in (other.wifi, "192.168.77.0/24", EVERYBODY):
            shell(f"iptables -I OUTPUT -m owner --uid-owner {user} -d {place} -j ACCEPT")
        shell(f"ip6tables -I OUTPUT -m owner --uid-owner {user} ! -o lo -j REJECT")
        shell("svc wifi enable")
        if not self.until("Wi-Fi", lambda: f"inet {SAME}/" in shell("ip addr show wlan0", must=False), 30):
            raise Unproven(f"{self.name} has no Wi-Fi: {' '.join(shell('ip -o -4 addr show', must=False).split())}")
        gate = self.wifi.rpartition(".")[0] + ".2"
        shell(f"ip addr add {self.wifi}/24 dev wlan0; ip route add default via {gate} dev wlan0 onlink table wlan0 metric 9; "
              f"ip addr del {SAME}/24 dev wlan0; "
              f"ip route add {other.wifi}/32 via {other.line} dev {self.card} src {self.wifi} onlink table 77; "
              f"ip route add {EVERYBODY}/32 dev {self.card} src {self.wifi} scope link table 77; "
              f"ip rule add to {other.wifi}/32 lookup 77 pref 499; ip rule add to {EVERYBODY}/32 lookup 77 pref 498", must=False)
        self.app.pause(3)
        return " ".join(f"{self.name}: {shell('ip -o -4 addr show', must=False)}; {shell('ip route show table 77', must=False)}".split())

    # ---- calls ----

    def tell(self, action: str) -> None:
        self.told(action)

    def phase(self) -> str:
        return self.calling().get("call", {}).get("phase", "")

    def knows(self, other: "Room") -> dict:
        return next((room for room in self.calling().get("rooms", []) if room["name"] == other.name and room.get("addressKnown")), {})

    def ring(self, other: "Room", video: bool = False) -> None:
        room = self.knows(other)
        if not room:
            raise Unproven(f"{self.name} does not know {other.name}")
        self.call(room["id"], video)


def pair_of(app_a, app_b) -> tuple:
    a = Room(app_a, "Kit room", "02:15:b2:77:00:02", "192.168.77.2", "10.0.3.16")
    b = Room(app_b, "Kit den", "02:15:b2:77:00:03", "192.168.77.4", "10.0.4.16")
    a.key = b.key = secrets.token_hex(32)           # the household's key, as a phone would bring it to both; never printed
    return a, b


class DuoTest:
    clock, wall = staticmethod(time.monotonic), staticmethod(time.time)

    def __init__(self, a: Room, b: Room, results, out):
        self.a, self.b, self.results, self.line = a, b, results, Line(out / "line.pcap")

    def run(self, part: str) -> None:
        works = {"duo-call": (self.hear, self.connected, self.sound, self.ended_there, self.called_back, self.ended_here)}[part]
        try:
            self.results.group(f"{part}/", lambda: self.all(NAMES[part], works))
        finally:
            self.line.path.unlink(missing_ok=True)

    def all(self, names: tuple, works: tuple) -> None:
        for number, (name, work) in enumerate(zip(names, works)):
            with self.results.check(name, go_on=number > 0) as seen:
                told = work()
                if told:
                    seen.append(told)

    def until(self, find, seconds: float):
        end = self.clock() + seconds
        while not (found := find()) and self.clock() < end:
            self.a.app.pause(0.2)
        return found

    # ---- a call ----

    def hear(self) -> str:
        """Each has heard the other's signed hello, with its address."""
        for room in (self.a, self.b):
            room.tell("announce")
        if not self.until(lambda: self.a.knows(self.b) and self.b.knows(self.a), 30):
            heard = {room.name: [(r["name"], r["presence"], r.get("addressKnown")) for r in room.calling().get("rooms", [])] for room in (self.a, self.b)}
            raise Unproven(f"they do not hear each other: {heard}; on the line: {self.line.everything()}")
        return f"{self.a.name}: {self.a.knows(self.b)['presence']}; {self.b.name}: {self.b.knows(self.a)['presence']}"

    def answered(self, caller: Room, called: Room, video: bool = False) -> str:
        for room in (caller, called):
            room.end_call()
        caller.app.pause(1)
        rang = self.clock()
        caller.ring(called, video)
        if not self.until(lambda: called.phase() == "RINGING", 8):
            raise Fault(f"{called.name} does not ring: {called.calling().get('ended')}; {caller.name}: {caller.calling().get('ended') or caller.phase()}")
        rang, begun = self.clock() - rang, self.clock()
        called.accept()
        if not self.until(lambda: caller.phase() == called.phase() == "LIVE", 16):
            states = {room.name: room.phase() or room.calling().get("ended") for room in (caller, called)}
            raise Fault(f"not connected: {states}; on the line: {self.line.everything()}")
        return f"{called.name} rings after {rang:.1f} s, both connected {self.clock() - begun:.1f} s after it was answered"

    def connected(self) -> str:
        told = self.answered(self.a, self.b)
        self.a.app.pause(20)                        # longer than either waits for a connection
        if not self.a.phase() == self.b.phase() == "LIVE":
            raise Fault(f"{told}, but not any more after 20 s")
        self.results.note("LOOK", "duo-call/connected", f"launcher/{self.a.app.photo('connected')}, launcher-b/{self.b.app.photo('connected')}")
        return f"{told}, still after 20 s"

    def must_be_live(self) -> None:
        if not self.a.phase() == self.b.phase() == "LIVE":
            raise Unproven("no connected call to look at")

    def flows(self) -> dict:
        begun = self.wall()
        self.a.app.pause(LISTEN)
        return {room.name: round(len(self.line.media(begun, room.wifi)) / LISTEN) for room in (self.a, self.b)}

    def sound(self) -> str:
        self.must_be_live()
        each = self.flows()
        if min(each.values()) < SOUND_EACH_SECOND:
            raise Fault(f"too few packets with sound each second: {each}")
        return f"packets each second from {each}"

    def ends(self, who: Room, other: Room) -> str:
        self.must_be_live()
        begun = self.clock()
        who.tell("hangup")
        ended = self.until(lambda: other.calling().get("ended"), 8)
        if not ended or ended["reason"] != "HUNG_UP" or other.phase() or who.phase():
            raise Fault(f"{who.name} hung up; {other.name} has {ended or other.phase()}")
        took = self.clock() - begun
        self.a.app.pause(1.5)
        if any((left := self.flows()).values()):
            raise Fault(f"the call is over, but sound still flows: {left}")
        return f"{other.name} knows it after {took:.1f} s; nothing is sent any more"

    def ended_there(self) -> str:
        return self.ends(self.b, self.a)

    def called_back(self) -> str:
        return self.answered(self.b, self.a)

    def ended_here(self) -> str:
        return self.ends(self.b, self.a)
