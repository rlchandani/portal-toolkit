# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_address.py: no device. Made-up packets, and a model of a phone that looks for its Portal, with planted faults."""
import contextlib
import http.client
import io
import json
import struct
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import address              # noqa: E402
from address import FALSE, FIRST, FOURTH, PHONE, SECOND     # noqa: E402
from results import Fault, Results                          # noqa: E402
from test_connect import HEAD, packet                       # noqa: E402
from test_pairtest import node, screen                      # noqa: E402


def segment(when: float, source: str, to: str, data: bytes) -> bytes:
    def place(words):
        return bytes(map(int, words.split(".")))
    tcp = struct.pack(">HHIIBBHHH", 40000, 8723, 1, 1, 8 << 4, 24, 100, 0, 0) + bytes(12) + data
    ip = bytes([0x45, 0]) + struct.pack(">H", 20 + len(tcp)) + bytes(5) + bytes([6]) + bytes(2) + place(source) + place(to)
    frame = bytes(12) + b"\x08\x00" + ip + tcp
    return struct.pack("<IIII", int(when), 0, len(frame), len(frame)) + frame


class Packets(unittest.TestCase):
    def test_requests(self):
        key = b"GET /remote/list?x=1 HTTP/1.1\r\nAuthorization: Bearer secret\r\n\r\n"
        plain = b"POST /remote/whereis HTTP/1.1\r\nContent-Length: 2\r\n\r\n{}"
        raw = HEAD + segment(5, PHONE, FIRST, key) + segment(6, PHONE, SECOND, plain) + segment(7, FIRST, PHONE, b"HTTP/1.1 200 OK\r\n\r\n") + \
            segment(8, PHONE, FIRST, b"") + b"half a pack"
        self.assertEqual(address.asked(raw), [(5, FIRST, "/remote/list", True), (6, SECOND, "/remote/whereis", False)])
        self.assertNotIn("secret", str(address.asked(raw)))

    def test_names(self):
        def udp(when, source, data):
            raw = packet(when, source, "224.0.0.251", data)
            return raw[:50] + struct.pack(">HH", 5353, 5353) + raw[54:]
        question = struct.pack(">HHHHHH", 0, 0, 1, 0, 0, 0) + b"\x10_immortal-remote\x04_tcp\x05local\0" + struct.pack(">HH", 12, 1)
        raw = HEAD + udp(5, "10.0.2.16", question) + udp(6, FIRST, address.announcement("Kit room", SECOND, 8723)) + \
            udp(7, FIRST, b"_immortal-remote") + udp(8, FIRST, b"something else")
        self.assertEqual([n[:3] for n in address.names(raw)][:2], [(5, "10.0.2.16", "asks"), (6, FIRST, "answers")])
        self.assertEqual(([n[3] for n in address.names(raw)][:2], len(address.names(raw))), ([(), (SECOND,)], 3))

    def test_announcement(self):
        text = address.announcement("Kit room", FALSE, 8723)
        self.assertEqual(struct.unpack_from(">HHHHHH", text), (0, 0x8400, 0, 4, 0, 0))
        self.assertIn(b"\x08Kit room\x10_immortal-remote\x04_tcp\x05local\0", text)
        self.assertTrue(text.endswith(bytes(map(int, FALSE.split(".")))))


class Stranger(unittest.TestCase):
    def test_he_answers_on_one_connection_and_keeps_no_key(self):
        """The app uses a connection again. Closed after each answer, he never got to say that he has no household key."""
        with mock.patch.object(address.subprocess, "run"):
            other = address.Neighbour("127.0.0.1", household=address.WITHOUT, port=0)
            self.addCleanup(other.leave)
            line = http.client.HTTPConnection(*other.server.server_address, timeout=5)
            self.addCleanup(line.close)
            line.connect()
            first, told = line.sock, []
            for method, path, body in (("GET", "/remote/companion", None), ("GET", "/remote/household", None),
                                       ("POST", "/remote/household", b'{"share":true}'), ("POST", "/remote/household", b'{"key":"5ec1e7"}')):
                line.request(method, path, body)
                reply = line.getresponse()
                told.append((reply.status, json.loads(reply.read()).get("configured")))
                self.assertIs(line.sock, first)
            self.assertEqual(told, [(404, None), (200, False), (200, False), (200, False)])
            self.assertEqual(other.given, ["without a key", "with the household key"])


    def test_he_proves_himself_with_a_key_he_was_sent(self):
        knows = {"id": "portal-id"}
        with mock.patch.object(address.subprocess, "run"):
            other = address.Neighbour("127.0.0.1", port=0, knows=knows)
            self.addCleanup(other.leave)
            line = http.client.HTTPConnection(*other.server.server_address, timeout=5)
            self.addCleanup(line.close)
            told = []
            for path, head in (("/remote/whereis", {}), ("/remote/companion", {"Authorization": "Bearer abc"}), ("/remote/whereis", {})):
                line.request("POST", path, b'{"n":"00ff"}', head)
                reply = line.getresponse()
                told.append((reply.status, json.loads(reply.read())))
            self.assertEqual([status for status, _ in told], [401, 401, 200])
            self.assertEqual(told[2][1]["here"], address.proof("here", "abc", "00ff", "127.0.0.1", address.PORT, "portal-id"))


