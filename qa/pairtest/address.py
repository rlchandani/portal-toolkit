# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""The Portal gets a new address while the phone is paired, as after a new router. Everything goes over the line between the two emulators
(run.sh), never through the runner: the proof names the address that was called. What the phone sends is read from that line: only where
to, which path and whether a key was with it. A key itself is never printed or kept."""
import json
import re
import socket
import struct
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from nearby import PHONE
from pairtest import PairTest, holding
from phone import WIRE as PHONE_WIRE
from portal import NAME, WIRE
from results import Fault, Unproven
from whereis import proof

NAMES = {"address": ("address/pairs-over-the-line", "address/found-again", "address/still-one-phone", "address/a-command-arrives",
                     "address/stranger-at-the-old-address", "address/false-name", "address/portal-not-restarted", "address/app-stays-open",
                     "address/household-key-not-to-one-without", "address/household-key-not-to-another-home",
                     "address/app-stays-open-network-away", "address/no-key-to-others"),
         "address-old": ("address-old/pairs-over-the-line", "address-old/stays-offline"),
         "address-token": ("address-token/pairs-over-the-line", "address-token/is-not-followed", "address-token/pair-again-names-no-address"),
         "address-gap": ("address-gap/pairs-over-the-line", "address-gap/app-stays-open-network-away"),
         "address-key": ("address-key/pairs-over-the-line", "address-key/not-to-one-without", "address-key/not-to-another-home")}
PORT = 8723
FIRST, SECOND, THIRD, FOURTH, FALSE = (f"192.168.77.{n}" for n in (2, 22, 23, 24, 50))
MORE = [f"192.168.77.{n}" for n in range(30, 36)]       # one for each further move: never one that somebody else had
OPEN = 400.0                # the open app searches again after 5 minutes at the latest
AWAY = 60                   # a router that starts anew
WITHOUT = {"ok": True, "configured": False}
ANOTHER = {"ok": True, "configured": True, "fingerprint": "0123456789abcdef"}
SOON = 30.0                 # the search starts with the app and takes 8 s at most
GROUP = ("224.0.0.251", 5353)
REQUEST = re.compile(rb"^(GET|POST|PUT|DELETE) (/\S*) HTTP/1\.1\r\n")


def asked(raw: bytes) -> list:
    """(seconds since 1970, to whom, path, whether a key was with it) of every request of the phone in a pcap file."""
    found, at = [], 24
    part = 1e9 if raw[:4] == b"\x4d\x3c\xb2\xa1" else 1e6
    while at + 16 <= len(raw):
        seconds, fraction, length, _ = struct.unpack_from("<IIII", raw, at)
        frame, at = raw[at + 16:at + 16 + length], at + 16 + length
        if len(frame) < 54 or frame[12:14] != b"\x08\x00" or frame[23] != 6 or ".".join(map(str, frame[26:30])) != PHONE:
            continue
        start = 14 + (frame[14] & 15) * 4
        data = frame[start + (frame[start + 12] >> 4) * 4:]
        if first := REQUEST.match(data):
            head = data.partition(b"\r\n\r\n")[0].lower()
            found.append((seconds + fraction / part, ".".join(map(str, frame[30:34])), first[2].decode("ascii", "replace").partition("?")[0],
                          b"\r\nauthorization:" in head or b"\r\ncookie:" in head))
    return found


def dns(data: bytes) -> tuple:
    """("asks" or "answers", the addresses in it) of an mDNS packet; only what the kit needs."""
    def skip(at: int) -> int:
        while data[at]:
            if data[at] >= 192:
                return at + 2
            at += data[at] + 1
        return at + 1
    _, flags, questions, *more = struct.unpack_from(">HHHHHH", data)
    at, found = 12, []
    for _ in range(questions):
        at = skip(at) + 4
    for _ in range(sum(more)):
        at = skip(at)
        number, _, _, length = struct.unpack_from(">HHIH", data, at)
        at += 10
        if number == 1 and length == 4:
            found.append(".".join(map(str, data[at:at + 4])))
        at += length
    return "answers" if flags & 0x8000 else "asks", tuple(sorted(set(found)))


def names(raw: bytes) -> list:
    """(seconds since 1970, from, "asks" or "answers", the addresses in it) of every mDNS packet about our service in a pcap file."""
    found, at = [], 24
    part = 1e9 if raw[:4] == b"\x4d\x3c\xb2\xa1" else 1e6
    while at + 16 <= len(raw):
        seconds, fraction, length, _ = struct.unpack_from("<IIII", raw, at)
        frame, at = raw[at + 16:at + 16 + length], at + 16 + length
        if len(frame) < 54 or frame[12:14] != b"\x08\x00" or frame[23] != 17 or b"_immortal-remote" not in frame:
            continue
        start = 14 + (frame[14] & 15) * 4
        if 5353 not in struct.unpack_from(">HH", frame, start):
            continue
        try:
            found.append((seconds + fraction / part, ".".join(map(str, frame[26:30])), *dns(frame[start + 8:])))
        except (IndexError, struct.error):
            found.append((seconds + fraction / part, ".".join(map(str, frame[26:30])), "unreadable", ()))
    return found


def ask_for_service(source: str = "192.168.77.1", seconds: float = 4) -> list:
    """Asks everybody on the line for our service, from the runner. Who answers, and with which addresses."""
    question = struct.pack(">HHHHHH", 7, 0, 1, 0, 0, 0) + b"\x10_immortal-remote\x04_tcp\x05local\0" + struct.pack(">HH", 12, 1)
    voice, heard = socket.socket(socket.AF_INET, socket.SOCK_DGRAM), []
    try:
        voice.bind((source, 0))
        voice.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(source))
        voice.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 255)
        voice.sendto(question, GROUP)
        until = time.monotonic() + seconds
        while (left := until - time.monotonic()) > 0:
            voice.settimeout(left)
            data, where = voice.recvfrom(9000)
            heard.append((where[0], *dns(data)))
    except (TimeoutError, IndexError, struct.error):
        pass
    except OSError as error:
        heard.append(("the kit", f"cannot ask: {error}", ()))
    finally:
        voice.close()
    return heard


def announcement(name: str, address: str, port: int) -> bytes:
    """One mDNS packet: this name offers our service at this address."""
    def words(*labels) -> bytes:
        return b"".join(bytes([len(label.encode())]) + label.encode() for label in labels) + b"\0"
    kind, host = ("_immortal-remote", "_tcp", "local"), ("kit-false", "local")

    def record(owner: bytes, number: int, flush: int, data: bytes) -> bytes:
        return owner + struct.pack(">HHIH", number, 1 | flush, 120, len(data)) + data
    return struct.pack(">HHHHHH", 0, 0x8400, 0, 4, 0, 0) + record(words(*kind), 12, 0, words(name, *kind)) + \
        record(words(name, *kind), 33, 0x8000, struct.pack(">HHH", 0, 0, port) + words(*host)) + record(words(name, *kind), 16, 0x8000, b"\0") + \
        record(words(*host), 1, 0x8000, socket.inet_aton(address))


class Neighbour:
    """Somebody else at an address on the line: refuses everything, or passes it on to `behind`; with `household` he says this when he is
    asked about the household's key. Of a key that he is given only the fact is kept. With `knows` he takes the pairing's key from the
    phone's own requests, proves with it that he is the Portal `knows["id"]` at his own address, and refuses everything else as a Portal
    does that has ended the pairing. That key stays in this process."""
    def __init__(self, address: str, behind: str = "", household: dict = None, port: int = PORT, knows: dict = None,
                 proves: bool = True):
        self.address, self.given = address, []
        given = self.given
        subprocess.run(["sudo", "-n", "ip", "addr", "add", f"{address}/24", "dev", "kitline"], check=True, timeout=20, capture_output=True)

        class Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"           # the connection stays open: the app uses it again, and a closed one is no answer
            timeout = 30

            def answer(self):
                body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
                status, told = 404, b'{"ok":false,"error":"not_found"}'
                if household and self.path == "/remote/household":
                    status, told = 200, json.dumps(household).encode()
                    if self.command == "POST":
                        given.append("with the household key" if b'"key"' in body else "without a key")
                if knows is not None:
                    status, told = 401, b'{"ok":false,"error":"unauthorized"}'
                    if (sent := self.headers.get("Authorization") or "").startswith("Bearer "):
                        knows["token"] = sent[7:]
                    if proves and self.path == "/remote/whereis" and "token" in knows:
                        nonce = json.loads(body)["n"]
                        here = proof("here", knows["token"], nonce, address, PORT, knows["id"])
                        status, told = 200, json.dumps({"ok": True, "id": knows["id"], "here": here}).encode()
                        knows["proved"] = [*knows.get("proved", []), address]
                if behind:
                    import http.client
                    line = http.client.HTTPConnection(behind, PORT, timeout=8)
                    try:
                        line.request(self.command, self.path, body, {"Content-Type": self.headers.get("Content-Type", "application/json")})
                        reply = line.getresponse()
                        status, told = reply.status, reply.read()
                    except (OSError, http.client.HTTPException):
                        pass
                    finally:
                        line.close()
                self.send_response(status)
                self.send_header("Content-Length", str(len(told)))
                self.end_headers()
                self.wfile.write(told)
            do_GET = do_POST = answer

            def log_message(self, *_):
                pass
        self.server = ThreadingHTTPServer((address, port), Handler)
        self.server.daemon_threads = True
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.says = None

    def says_it_is(self, name: str) -> None:
        voice = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        voice.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(self.address))
        voice.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 255)
        voice.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        voice.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEPORT, 1)
        voice.bind((self.address, GROUP[1]))
        self.says = threading.Event()
        text, ended = announcement(name, self.address, PORT), self.says

        def speak():
            while not ended.wait(1):
                voice.sendto(text, GROUP)
            voice.close()
        threading.Thread(target=speak, daemon=True).start()

    def leave(self) -> None:
        if self.says:
            self.says.set()
        self.server.shutdown()
        self.server.server_close()
        subprocess.run(["sudo", "-n", "ip", "addr", "del", f"{self.address}/24", "dev", "kitline"], timeout=20, capture_output=True)


class AddressTest(PairTest):
    neighbour = Neighbour
    wall = staticmethod(time.time)
    here = FIRST

    def run(self, part: str) -> None:
        self.file, self.were, self.more = Path(self.phone.out) / "line.pcap", {FIRST}, list(MORE)
        works = {"address": (self.pairs, self.found_again, self.one_phone, self.command, self.stranger, self.false_name, self.portal_runs_on,
                             self.app_open, self.household_without, self.household_another, self.app_open_away, self.no_key),
                 "address-gap": (self.pairs, self.app_open_away),
                 "address-token": (self.pairs, self.not_followed, self.no_address_offered),
                 "address-old": (self.pairs, self.stays_offline),
                 "address-key": (self.pairs, lambda: self.key_only(WITHOUT), lambda: self.key_only(ANOTHER))}[part]
        try:
            self.results.group(f"{part}/", lambda: self.all(part, works))
        finally:
            self.file.unlink(missing_ok=True)       # it has the keys of this run in it

    def all(self, part: str, works: tuple) -> None:
        for number, (name, work) in enumerate(zip(NAMES[part], works)):
            with self.results.check(name, go_on=number > 0) as seen:
                told = work()
                if told:
                    seen.append(told)

    # ---- helpers ----

    def asked(self, since: float = 0.0) -> list:
        return [a for a in asked(self.file.read_bytes() if self.file.is_file() else b"") if a[0] >= since]

    def phones(self) -> int:
        """How many phones the Portal knows, without showing any of their keys."""
        text = self.portal.app.device.shell("cat /data/data/com.immortal.launcher.debug/shared_prefs/remote_pairing.xml", must=False)
        found = re.search(r'<string name="sessions">(.*?)</string>', text, re.S)
        return len([line for line in re.split(r"\n|&#10;", found[1]) if line.strip()]) if found else 0

    def saved(self) -> list:
        """Only the addresses: the list has the keys too."""
        return [one["endpoint"] for one in json.loads(self.phone.sessions())["sessions"]]

    def move(self, to: str, restart: bool = True, away: float = 0) -> None:
        """A new address. `restart`: the launcher starts anew and so announces itself again. `away`: so long the Portal has none at all."""
        app = self.portal.app
        card = app.device.shell(f"grep -l {WIRE} /sys/class/net/*/address", must=False).split("/")
        if len(card) < 5:
            raise Unproven("the Portal has no second card")
        if restart:
            app.stop()
        app.device.shell(f"ip addr del {self.here}/24 dev {card[4]}")
        if away:
            self.phone.pause(away)
        app.device.shell(f"ip addr add {to}/24 dev {card[4]}")
        self.were.add(to)
        # the line is a new one for the phone too; only there: without its router's entry Android would make its Wi-Fi anew
        self.phone.device.shell(f"ip neigh flush dev {self.phone.card}", must=False)
        self.here = to
        self.portal.answers_names()                 # the way to the phone went with the old address
        if restart:
            app.home()
            self.portal.fleet.connect()
            self.portal.fleet.phone = ""

    def opened(self) -> float:
        """The app is ended and started: it searches once, at its start."""
        self.phone.stop()
        self.phone.join_names()
        begun = self.wall()
        self.phone.open()
        return begun

    def comes_back(self, begun: float) -> str:
        try:
            self.phone.connected(SOON / 2)          # twice as long on this slow machine (PAIRTEST_SLOW)
        except Fault as error:
            others = sorted({(a[1], a[2], a[3]) for a in self.asked(begun)})
            raise Fault(f"{error}; saved: {self.saved()}; asked (to, path, with key): {others[:12]}") from error
        took = self.wall() - begun
        if self.saved() != [f"http://{self.here}:{PORT}"]:
            raise Fault(f"“Connected”, but saved is {self.saved()}, the Portal is at {self.here}")
        return f"connected {took:.0f} s after the start, without a PIN; saved is {self.here}"

    # ---- the checks ----

    def pairs(self) -> str:
        phone = self.phone
        phone.wifi()
        print(f"the phone's addresses: {phone.line()}", flush=True)
        self.portal.answers_names()
        phone.install(self.apks / "candidate.apk", fresh=True)
        phone.only_at_home()
        phone.open()
        phone.press("Add a Portal")
        phone.wait_for("Pair a Portal")
        phone.write(0, f"http://{FIRST}:{PORT}")
        phone.pair(self.portal.pin(), address=False)
        phone.connected()
        self.before = self.phones()
        for _ in range(15):                         # the recording comes a moment later
            if any(a[1] == FIRST and a[3] for a in self.asked()):
                break
            phone.pause(1)
        else:
            size = self.file.stat().st_size if self.file.is_file() else "no file"
            raise Unproven(f"it is connected, but the kit does not see a request with a key on the line: {self.asked()[:8]}, {size} bytes")
        return f"to {FIRST}; the Portal knows {self.before} phone"

    def found_again(self) -> str:
        self.move(SECOND)
        return self.comes_back(self.opened())

    def must_be_back(self) -> None:
        if self.saved() != [f"http://{self.here}:{PORT}"]:
            raise Unproven(f"the phone did not find the Portal before: {self.saved()}")

    def one_phone(self) -> str:
        self.must_be_back()
        now = self.phones()
        if now != self.before:
            raise Fault(f"the Portal knew {self.before} phones, now {now}")
        return f"still {now}"

    def command(self) -> str:
        self.must_be_back()
        self.add_to_list("Plums")
        if not holding(self.portal.has("list"), "Plums"):
            raise Fault("it did not arrive")
        return "“Plums” is on the Portal's list"

    def key_went_to(self, since: float) -> set:
        return {a[1] for a in self.asked(since) if a[3]}

    def stranger(self) -> str:
        """Somebody else gets the address that the phone still has."""
        self.must_be_back()
        old = self.here
        self.phone.stop()
        self.move(THIRD)
        other = self.neighbour(old)
        try:
            begun = self.opened()
            told = self.comes_back(begun)
            self.phone.pause(10)
            first = next((a[0] for a in self.asked(begun) if a[1] == THIRD and a[3]), None)
            if first is None:
                raise Unproven("connected, but no request with a key to the new address was seen")
            questions = [a for a in self.asked(begun) if a[1] == old]
            late = [a[2] for a in questions if a[3] and a[0] > first]
            if late:
                raise Fault(f"after the Portal was found, a key still went to the old address: {late[:6]}")
            if not any(a[2] == "/remote/whereis" and not a[3] for a in questions):
                raise Unproven(f"the old address was not asked who it is: {[a[2] for a in questions][:8]}")
            early = sorted({a[2] for a in questions if a[3]})
            return f"{told}; the old address was asked who it is without a key; with a key before that, as known: {early or 'nothing'}; afterwards nothing"
        finally:
            other.leave()

    def false_name(self) -> str:
        """Somebody else says to be "Kit room" and passes every question on to the real one."""
        self.must_be_back()
        self.phone.stop()
        self.move(FOURTH)
        other = self.neighbour(FALSE, behind=FOURTH)
        other.says_it_is(NAME)
        try:
            self.phone.pause(3)
            begun = self.opened()
            told = self.comes_back(begun)
            self.phone.pause(5)
            to_it = [a for a in self.asked(begun) if a[1] == FALSE]
            if any(a[3] for a in to_it):
                raise Fault("a key went to the false one")
            if not to_it:
                raise Unproven(f"{told}, but the phone never asked the false one, so this proves nothing about it")
            return f"{told}; the false one was asked {len(to_it)} times, never with a key, and not believed"
        finally:
            other.leave()

    def portal_runs_on(self) -> str:
        """Nothing is started anew on the Portal, as after a new router: Android's own part must announce the new address."""
        self.must_be_back()
        self.phone.stop()
        self.move(self.more.pop(0), restart=False)
        return self.comes_back(self.opened())

    def stays_open(self, away: float) -> str:
        self.must_be_back()
        self.opened()                               # a search of its own start must not count for this one
        self.phone.connected()
        self.move(self.more.pop(0), restart=False, away=away)
        begun, want, moments = self.wall(), [f"http://{self.here}:{PORT}"], [120.0, 360.0] if away else []
        while self.saved() != want:
            if moments and self.wall() - begun > moments[0]:
                self.who_speaks(f"{moments.pop(0):.0f} s after the new address", begun)
            if self.wall() - begun > OPEN:
                self.who_speaks("at the end", begun)
                raise Fault(f"the open app did not find the Portal within {OPEN:.0f} s: {self.saved()}")
            if self.phone.join_names():
                print(f"   {self.wall() - begun:.0f} s after the new address the phone's names did not reach the line; now they do again", flush=True)
            self.phone.pause(2)
        took = self.wall() - begun
        self.phone.connected()
        return f"found {took:.0f} s after the Portal had its new address, with the app open all the time, no PIN"

    def who_speaks(self, when: str, since: float) -> None:
        """For a Portal that is not found: who asks and who answers on the line, minute by minute, and whether both can hear it at all."""
        print(f"-- {when}: the runner asks for the service itself and hears {ask_for_service() or 'nothing'}", flush=True)
        minutes = {}
        for at, source, what, where in names(self.file.read_bytes() if self.file.is_file() else b""):
            key = (int((at - since) // 60), source, what, where)
            minutes[key] = minutes.get(key, 0) + 1
        for (minute, source, what, where), count in sorted(minutes.items()):
            if minute >= -3:
                print(f"   minute {minute}: {source} {what} {count} times{' with ' + ', '.join(where) if where else ''}", flush=True)
        card = "$(basename $(dirname $(grep -l {} /sys/class/net/*/address)))"
        for who, device, commands in (
                ("Portal", self.portal.app.device, (f"ip maddr show dev {card.format(WIRE)}", "ip route show table 77", "ip rule", "ip -o addr show")),
                ("phone", self.phone.device, ("tc -s filter show dev wlan0 egress", f"tc -s filter show dev {card.format(PHONE_WIRE)} ingress",
                                              "ip maddr show dev wlan0", "ip -o addr show"))):
            for command in commands:
                told = device.shell(command, must=False)
                print(f"   {who}: {command.partition(' $(')[0]}: {' | '.join(line.strip() for line in told.splitlines())[:1100]}", flush=True)

    def app_open(self) -> str:
        return self.stays_open(0)

    def app_open_away(self) -> str:
        return f"the Portal without any address for {AWAY} s, then: {self.stays_open(AWAY)}"

    def household(self, says: dict) -> str:
        """Somebody else at the old address says that he has no household key, or another one. By that he may not get ours."""
        self.must_be_back()
        old = self.here
        self.phone.stop()
        self.move(self.more.pop(0))
        other = self.neighbour(old, household=says)
        try:
            begun = self.opened()
            self.phone.pause(20)
            if "with the household key" in other.given:
                raise Fault(f"the phone gave the household's key to a stranger at the old address ({other.given.count('with the household key')} times)")
            reached = sorted({(a[2], "with the pairing's key" if a[3] else "without a key") for a in self.asked(begun) if a[1] == old})
            if not reached:
                raise Unproven("the phone never spoke to the stranger, so this proves nothing")
            told = self.comes_back(begun)
            return f"he got no household key; what reached him: {reached}; then {told}"
        finally:
            other.leave()
            if self.saved() != [f"http://{self.here}:{PORT}"]:      # so that the next check has a phone that knows its Portal
                self.opened()
                self.phone.pause(20)

    def key_only(self, says: dict) -> str:
        """The same for an app that does not look for its Portal: the Portal goes, the stranger comes and goes, the Portal returns."""
        self.phone.stop()
        self.move(self.more.pop(0))
        other = self.neighbour(FIRST, household=says)
        try:
            begun = self.opened()
            self.phone.pause(30)
            reached = sorted({(a[2], "with the pairing's key" if a[3] else "without a key") for a in self.asked(begun) if a[1] == FIRST})
            if "with the household key" in other.given:
                raise Fault(f"the phone gave the household's key to a stranger at the old address ({other.given.count('with the household key')} times)")
            if not reached:
                raise Unproven("the phone never spoke to the stranger, so this proves nothing")
        finally:
            other.leave()
            self.phone.stop()
            self.move(FIRST)
        self.opened()
        self.phone.connected()
        about = "was asked about the household key" if any(path == "/remote/household" for path, _ in reached) else "was never asked about the household key"
        return f"he {about} and got none; what reached him: {reached}; the Portal is back, and the phone connected"

    def not_followed(self) -> str:
        """The real Portal is silent. Somebody at its old address takes the pairing's key there and proves nothing, so that the
        phone looks elsewhere; at a second address he says to be "Kit room" and proves it with that key. (If he proved himself at the old
        one too, the phone would have no reason to look any further.)"""
        phone, app = self.phone, self.portal.app
        self.knows = {"id": next(one["id"] for one in json.loads(phone.sessions())["sessions"])}
        phone.stop()
        card = app.device.shell(f"grep -l {WIRE} /sys/class/net/*/address", must=False).split("/")
        app.device.shell(f"ip addr del {FIRST}/24 dev {card[4]}")
        phone.device.shell(f"ip neigh flush dev {phone.card}", must=False)
        self.strangers = [self.neighbour(FIRST, knows=self.knows, proves=False), self.neighbour(FALSE, knows=self.knows)]
        self.strangers[1].says_it_is(NAME)
        phone.pause(3)
        begun = self.opened()
        phone.pause(SOON)
        if "token" not in self.knows:
            raise Unproven("the phone sent the stranger no key, so he had nothing to prove himself with")
        asked = [a for a in self.asked(begun) if a[1] == FALSE]
        if self.saved() != [f"http://{FIRST}:{PORT}"]:
            raise Fault(f"the phone moved to {self.saved()}")
        if any(a[3] for a in asked):
            raise Fault("a key went to the second address")
        return f"saved is still {FIRST}; the second address was asked {len(asked)} times, never with a key; he proved himself at {self.knows.get('proved', 'none')}"

    def no_address_offered(self) -> str:
        """Both addresses are his. So the field for the address must be empty; picking one from the list is the person's own doing."""
        phone = self.phone
        try:
            phone.top()
            phone.press("Pair again")
            phone.pause(12)                         # a search of the dialog's own would have ended by now
            there = phone.pairing_address()
            self.results.note("LOOK", "address-token/pair-again-names-no-address", phone.evidence("pair again"))
            if there:
                raise Fault(f"“Pair again” fills in {there}, which is the stranger's")
            return "“Pair again” opens with an empty address"
        finally:
            for one in self.strangers:
                one.leave()

    strangers = ()

    def household_without(self) -> str:
        return self.household(WITHOUT)

    def household_another(self) -> str:
        return self.household(ANOTHER)

    def no_key(self) -> str:
        """Over the whole run."""
        went = self.key_went_to(0.0)
        allowed = self.were
        if not went:
            raise Unproven("no request with a key was seen at all")
        if went - allowed:
            raise Fault(f"a key went to {sorted(went - allowed)}")
        return f"only to addresses that were the Portal's: {sorted(went)}"

    def stays_offline(self) -> str:
        """An older Portal does not know the question. If the phone were connected here too, the other part would prove nothing."""
        self.move(SECOND)
        begun = self.opened()
        self.phone.pause(2 * SOON)
        screen = self.phone.look()
        if screen.has("Connected") or self.saved() != [f"http://{FIRST}:{PORT}"]:
            raise Fault(f"connected without the Portal's part? saved: {self.saved()}")
        if self.key_went_to(begun) - {FIRST}:
            raise Fault(f"a key went to {self.key_went_to(begun)} without a proof")
        asked_new = [a for a in self.asked(begun) if a[1] == SECOND]
        return f"offline after {2 * SOON:.0f} s, as it must be; the new address was asked {len(asked_new)} times, never with a key"
