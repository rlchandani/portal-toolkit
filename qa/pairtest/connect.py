# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""A call that is really connected. Both emulators have a second network card on one line of the runner (run.sh); every packet on it is
kept and counted. What a packet carries is encrypted, its kind and its way are not: that is all this needs."""
import struct
import time
from collections import Counter
from pathlib import Path

from portal import NAME, PHONE_WIFI, SOUND_ADDRESS
from results import Fault, Unproven
from ring import RingTest

NAMES = {"connect": ("connect/line", "connect/connected", "connect/sound", "connect/muted-on-the-phone", "connect/muted-on-the-portal",
                     "connect/ended-on-the-portal", "connect/from-the-phone", "connect/ended-on-the-phone", "connect/picture", "connect/picture-over-a-minute", "connect/picture-turned",
                     "connect/picture-after-screen-off", "connect/picture-after-another-page", "connect/portal-camera-off-and-on",
                     "connect/phone-camera-off-and-on", "connect/ended-under-another-page")}
SOON = 6.0                  # seconds from "Answer" to a connected call
LISTEN = 5.0
PHONE, PORTAL = PHONE_WIFI, SOUND_ADDRESS
BIG = (0.05, 0.3, 0.95, 0.8)        # of the screen: between the names above and the buttons below
MINUTE = 75.0
WIDE = (0.05, 0.4, 0.7, 0.65)       # the same with the phone on its side
SOUND_EACH_SECOND = 20      # there are 50 at the usual 20 ms


def kind(data: bytes) -> str:
    """RFC 7983: what shares the one port of a call."""
    if not data:
        return "empty"
    first = data[0]
    return "stun" if first < 4 else "dtls" if 20 <= first < 64 else "media" if 128 <= first < 192 else "other"


def packets(raw: bytes, word: bytes = b""):
    """(seconds since 1970, from, to, kind, length, payload type) of every IPv4 UDP packet in a pcap file, also one that is still written;
    with a word only those that contain it."""
    if raw[:4] not in (b"\xd4\xc3\xb2\xa1", b"\x4d\x3c\xb2\xa1"):
        return
    part, at = (1e6 if raw[:4] == b"\xd4\xc3\xb2\xa1" else 1e9), 24
    while at + 16 <= len(raw):
        seconds, fraction, length, _ = struct.unpack_from("<IIII", raw, at)
        frame, at = raw[at + 16:at + 16 + length], at + 16 + length
        if word not in frame or len(frame) < 42 or frame[12:14] != b"\x08\x00" or frame[23] != 17:
            continue
        start = 14 + (frame[14] & 15) * 4
        data = frame[start + 8:]
        what = kind(data)
        yield (seconds + fraction / part, ".".join(map(str, frame[26:30])), ".".join(map(str, frame[30:34])), what,
               int.from_bytes(frame[start + 4:start + 6], "big") - 8, data[1] & 127 if what == "media" and len(data) > 1 else None)


class Line:
    def __init__(self, path: Path):
        self.path = path

    def since(self, begun: float) -> list:
        return [p for p in packets(self.path.read_bytes() if self.path.is_file() else b"") if p[0] >= begun]

    def told(self, begun: float) -> str:
        count = Counter((p[1], p[2], p[3]) for p in self.since(begun))
        return ", ".join(f"{a} to {b}: {n} {what}" for (a, b, what), n in sorted(count.items()) if {a, b} == {PHONE, PORTAL}) or "nothing"

    def everything(self) -> str:
        """Who sent how many packets to which port. Household messages are on 50122."""
        raw = self.path.read_bytes() if self.path.is_file() else b""
        count = Counter((p[1], p[2], p[3]) for p in packets(raw))
        return ", ".join(f"{a} to {b}: {n} {what}" for (a, b, what), n in count.most_common(12)) or "nothing"

    def media(self, begun: float, source: str) -> list:
        return [p for p in self.since(begun) if p[1] == source and p[3] == "media" and not 64 <= p[5] < 96]    # those are RTCP


class ConnectTest(RingTest):
    wall = staticmethod(time.time)

    def run(self, part: str) -> None:
        self.line = Line(self.phone.out / "line.pcap")
        try:
            self.results.group("connect/", self.all)
        finally:
            self.portal.frames(False)
            self.line.path.unlink(missing_ok=True)

    def all(self) -> None:
        self.phone.wifi()
        self.ready()
        self.phone.only_at_home()
        self.contact()
        print(f"the Portal's addresses: {self.portal.sound()}", flush=True)
        works = (self.way, self.connected, self.sound, self.muted_phone, self.muted_portal, self.portal_ends, self.from_phone, self.phone_ends,
                 self.picture, self.over_a_minute, self.turned, self.screen_off, self.covered, self.portal_camera, self.phone_camera,
                 self.ended_covered)
        for name, work in zip(NAMES["connect"], works):
            with self.results.check(name, go_on=True) as seen:
                told = work()
                if told:
                    seen.append(told)

    def way(self) -> str:
        """Can the two reach each other at all? Without this nothing below says anything about the app."""
        print(f"the phone's addresses: {self.phone.sound()}", flush=True)
        answers = {f"{name} to {there}": "1 received" in one.device.shell(f"ping -c 1 -W 3 -I {here} {there}", must=False).replace("1 packets received", "1 received")
                   for name, one, here, there in (("phone", self.phone, PHONE, PORTAL), ("Portal", self.portal.app, PORTAL, PHONE))}
        if not all(answers.values()):
            routes = " | ".join(" ".join(one.device.shell(f"ip route get {there} from {here}; ip rule | head -n 8; cat /proc/net/arp", must=False).split())
                                for one, here, there in ((self.phone, PHONE, PORTAL), (self.portal.app, PORTAL, PHONE)))
            raise Unproven(f"no way between the emulators: {answers}; {routes[:1500]}")
        begun = self.wall() - 1
        for one, here, there in ((self.phone, PHONE, PORTAL), (self.portal.app, PORTAL, PHONE)):
            print("a packet by hand:", one.device.shell(f"echo kit | timeout 2 nc -u -s {here} {there} 9999; echo ended", must=False)[-200:], flush=True)
        self.phone.pause(2)
        size = self.line.path.stat().st_size if self.line.path.is_file() else "no file"
        print(f"seen on the line: {self.line.told(begun)}; the file has {size} bytes", flush=True)
        ways = {(p[1], p[2]) for p in self.line.since(begun)}
        if not {(PHONE, PORTAL), (PORTAL, PHONE)} <= ways:
            raise Unproven(f"ping goes both ways, but the kit did not see its own UDP packets: {ways or 'none'}, {size} bytes")
        self.reached = True
        return "ping and UDP both ways"

    reached = False

    def where_packets_go(self) -> None:
        """For a call that does not connect: how many packets each rule let through or stopped, and the sockets."""
        for name, device in (("phone", self.phone.device), ("Portal", self.portal.app.device)):
            for command in ("iptables -L OUTPUT -v -n -x | head -n 12", "iptables -L INPUT -v -n -x | head -n 8", "cat /proc/net/udp | cut -c1-90 | tail -n 12",
                            "ip -s link show wlan0 | tail -n 4", "ip -s link show eth1 | tail -n 4", "ip rule"):
                print(f"-- {name}: {command}\n{device.shell(command, must=False)[:1800]}", flush=True)

    # ---- one call through several checks ----

    def phase(self) -> str:
        return self.portal.calling().get("call", {}).get("phase", "")

    def live(self, begun: float, wall: float) -> float:
        """Seconds until both say that the call is connected."""
        if not self.until(lambda: self.phase() == "LIVE", 6) and self.phase():
            self.where_packets_go()
        if not self.reached and self.phase() != "LIVE":
            raise Unproven(f"no proven way between the emulators, so this says nothing about the app; on the line: {self.line.told(wall)}")
        if not self.until(lambda: self.phase() in ("LIVE", ""), 12) or self.phase() != "LIVE":
            raise Fault(f"not connected: {self.portal.calling()}; offered: {self.between.addresses}; on the line: {self.line.told(wall)}")
        took = self.clock() - begun
        self.phone.wait("no “Connecting” any more", lambda s: s.has("End") and not s.starting("Connecting") and not s.starting("Reconnecting"), 5,
                        fault=True)
        if took > SOON:
            raise Fault(f"connected only after {took:.1f} s")
        return took

    def must_be_live(self) -> None:
        if self.phase() != "LIVE":
            raise Unproven(f"no connected call to look at: {self.portal.calling()}")

    def rings(self, video: bool = False) -> None:
        self.quiet()
        self.between.addresses.clear()
        self.portal.call(self.between.call_id, video)
        if not self.until(self.phone.calling, 8):
            raise Unproven("the phone does not ring")

    def connected(self) -> str:
        self.rings()
        wall = self.wall()
        self.phone.press("Answer")
        took = self.live(self.clock(), wall)
        self.phone.pause(20)                        # longer than either side waits for a connection
        self.must_be_live()
        self.results.note("REPORT", "connect/connected", f"{self.phone.evidence('connected')}; launcher/{self.portal.app.photo('connected')}")
        return f"{took:.1f} s after “Answer”, and still after 20 s; offered: {self.between.addresses}"

    def flows(self, both: tuple = (PHONE, PORTAL)) -> dict:
        begun = self.wall()
        self.phone.pause(LISTEN)
        return {source: round(len(self.line.media(begun, source)) / LISTEN) for source in both}

    def sound(self) -> str:
        """An audio call, so all media is sound."""
        self.must_be_live()
        each = self.flows()
        if min(each.values()) < SOUND_EACH_SECOND:
            raise Fault(f"too few packets with sound each second: from the phone {each[PHONE]}, from the Portal {each[PORTAL]}")
        return f"packets each second: from the phone {each[PHONE]}, from the Portal {each[PORTAL]}"

    def muted_phone(self) -> str:
        """The Portal says so on its own screen; its stream goes on, silent."""
        self.must_be_live()
        app = self.portal.app

        def muted(screen):
            return next((t for t in screen.texts if t.endswith("is muted")), None)
        self.phone.press("Mute")
        words = app.wait("“… is muted” on the Portal", muted, 6, fault=True)
        self.phone.press("Unmute")
        app.wait("no “is muted” on the Portal any more", lambda s: not muted(s), 6, fault=True)
        return f"the Portal says “{words.rpartition(' · ')[2]}”, and no longer after “Unmute”"

    def muted_portal(self) -> str:
        self.must_be_live()

        def muted(screen):
            return next((t for t in screen.texts if t.endswith(f"{NAME} is muted")), None)
        self.portal.microphone(False)
        self.phone.wait(f"“{NAME} is muted” on the phone", muted, 6, fault=True)
        self.portal.microphone(True)
        self.phone.wait("no “is muted” on the phone any more", lambda s: not muted(s), 6, fault=True)
        return f"the phone says “{NAME} is muted”, and no longer afterwards"

    def silent(self) -> str:
        """After the end nothing may be sent any more."""
        self.phone.pause(1.5)
        each = self.flows()
        if any(each.values()):
            raise Fault(f"the call is over, but media still flows: {each}")
        return "nothing is sent any more"

    def portal_ends(self) -> str:
        self.must_be_live()
        self.portal.end_call()
        self.no_call_screen()
        return f"the phone's call screen goes; {self.silent()}"

    def from_phone(self) -> str:
        self.quiet()
        self.between.addresses.clear()
        self.go("Calls")
        self.phone.press(f"Audio call {NAME}")
        if not self.until(lambda: self.phase() == "RINGING", 6):
            raise Fault(f"the Portal does not ring: {self.portal.calling()}")
        wall = self.wall()
        self.portal.accept()
        took = self.live(self.clock(), wall)
        each = self.flows()
        if min(each.values()) < SOUND_EACH_SECOND:
            raise Fault(f"connected, but too few packets with sound each second: {each}")
        return f"connected {took:.1f} s after the Portal took it; packets with sound each second: {each}"

    def phone_ends(self) -> str:
        self.must_be_live()
        self.phone.press("End")
        said = self.over()
        self.no_call_screen()
        return f"{said}; {self.silent()}"

    # ---- a video call ----

    def picture(self) -> str:
        """The Portal sends a drawn pattern, the phone what the emulator's own camera makes up."""
        took = self.video_call()
        self.phone.pause(6)
        stats = next(iter(self.portal.calling().get("stats", {}).values()), {})
        kinds = {source: dict(Counter(p[5] for p in self.line.media(self.wall() - 5, source))) for source in (PHONE, PORTAL)}
        self.results.note("LOOK", "connect/picture", f"{self.phone.evidence('picture')}; launcher/{self.portal.app.photo('picture')}")
        told = f"connected after {took:.1f} s; the Portal: {stats}; packets by kind in 5 s: {kinds}"
        if not stats.get("recvFps") or not stats.get("recvKbps"):
            raise Fault(f"no picture from the phone arrives at the Portal: {told}")
        if not kinds[PORTAL] or str(stats.get("send", "")).startswith("0x0"):
            raise Fault(f"no picture leaves the Portal: {told}")
        seen = self.shown("the picture arrives", told)
        self.showed = True
        return f"different shades where the other one's picture belongs: {seen}; {told}"

    showed = False

    def video_call(self) -> float:
        self.portal.frames(True)
        self.rings(video=True)
        wall = self.wall()
        self.phone.press("Answer")
        return self.live(self.clock(), wall)

    def shown(self, when: str, more: str = "", box: tuple = BIG) -> dict:
        """Each one's big picture is more than one plain area."""
        seen = {}
        for name, look in (("phone", lambda: self.phone.shades(box)), ("Portal", lambda: self.portal.app.shades(BIG))):
            numbers = []
            begun = self.clock()
            self.until(lambda: numbers.append(look()) or numbers[-1] > 1, 10)
            seen[name] = numbers[-1]
            if len(numbers) > 1:                    # told, also when it came: how long nothing was there
                print(f"         {when}: the {name} showed none in {len(numbers) - 1} looks, then {numbers[-1]} after {self.clock() - begun:.1f} s", flush=True)
        blank = [name for name, number in seen.items() if number < 2]
        if blank:
            raise Fault(f"{when}, but the {' and the '.join(blank)} shows none: {seen}" + (f"; {more}" if more else ""))
        return seen

    def has_picture(self) -> None:
        """Every check below begins with a call that shows both pictures."""
        if not self.showed:
            raise Unproven("the picture was not there before either")
        if self.phase() != "LIVE":
            self.video_call()
        self.shown("a new video call is connected")

    def afterwards(self, when: str) -> str:
        if self.phase() != "LIVE":
            raise Fault(f"{when}, the call is over: {self.portal.calling().get('ended')}")
        return f"{when}: {self.shown(when)}"

    def over_a_minute(self) -> str:
        """One call, both screens looked at again and again, to the end."""
        if not self.showed:
            raise Unproven("the picture was not there before either")
        self.video_call()
        begun = self.clock()
        self.shown("a new video call is connected")
        looks, blank, blinks, prints = 0, [], [], []
        while (at := self.clock() - begun) < MINUTE:
            for name, app in (("phone", self.phone), ("Portal", self.portal.app)):
                number, print_ = app.picture_part(BIG)
                if number < 2:                      # a view that changes its size is plain for a moment; more than 3 s is a fault
                    back = self.until(lambda: app.picture_part(BIG)[0] > 1, 3)
                    (blinks if back else blank).append(f"{name} after {at:.0f} s")
                if name == "phone":
                    prints.append(print_)
            looks += 1
            self.phone.pause(3)
        if self.phase() != "LIVE":
            raise Fault(f"the call did not last {MINUTE:.0f} s: {self.portal.calling().get('ended')}")
        lasted = self.clock() - begun
        last = self.shown(f"the call has lasted {lasted:.0f} s")
        if blank:
            raise Fault(f"{len(blank)} of {2 * looks} looks at a screen that stayed plain for 3 s: {', '.join(blank[:8])}")
        changes = sum(a != b for a, b in zip(prints, prints[1:]))
        if changes < len(prints) // 2:
            raise Fault(f"the Portal's picture stands still on the phone: {changes} changes in {len(prints)} looks")
        moments = f" (for a moment: {', '.join(blinks)})" if blinks else ""
        return (f"one call of {lasted:.0f} s, both screens looked at {looks} times, never plain for 3 s{moments}, at the end {last}; "
                f"on the phone the picture had changed {changes} times")

    def ended_covered(self) -> str:
        """The Portal hangs up while the phone shows its home screen. log/no-crash looks at the same moment."""
        self.has_picture()
        before = self.phone.process()
        self.phone.leave()
        self.phone.pause(3)
        self.portal.end_call()
        self.phone.pause(8)
        after = self.phone.process()
        if not before or before != after:
            raise Fault(f"the app's process was {before or 'not there'} before and is {after or 'gone'} now")
        self.phone.bring()
        self.no_call_screen()
        self.phone.pause(1)
        if not self.phone.in_front().endswith("/.MainActivity") or self.phone.call_screens():
            raise Fault(f"afterwards in front: {self.phone.in_front()}, call pages left: {self.phone.call_screens()}: "
                        + " | ".join(line.strip() for line in self.phone.activities().splitlines() if "PhoneCallActivity" in line)[:600])
        return f"the same process goes on, no call page is left; {self.silent()}"

    def turned(self) -> str:
        self.has_picture()
        try:
            self.phone.turn(True)
            wide = self.shown("the phone lies on its side", box=WIDE)
            self.results.note("LOOK", "connect/picture-turned", self.phone.evidence("on its side"))
        finally:
            self.phone.turn(False)
        return f"on its side: {wide}; {self.afterwards('upright again')}"

    def screen_off(self) -> str:
        self.has_picture()
        self.phone.screen(False)
        self.phone.pause(4)
        self.phone.screen(True)
        if not self.until(self.phone.calling, 6):
            raise Fault(f"after the screen was off, the call page is not in front: {self.phone.in_front()}")
        return self.afterwards("after the phone's screen was off")

    def covered(self) -> str:
        self.has_picture()
        self.phone.leave()
        self.phone.pause(4)
        self.phone.bring()
        if not self.until(self.phone.calling, 6):
            raise Fault(f"back in the app, the call page is not in front: {self.phone.in_front()}")
        return self.afterwards("after another page covered the call")

    def camera(self, who: str, screen_of, off, on) -> str:
        """The other side says that the camera is off, and shows the picture again afterwards."""
        self.has_picture()

        def says(screen):
            return next((t for t in screen.texts if t.endswith("camera is off")), None)
        off()
        words = screen_of.wait(f"“… camera is off” about the {who}", says, 8, fault=True)
        on()
        screen_of.wait(f"no “camera is off” about the {who} any more", lambda s: not says(s), 8, fault=True)
        return f"“{words}”; {self.afterwards('with the camera on again')}"

    def portal_camera(self) -> str:
        return self.camera("Portal", self.phone, lambda: self.portal.camera(False), lambda: self.portal.camera(True))

    def phone_camera(self) -> str:
        return self.camera("phone", self.portal.app, lambda: self.phone.press("Camera"), lambda: self.phone.press("Camera"))
