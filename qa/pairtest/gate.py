# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""The phone app talks only to a Portal that has shown that it is the right one. Read from the line between the two emulators, as in
address.py: to whom a request went, and whether a key was with it. Both apps are real; only the stranger is a few lines of Python.
"gate-seen" runs with an app from before this rule: there the stranger must get a key, or the recording proves nothing."""
import hashlib
import json
import re
import struct
import zlib
from pathlib import Path

from address import FIRST, SECOND, AddressTest, Neighbour
from pairtest import holding
from phone import INCOMING, PACKAGE
from portal import NAME
from portal import PACKAGE as LAUNCHER
from results import Fault, Unproven
from ring import LISTENS, SWITCH

WHEREIS = "/remote/whereis"
NAMES = {"gate": ("gate/pairs-over-the-line", "gate/proof-before-the-key", "gate/rings-a-closed-app", "gate/proof-again-after-new-wifi",
                  "gate/closed-app-and-a-stranger", "gate/open-app-and-a-stranger", "gate/shared-photo-waits", "gate/shared-photo-arrives", "gate/what-waited-arrives-at-home"),
         "gate-photo": ("gate-photo/pairs-over-the-line", "gate-photo/proof-before-the-key", "gate-photo/shared-photo-waits", "gate-photo/shared-photo-arrives"),
         "gate-old": ("gate-old/pairs-over-the-line", "gate-old/works-while-open", "gate-old/nothing-when-closed", "gate-old/says-update"),
         "gate-seen": ("gate-seen/pairs-over-the-line", "gate-seen/the-stranger-gets-a-key")}
RINGS = 3
RING_WITHIN = 4.0           # so long the Portal waits for a phone
WATCH = 90.0                # a closed app that listens asks again every few seconds, or every 25 when the Portal keeps the question
QUESTION = f"Is this your {NAME}?"
WAITS = "Pears"
PHOTO = "/storage/emulated/0/Pictures/kit-gate.png"    # by its full name: Android 13 doesn't scan what is named by way of /sdcard
SHARE_JOB = 0x5A4E          # ShareRetryJobService.JOB_ID


def phone_id(token: str) -> str:
    """CallSigner.phoneId"""
    return PHONE_PREFIX + hashlib.sha256(f"hearthpane-phone|{token}".encode()).hexdigest()[:PHONE_HEX]


PHONE_PREFIX, PHONE_HEX = "ph", 16


def picture() -> bytes:
    """A small PNG with a colour for each column."""
    def part(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    line = b"\0" + b"".join(bytes((x % 256, 90, 200 - x % 200)) for x in range(320))
    return b"\x89PNG\r\n\x1a\n" + part(b"IHDR", struct.pack(">IIBBBBB", 320, 240, 8, 2, 0, 0, 0)) + part(b"IDAT", zlib.compress(line * 240)) + part(b"IEND", b"")


class GateTest(AddressTest):
    neighbour = Neighbour
    works_of = {"gate": ("pairs", "proof_first", "rings_closed", "new_wifi", "stranger_closed", "stranger_open", "photo_waits", "photo_arrives", "arrives"),
                "gate-photo": ("pairs", "proof_first", "photo_waits", "photo_arrives"),
                "gate-old": ("pairs", "old_open", "old_closed", "old_says"),
                "gate-seen": ("pairs", "older_app")}

    def run(self, part: str) -> None:
        self.file, self.were, self.more = Path(self.phone.out) / "line.pcap", {FIRST}, []
        works = tuple(getattr(self, name) for name in self.works_of[part])
        try:
            self.results.group(f"{part}/", lambda: self.steps(NAMES[part], works))
        finally:
            self.stranger_goes()
            self.file.unlink(missing_ok=True)       # it has the keys of this run in it

    def steps(self, names: tuple, works: tuple) -> None:
        for number, (name, work) in enumerate(zip(names, works)):
            with self.results.check(name, go_on=number > 0) as seen:
                told = work()
                if told:
                    seen.append(told)

    # ---- helpers ----

    def to(self, address: str, since: float) -> list:
        return [a for a in self.asked(since) if a[1] == address]

    def proof_came_first(self, since: float, when: str) -> str:
        """Among the requests to the Portal since then: the question without a key, and only then one with a key."""
        seen = self.to(self.here, since)
        keyed = next((number for number, a in enumerate(seen) if a[3]), None)
        if keyed is None:
            raise Unproven(f"{when}: no request with a key was seen: {[a[2] for a in seen][:8]}")
        if not any(a[2] == WHEREIS and not a[3] for a in seen[:keyed]):
            raise Fault(f"{when}: a key went to {seen[keyed][2]} before the Portal was asked to prove itself")
        return f"{when}: asked first, the key {seen[keyed][0] - seen[0][0]:.1f} s later"

    def listens(self) -> None:
        """“Ring when closed” is on, and the app is closed."""
        phone = self.phone
        phone.bring()
        phone.page("This home", "Calls")
        on, box = phone.switch(SWITCH)
        if not on:
            phone.tap(box)
        phone.wait_for(LISTENS, 15, fault=True)
        phone.leave()
        phone.pause(5)

    def rings(self) -> str:
        token = next(one["token"] for one in json.loads(self.phone.sessions())["sessions"])
        took = []
        for _ in range(RINGS):
            begun = self.wall()
            self.portal.call(phone_id(token))
            while INCOMING not in self.phone.notices():
                if self.wall() - begun > 2 * RING_WITHIN:
                    raise Fault(f"the Portal called, and the closed app did not ring ({len(took)} of {RINGS} did)")
                self.phone.pause(0.2)
            took.append(self.wall() - begun)
            self.portal.end_call()
            self.phone.pause(3)
        return f"{RINGS} of {RINGS} calls rang, the slowest after {max(took):.1f} s"

    def stranger_comes(self):
        """The Portal goes to another address, and somebody else is at the one that the phone has saved."""
        self.move(SECOND)
        return self.neighbour(FIRST)

    def stranger_goes(self) -> None:
        if self.other:
            self.other.leave()
            self.other = None

    def stranger_got(self, since: float) -> list:
        seen = self.to(FIRST, since)
        if not any(a[2] == WHEREIS for a in seen):
            raise Unproven(f"the stranger was never asked who he is, so this proves nothing; what reached him: {sorted({a[2] for a in seen})[:8]}")
        return sorted({a[2] for a in seen if a[3]})

    # ---- a Portal that can prove itself ----

    def proof_first(self) -> str:
        begun = self.opened()
        self.phone.connected()
        self.phone.pause(3)
        return self.proof_came_first(begun, "after the app's start")

    def rings_closed(self) -> str:
        self.listens()
        return self.rings()

    def new_wifi(self) -> str:
        phone = self.phone
        phone.device.shell("svc wifi disable")
        phone.pause(8)
        begun = self.wall()
        phone.wifi()
        phone.join_names()
        phone.pause(40)
        return f"{self.proof_came_first(begun, 'with a new Wi-Fi')}; {self.rings()}"

    def stranger_closed(self) -> str:
        self.listens()
        self.other = self.stranger_comes()
        begun = self.wall()
        self.phone.pause(WATCH)
        if got := self.stranger_got(begun):
            raise Fault(f"behind a closed app the stranger got a key: {got[:6]}")
        return f"in {WATCH:.0f} s he was asked {len(self.to(FIRST, begun))} times who he is, and got no key"

    other = None

    def stranger_open(self) -> str:
        """The app is opened while he is there. It says so once; what the person adds meanwhile has to wait."""
        phone = self.phone
        self.other = self.other or self.stranger_comes()
        begun = self.opened()
        phone.wait_for(QUESTION, 45, fault=True)
        self.results.note("LOOK", "gate/open-app-and-a-stranger", phone.evidence("stranger question"))
        phone.press("Not now")
        phone.tab("List")
        phone.write(0, WAITS)
        phone.press("Add")
        phone.pause(30)
        if got := self.stranger_got(begun):
            raise Fault(f"the open app gave the stranger a key: {got[:6]}")
        if phone.look().has(QUESTION):
            raise Fault("after “Not now” it asks again")
        return "the person was told once, and he got no key"

    shared = False

    def photo_waits(self) -> str:
        """A photo is shared to the Portal from the phone's own pictures while the stranger is at its address."""
        phone = self.phone
        self.other = self.other or self.stranger_comes()
        shell, file = phone.device.shell, Path(phone.out) / "kit-gate.png"
        file.write_bytes(picture())
        shell("mkdir -p /sdcard/Pictures")
        phone.device.run("push", str(file), PHOTO)
        shell(f"content call --uri content://media --method scan_file --arg {PHOTO}", must=False)
        told = shell("content query --uri content://media/external/images/media --projection _id:_data", must=False)
        number = next((m[1] for m in re.finditer(r"_id=(\d+), _data=(\S+)", told) if m[2].endswith("/kit-gate.png")), None)
        if number is None:
            raise Unproven(f"the picture is not among the phone's pictures: {told[-200:]}")
        begun = self.wall()
        shared = f"content://media/external/images/media/{number}"
        # An app that shares hands over the right to read it. The shell does so only for the intent's data, and never as root, which it is here.
        shell(f"su 2000 am start -n {PACKAGE}/.share.ShareActivity -a android.intent.action.SEND -d {shared} -t image/png "
              f"--grant-read-uri-permission --eu android.intent.extra.STREAM {shared}")
        phone.wait_for("Send to Portal", 15)
        if shared not in shell("dumpsys activity permissions", must=False):
            raise Unproven("the app was given no right to read the picture, so it can't send it")
        phone.press(f"Send to {NAME}")
        phone.wait_for("Waiting to send", 40)
        self.shared = True
        phone.leave()
        phone.pause(3)
        self.run_share_job()                        # as Android does it, now and then
        phone.pause(15)
        if got := self.stranger_got(begun):
            raise Fault(f"with the photo the stranger got a key: {got[:6]}")
        return "it waits, and he got no key, also when Android started the app's job again"

    def run_share_job(self) -> None:
        told = self.phone.device.shell(f"cmd jobscheduler run -f {PACKAGE} {SHARE_JOB}", must=False)
        if "Running job" not in told:
            raise Unproven(f"Android does not run the job for waiting shares: {told[:160]}")

    def photos(self) -> set:
        """The pictures on the Portal."""
        places = f"/sdcard/Pictures /sdcard/DCIM /sdcard/Android/data/{LAUNCHER} /data/data/{LAUNCHER}/files"
        return set(self.portal.app.device.shell(f"find {places} -type f \\( -iname '*.png' -o -iname '*.jpg' -o -iname '*.webp' \\) 2>/dev/null",
                                                must=False).split("\n")) - {""}

    def photo_arrives(self) -> str:
        """The Portal is back, and the app stays closed."""
        if not self.shared:
            raise Unproven("no photo waits")
        before = self.photos()
        self.stranger_goes()
        self.move(FIRST)
        begun = self.wall()
        self.run_share_job()
        new = self.portal.until("the shared photo", lambda: self.photos() - before, 40)
        if not new:
            raise Fault("the Portal is back, but the photo did not arrive")
        return f"it arrived with the app closed; {self.proof_came_first(begun, 'from the background')}"

    def arrives(self) -> str:
        self.stranger_goes()
        self.phone.stop()
        if self.here != FIRST:
            self.move(FIRST)
        begun = self.opened()
        self.phone.connected()
        self.phone.tab("List")                      # the app sends what waits when the list is opened
        if not self.portal.until(WAITS, lambda: holding(self.portal.has("list"), WAITS), 30):
            raise Fault("the Portal is back, but what was added meanwhile did not arrive")
        return f"“{WAITS}” is on the Portal's list; {self.proof_came_first(begun, 'back at home')}"

    # ---- a launcher from before the question ----

    def old_open(self) -> str:
        begun = self.opened()
        self.phone.connected()
        self.add_to_list("Plums")
        return f"connected, “Plums” arrived; {self.proof_came_first(begun, 'with the older launcher')}"

    def old_closed(self) -> str:
        self.listens()
        self.phone.pause(30)                        # what was under way when it closed has ended by now
        begun = self.wall()
        self.phone.pause(WATCH)
        if got := sorted({a[2] for a in self.to(FIRST, begun) if a[3]}):
            raise Fault(f"the closed app sent a key to a Portal that cannot prove itself: {got[:6]}")
        return f"no key in {WATCH:.0f} s"

    def old_says(self) -> str:
        self.phone.bring()
        self.phone.page("This home", "Calls")
        self.phone.wait_for(f"Update {NAME} so that it can ring while the app is closed.", 20, fault=True)
        return "the Calls page says that the Portal needs an update"

    # ---- the counter-proof ----

    def older_app(self) -> str:
        """An app from before this rule, closed: the same stranger, the same recording."""
        self.listens()
        other = self.stranger_comes()
        try:
            begun = self.wall()
            self.phone.pause(WATCH)
            got = sorted({a[2] for a in self.to(FIRST, begun) if a[3]})
            if not got:
                raise Fault("the older app gave the stranger no key that this recording can see: then it proves nothing for the new one either")
            return f"the older app gave him a key with {got[:4]}, and the recording shows it"
        finally:
            other.leave()
