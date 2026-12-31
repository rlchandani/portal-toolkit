# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_connect.py: no device. The packets are made up here; the calls run against the model of test_ring.py."""
import contextlib
import io
import struct
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import between              # noqa: E402
import connect              # noqa: E402
import device               # noqa: E402
from connect import PHONE, PORTAL                           # noqa: E402
from portal import NAME     # noqa: E402
from results import Results                                 # noqa: E402
from test_pairtest import node, screen                      # noqa: E402
from test_ring import Handset, World                        # noqa: E402

SOUND, PICTURE = bytes([128, 111]) + bytes(40), bytes([128, 96]) + bytes(40)


def packet(when: float, source: str, to: str, data: bytes) -> bytes:
    def address(words):
        return bytes(map(int, words.split(".")))
    udp = struct.pack(">HHHH", 5000, 6000, len(data) + 8, 0) + data
    ip = bytes([0x45, 0]) + struct.pack(">H", 20 + len(udp)) + bytes(5) + bytes([17]) + bytes(2) + address(source) + address(to)
    frame = bytes(12) + b"\x08\x00" + ip + udp
    return struct.pack("<IIII", int(when), int(when % 1 * 1e6), len(frame), len(frame)) + frame


HEAD = b"\xd4\xc3\xb2\xa1" + bytes(20)


class Packets(unittest.TestCase):
    def test_kinds(self):
        self.assertEqual([connect.kind(bytes([first])) for first in (0, 1, 22, 128, 191, 200)], ["stun", "stun", "dtls", "media", "media", "other"])

    def test_reading(self):
        raw = HEAD + packet(10.5, PHONE, PORTAL, SOUND) + packet(11, PORTAL, PHONE, bytes([1, 1])) + packet(12, PORTAL, PHONE, bytes([128, 72]))
        self.assertEqual(list(connect.packets(raw + b"half a pack"))[0], (10.5, PHONE, PORTAL, "media", 42, 111))
        with tempfile.TemporaryDirectory() as folder:
            line = connect.Line(Path(folder) / "line")
            self.assertEqual((line.told(0), line.media(0, PHONE)), ("nothing", []))
            line.path.write_bytes(raw)
            self.assertEqual(line.told(10.9), f"{PORTAL} to {PHONE}: 1 media, {PORTAL} to {PHONE}: 1 stun")
            self.assertEqual((len(line.media(0, PHONE)), len(line.media(0, PORTAL)), len(line.media(11, PHONE))), (1, 0, 0))

    def test_addresses(self):
        sdp = "v=0\r\na=candidate:1 1 udp 2122 192.168.1.5 4000 typ host generation 0\r\na=candidate:2 1 udp 21 10.0.2.16 4001 typ host\r\n"
        self.assertEqual(between.offered("phone", sdp), "phone 10.0.2.16/udp/host 192.168.1.5/udp/host")
        self.assertEqual(between.offered("Portal", "v=0"), "Portal no address")


