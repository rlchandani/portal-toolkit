# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""Does the phone app find the Portal by itself on the line between the two emulators (run.sh)? A test of a Portal that changes its address
needs that, and Android may search only on networks that it runs itself. Each step is told on its own, so that a "no" says where it stops."""
import re
from pathlib import Path

from connect import Line, packets
from pairtest import PairTest
from portal import NAME, PHONE_WIFI
from results import Fault, Unproven

NAMES = {"nearby": ("nearby/portal-announces", "nearby/phone-asks-on-the-line", "nearby/app-lists-it", "nearby/opens-it")}
PORTAL, PHONE = "192.168.77.2", "192.168.77.4"
GROUP = "224.0.0.251"
SERVICE = b"_immortal-remote"


class NearbyTest(PairTest):
    def run(self, part: str) -> None:
        self.line = Line(Path(self.phone.out) / "line.pcap")
        try:
            self.results.group("nearby/", self.nearby)
        finally:
            self.line.path.unlink(missing_ok=True)

    def nearby(self) -> None:
        for name, work in zip(NAMES["nearby"], (self.announces, self.asks, self.lists, self.opens)):
            with self.results.check(name, go_on=True) as seen:
                told = work()
                if told:
                    seen.append(told)

    def asked_by(self, source: str) -> int:
        """Packets about our service to everybody, from this address."""
        raw = self.line.path.read_bytes() if self.line.path.is_file() else b""
        return sum(p[1] == source and p[2] == GROUP for p in packets(raw, SERVICE))

    def announces(self) -> str:
        self.phone.wifi()
        print(f"the phone's addresses: {self.phone.line()}", flush=True)
        self.portal.answers_names()
        self.phone.install(self.apks / "candidate.apk", fresh=True)
        self.phone.only_at_home()
        self.portal.fresh()                         # a new start: it announces itself again
        count = self.portal.until("its name", lambda: self.asked_by(PORTAL), 20)
        if not count:
            raise Unproven(f"the Portal's name does not come over the line; on it: {self.line.path.stat().st_size if self.line.path.is_file() else 0} bytes")
        return f"{count} packets with its service from {PORTAL}"

    def asks(self) -> str:
        phone = self.phone
        phone.open()
        phone.press("Add a Portal")
        phone.wait_for("Pair a Portal")
        phone.pause(12)
        told = phone.device.shell("dumpsys servicediscovery | head -n 80", must=False)
        print("dumpsys servicediscovery:", " | ".join(line.strip() for line in told.splitlines() if re.search(r"immortal|eth1|wlan0|iface|interface", line, re.I))[:1500],
              flush=True)
        count = self.asked_by(PHONE) + self.asked_by(PHONE_WIFI)
        if not count:
            raise Unproven(f"no question of the phone's Android reaches the line, neither from {PHONE} nor from {PHONE_WIFI}")
        return f"{count} packets about the service from the phone"

    def row(self, screen):
        return next((n for n in screen.nodes if NAME in n.text and not n.box.empty), None)

    def lists(self) -> str:
        found = self.phone.wait(f"“{NAME}” in the app's list", self.row, 15)
        return f"“{found.text}”; on the screen: {' | '.join(self.phone.look().texts)[:300]}"

    def opens(self) -> str:
        """What the app found leads to the Portal: its code pairs, with no address typed."""
        phone = self.phone
        phone.tap(self.phone.wait(f"“{NAME}”", self.row, 5).box)
        phone.pause(1)
        phone.pair(self.portal.pin(), address=False)
        phone.connected()
        where = phone.sessions()
        if f"http://{PORTAL}:8723" not in where.replace("\\/", "/"):
            raise Fault("it is connected, but not by the Portal's address on the line")
        return f"paired without typing an address, over http://{PORTAL}:8723"