class Model(address.AddressTest):
    """The phone's search in a few lines."""
    def __init__(self, folder, results, *wrong):
        self.wrong, self.seen, self.at, self.now, self.others, self.on = wrong, [], "", 0.0, {}, False
        phone = mock.Mock(out=folder)
        phone.look.side_effect = lambda: screen(node("Connected" if self.on else "Offline"))
        phone.pair.side_effect = lambda *_, **__: self.sends(FIRST, "/remote/companion", True, connect=True)
        phone.open.side_effect = self.search

        def connected(*_):
            if not self.on:
                raise Fault("not connected")
        phone.connected.side_effect = connected
        super().__init__(phone, mock.Mock(), mock.Mock(), results, folder, "launcher")
        self.live, self.gave = True, []
        phone.join_names.return_value = False
        phone.stop.side_effect = lambda: setattr(self, "live", False)
        self.portal.has.side_effect = lambda _: {} if "deaf" in wrong else {"items": [{"text": "Plums"}]}
        self.add_to_list = self.who_speaks = lambda *_: None
        self.neighbour = self.settle

    def wall(self):
        self.now += 1
        return self.now

    def sends(self, to, path, key, connect=False):
        self.seen.append((self.wall(), to, path, key))
        if connect:
            self.at, self.on = to, True

    def search(self):
        self.on, self.live = False, True
        if not self.at:
            return
        old = self.at
        if old == self.here:
            self.sends(old, "/remote/companion", True, connect=True)
            return
        self.sends(old, "/remote/companion", True)
        if old in self.others and "gives-key" in self.wrong:
            self.gave.append("with the household key")
        self.sends(old, "/remote/whereis", False)
        if FALSE in self.others:
            self.sends(FALSE, "/remote/whereis", "key-to-false" in self.wrong)
            if "believes-false" in self.wrong:
                self.at, self.on = FALSE, True
                return
        if self.still:
            return
        self.sends(self.here, "/remote/whereis", False)
        if "no-search" in self.wrong or self.old and "believes-old-portal" not in self.wrong:
            return
        self.sends(self.here, "/remote/companion", True, connect=True)
        if "sticks" in self.wrong:
            self.sends(old, "/remote/nowplaying", True)

    old = still = False

    def settle(self, place, behind="", household=None):
        self.others[place], self.gave = behind, []
        return mock.Mock(leave=lambda: self.others.pop(place), given=self.gave)

    def asked(self, since=0.0):
        return [a for a in self.seen if a[0] >= since]

    def phones(self):
        return 2 if "pairs-anew" in self.wrong and self.here != FIRST else 1

    def saved(self):
        if self.live and self.at != self.here and "only-at-start" not in self.wrong and not self.old and not self.still:
            self.search()
        return [f"http://{self.at}:{address.PORT}"]

    def move(self, to, restart=True, away=0):
        self.here = to
        self.were.add(to)


def outcome(*wrong, part="address"):
    with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
        results = Results(list(address.NAMES[part]), Path(folder), lambda _: "x.png")
        test = Model(Path(folder), results, *wrong)
        test.old, test.still = part == "address-old", part == "address-key"
        test.run(part)
        return {name.partition("/")[2]: word for name, (word, _) in results.found.items()}


FAULTS = {"no-search": "found-again", "pairs-anew": "still-one-phone", "deaf": "a-command-arrives", "sticks": "stranger-at-the-old-address",
          "key-to-false": "false-name", "believes-false": "false-name"}


class Token(unittest.TestCase):
    def outcome(self, *wrong):
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            results = Results(list(address.NAMES["address-token"]), Path(folder), lambda _: "x.png")
            test = Model(Path(folder), results, "only-at-start", *wrong)
            test.phone.sessions.return_value = '{"sessions":[{"id":"portal-id"}]}'
            test.portal.app.device.shell.return_value = "/sys/class/net/eth1/address"
            test.phone.pairing_address.return_value = f"http://{FIRST}:8723" if "fills-in" in wrong else ""

            def settle(place, knows, proves=True):
                knows.update(token="abc")
                test.others[place] = ""
                return mock.Mock()
            test.neighbour = settle

            def opened():
                if "follows" in wrong:
                    test.at = FALSE
                test.sends(FALSE, "/remote/whereis", "key-to-second" in wrong)
                return 0.0
            test.opened = opened
            test.run("address-token")
            return [word for word, _ in results.found.values()]

    def test_all(self):
        self.assertEqual(self.outcome(), ["PASS"] * 3)
        self.assertEqual(self.outcome("follows")[1], "FAIL")
        self.assertEqual(self.outcome("key-to-second")[1], "FAIL")
        self.assertEqual(self.outcome("fills-in")[2], "FAIL")


class Flow(unittest.TestCase):
    def test_good(self):
        self.assertEqual(set(outcome().values()), {"PASS"})
        self.assertEqual(set(outcome(part="address-old").values()), {"PASS"})
        self.assertEqual(address.FOURTH, FOURTH)
        self.assertEqual(set(outcome(part="address-key").values()), {"PASS"})
        self.assertEqual(set(outcome(part="address-gap").values()), {"PASS"})
        self.assertEqual(list(outcome("gives-key", part="address-key").values()), ["PASS", "FAIL", "FAIL"])

    def test_every_fault_is_found(self):
        for fault, name in FAULTS.items():
            with self.subTest(fault):
                self.assertEqual(outcome(fault)[name], "FAIL")
        for name in ("household-key-not-to-one-without", "household-key-not-to-another-home"):
            self.assertEqual(outcome("gives-key")[name], "FAIL")
        self.assertEqual(outcome("only-at-start")["app-stays-open"], "FAIL")
        self.assertEqual(outcome("key-to-false")["no-key-to-others"], "FAIL")
        self.assertEqual(outcome("believes-old-portal", part="address-old")["stays-offline"], "FAIL")


if __name__ == "__main__":
    unittest.main()