class Shades(unittest.TestCase):
    def test_plain_and_not(self):
        def raw(pixel, head=16):
            return ((100).to_bytes(4, "little") + (200).to_bytes(4, "little") + bytes(head - 8) +
                    b"".join(bytes([pixel(x, y)] * 3 + [255]) for y in range(200) for x in range(100)))
        everywhere = (0, 0, 1, 1)
        self.assertEqual(device.shades(raw(lambda x, y: 0), everywhere), 1)
        self.assertEqual(device.shades(raw(lambda x, y: x // 25 * 60, 12), everywhere), 4)
        bright_above = raw(lambda x, y: 255 if y < 50 else 0)
        self.assertEqual((device.shades(bright_above, everywhere), device.shades(bright_above, (0, 0.3, 1, 1))), (2, 1))
        moved = raw(lambda x, y: 255 if y < 51 else 0)
        self.assertNotEqual(device.fingerprint(bright_above, everywhere), device.fingerprint(moved, everywhere))
        self.assertEqual(device.fingerprint(bright_above, (0, 0.3, 1, 1)), device.fingerprint(moved, (0, 0.3, 1, 1)))
        self.assertRaises(connect.Unproven, device.shades, b"x" * 50, everywhere)


class Connected(World):
    """The model of test_ring.py, with a line."""
    addresses = []

    def __init__(self, *wrong):
        super().__init__(*wrong)
        self.app, self.sent, self.sending, self.quiet_ones, self.moving = self, [], False, set(), False
        self.blinked = False
        self.dark, self.lost = set(), False             # cameras that are off; the phone's page has lost its picture

    def tick(self):
        super().tick()
        if self.phase == "CONNECTING" and "no-way" not in self.wrong:
            self.phase, self.sending = "LIVE", True
        if self.sending and (self.phase == "LIVE" or "keeps-sending" in self.wrong):
            for source, to in ((PHONE, PORTAL), (PORTAL, PHONE)):
                if f"no-sound-from-{source}" not in self.wrong:
                    self.sent += [packet(self.now, source, to, SOUND)] * 2
                if self.moving and "no-picture" not in self.wrong:
                    self.sent += [packet(self.now, source, to, PICTURE)] * 3

    def call(self, phone, video=False):
        self.moving = video
        super().call(phone)

    def calling(self, *_):
        moving = self.moving and self.phase == "LIVE" and "no-picture" not in self.wrong
        return {**super().calling(), "stats": {"x": {"send": "960x540@24.0", "recvFps": 24 if moving else 0, "recvKbps": 900 if moving else 30}}}

    def sound(self):
        return ""

    def frames(self, _):
        pass

    def accept(self):
        self.own, self.front, self.phase = self.id, "call", "CONNECTING"

    def camera(self, on):
        (self.dark.discard if on else self.dark.add)("portal")
        self.lost = "loses-after-camera" in self.wrong

    def microphone(self, on):
        (self.quiet_ones.discard if on else self.quiet_ones.add)("portal")

    def photo(self, _):
        return "x"

    def shades(self, _):
        return 5

    def picture_part(self, _):
        return 5, ""

    def wait(self, what, wanted, *_, **__):
        words = "01:00 · Phone is muted" if "phone" in self.quiet_ones and "deaf-portal" not in self.wrong else "01:00 · Portal in this home"
        words = "Phone’s camera is off" if "phone" in self.dark else words
        found = wanted(screen(node(words)))
        if not found:
            raise connect.Fault(what)
        return found


class Hand(Handset):
    def __init__(self, world, folder):
        super().__init__(world)
        self.out = Path(folder)

    def shades(self, _):
        return 1 if "black-phone" in self.world.wrong or self.world.lost else 5

    def picture_part(self, box):
        w = self.world
        if "blinks" in w.wrong and not w.blinked and w.now - w.began > 30:
            w.blinked = True
            return 1, str(w.now)
        if "loses-after-a-while" in w.wrong and w.now - w.began > 40:
            w.lost = True
        return self.shades(box), "" if "stands-still" in w.wrong else str(w.now)

    def process(self):
        return "2" if "crashes" in self.world.wrong and self.world.front == "home" and not self.world.phase else "1"

    def in_front(self):
        return "x/.MainActivity" if self.world.front == "main" else self.world.front

    def loses(self, when):
        self.world.lost = f"loses-{when}" in self.world.wrong

    def turn(self, side):
        self.loses("turned" if side else "upright")

    def screen(self, on):
        self.loses("after-dark")

    def leave(self):
        super().leave()
        self.loses("covered")

    def look(self):
        w = self.world
        if w.phase not in ("LIVE", "CONNECTING"):
            return super().look()
        words = ["End", "Connecting securely…" if w.phase == "CONNECTING" else "00:10 · " + (
            f"{NAME} is muted" if "portal" in w.quiet_ones and "deaf-phone" not in w.wrong else "Portal in your home")]
        if "portal" in w.dark:
            words.append(f"{NAME}’s camera is off")
        return screen(*(node(t, (10, 500 + 90 * i, 900, 560 + 90 * i), True) for i, t in enumerate(words)))

    def press(self, label, find=None):
        w = self.world
        if label in ("Mute", "Unmute"):
            (w.quiet_ones.add if label == "Mute" else w.quiet_ones.discard)("phone")
        elif label == "Camera":
            (w.dark.discard if "phone" in w.dark else w.dark.add)("phone")
            w.lost = "loses-after-own-camera" in w.wrong
        elif label.startswith("Audio call"):
            w.id += 1
            w.moving, w.ended, w.phase = False, None, "" if "portal-deaf" in w.wrong else "RINGING"
        else:
            super().press(label, find)


def outcome(*wrong):
    world = Connected(*wrong)
    with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
        results = Results(list(connect.NAMES["connect"]), Path(folder), lambda _: "shots/x.png")
        test = connect.ConnectTest(Hand(world, folder), world, world, results, Path(folder), "launcher")
        test.clock = test.wall = world.clock
        test.ready, test.contact, test.way = lambda: None, lambda: None, lambda: "both ways"
        test.reached, test.where_packets_go = "no-line" not in wrong, lambda: None
        read = Path.read_bytes

        def line(path):
            return HEAD + b"".join(world.sent) if path.name == "line.pcap" else read(path)
        there = Path.is_file
        Path.read_bytes, Path.is_file = line, lambda path: path.name == "line.pcap" or there(path)
        try:
            test.run("connect")
        finally:
            Path.read_bytes, Path.is_file = read, there
        return results.found


FAULTS = {
    "no-way": ["connect/connected", "connect/from-the-phone", "connect/picture"], f"no-sound-from-{PHONE}": ["connect/sound"],
    f"no-sound-from-{PORTAL}": ["connect/sound", "connect/from-the-phone"], "deaf-portal": ["connect/muted-on-the-phone"],
    "deaf-phone": ["connect/muted-on-the-portal"], "keeps-sending": ["connect/ended-on-the-portal", "connect/ended-on-the-phone"],
    "portal-deaf": ["connect/from-the-phone"], "end-dead": ["connect/ended-on-the-phone"], "no-picture": ["connect/picture"], "black-phone": ["connect/picture"],
    "loses-after-a-while": ["connect/picture-over-a-minute"], "stands-still": ["connect/picture-over-a-minute"],
    "crashes": ["connect/ended-under-another-page"], "loses-turned": ["connect/picture-turned"], "loses-upright": ["connect/picture-turned"],
    "loses-after-dark": ["connect/picture-after-screen-off"], "loses-covered": ["connect/picture-after-another-page"],
    "loses-after-camera": ["connect/portal-camera-off-and-on"], "loses-after-own-camera": ["connect/phone-camera-off-and-on"]}


class Flow(unittest.TestCase):
    def test_good(self):
        self.assertEqual({n: t for n, t in outcome().items() if t[0] != "PASS"}, {})

    def test_a_plain_moment_is_told_but_no_fault(self):
        word, told = outcome("blinks")["connect/picture-over-a-minute"]
        self.assertEqual(word, "PASS", told)
        self.assertIn("for a moment: phone after 3", told)

    def test_without_a_line_nothing_is_the_apps_fault(self):
        found = outcome("no-line", "no-way")
        self.assertEqual({told[0] for name, told in found.items() if name != "connect/line"}, {"NOT RUN"})

    def test_every_fault_is_found(self):
        proven = set()
        for fault, names in FAULTS.items():
            with self.subTest(fault):
                found = outcome(fault)
                self.assertEqual({n: found[n] for n in names if found[n][0] != "FAIL"}, {})
                self.assertNotIn("mistake in the kit", str(found))
            proven |= set(names)
        # the line itself is the kit's: without it the check is NOT RUN, never the app's fault
        self.assertEqual(set(connect.NAMES["connect"]) - proven, {"connect/line"})


if __name__ == "__main__":
    unittest.main()
