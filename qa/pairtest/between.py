# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""Stands between the phone and the launcher, on 127.0.0.1 only. It passes everything on unchanged, counts, and keeps the
launcher's last answer for each route. When told to it renames one field of the launcher's answers (to prove that the test can fail), or
adds an update offer (the launcher here has no way to GitHub, so it can never find one itself). Of the calls it notes only when the
phone asked, when a ring was handed over and when the phone said that it rings; it can hold every answer to that question back."""
import hashlib
import http.client
import json
import re
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

DROPPED = {"connection", "keep-alive", "transfer-encoding", "content-length", "host"}
MOST = 32 * 1024 * 1024
SECRET = re.compile(r"token|password|secret|^pin$|^key$|apikey", re.I)
POLL, SEND, SDP = "/remote/call/poll", "/remote/call/send", "/remote/call/offer"
OFFER = {"versionCode": 9999, "versionName": "9.999", "notes": "", "size": 1000}      # the shape of OtaWire.available


def renamed(value, old: str, new: str) -> tuple:
    """(the same with every field `old` called `new`, how many)"""
    if isinstance(value, dict):
        out, count = {}, 0
        for key, part in value.items():
            part, inner = renamed(part, old, new)
            out[new if key == old else key] = part
            count += inner + (key == old)
        return out, count
    if isinstance(value, list):
        parts = [renamed(part, old, new) for part in value]
        return [part for part, _ in parts], sum(count for _, count in parts)
    return value, 0


def call_words(route: str, body: bytes, answer: bytes) -> str:
    """What a request about calls was: "given" (a ring went to the phone), "rings" (the phone says that it rings), or nothing."""
    try:
        if route == POLL:
            messages = json.loads(json.loads(answer)["payload"]).get("msgs", [])
            return "given" if any(m["t"] == "call_ring" for m in messages) else ""
        said = json.loads(body or b"{}")
        return "rings" if route == SEND and said["t"] == "call_reply" and said["b"]["r"] == "r" else ""
    except (ValueError, KeyError, TypeError):
        return ""


def offered(who: str, sdp: str) -> str:
    """Which addresses one side offers for the call's sound. They are the emulators' own, no home's."""
    lines = [line.split() for line in sdp.splitlines() if line.startswith("a=candidate:")]
    return f"{who} " + (" ".join(sorted({f"{w[4]}/{w[2]}/{w[7]}" for w in lines if len(w) > 7})) or "no address")


def handed_over(answer: bytes) -> str:
    """The Portal's answer that carried a ring, without names and numbers: which messages, in their order, and whether it is in a call."""
    told = json.loads(json.loads(answer)["payload"])
    return f"messages {[m['t'] for m in told['msgs']]}, inCall {told.get('portal', {}).get('inCall')}, now {told.get('now')}"


def harmless(value):
    """Without anything that opens a door, also an invented one."""
    if isinstance(value, dict):
        return {key: "REMOVED" if SECRET.search(key) and isinstance(part, str) else harmless(part) for key, part in value.items()}
    return [harmless(part) for part in value] if isinstance(value, list) else value


class Between:
    def __init__(self, port: int):
        self.port, self.lock = port, threading.Lock()       # port: the launcher's, through adb
        self.rename, self.offer = None, False
        self.changed, self.seen, self.kept, self.phone_id = 0, {}, {}, ""
        self.sizes = []                             # of all settings at once, as they came: (bytes, how they were packed)
        self.addresses = []                         # what each side offered, of the calls since somebody cleared it
        self.handed, self.offers = "", []           # the last answer with a ring; what the Portal said to the phone's offers of sound
        self.hold, self.call_id, self.moments = 0.0, "", []         # moments: (time.monotonic(), "asked", "given" or "rings")
        between = self

        class Handler(BaseHTTPRequestHandler):
            def answer(self):
                between.pass_on(self)
            do_GET = do_POST = do_DELETE = do_OPTIONS = answer

            def log_message(self, *_):
                pass

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server.daemon_threads = True
        self.own_port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def stop(self) -> None:
        self.server.shutdown()
        self.server.server_close()

    def break_field(self, route: str = "", field: str = "") -> None:
        """No words: everything as the launcher says it."""
        with self.lock:
            self.rename, self.changed = (route, field) if route else None, 0

    def count(self, route: str) -> int:
        with self.lock:
            return self.seen.get(route, 0)

    def note(self, what: str) -> None:
        with self.lock:
            self.moments.append((time.monotonic(), what))

    def times(self, what: str, since: float) -> list:
        with self.lock:
            return [moment for moment, said in self.moments if said == what and moment > since]

    def asked(self, since: float) -> list:
        return self.times("asked", since)

    def given(self, since: float):
        return next(iter(self.times("given", since)), None)

    def rang(self, since: float):
        return next(iter(self.times("rings", since)), None)

    def pass_on(self, asked) -> None:
        length = int(asked.headers.get("Content-Length") or 0)
        if length > MOST:
            asked.send_error(413)
            return
        body = asked.rfile.read(length) if length else None
        route = asked.path.partition("?")[0]
        if route == POLL:
            self.note("asked")
        line = http.client.HTTPConnection("127.0.0.1", self.port, timeout=40)
        try:
            line.request(asked.command, asked.path, body, {k: v for k, v in asked.headers.items() if k.lower() not in DROPPED})
            reply = line.getresponse()
            status, headers, answer = reply.status, reply.getheaders(), reply.read()
        except (OSError, http.client.HTTPException):
            asked.close_connection = True           # as when the Portal is away
            return
        finally:
            line.close()
        if (asked.command, asked.path, status) == ("GET", "/remote/settings", 200):
            with self.lock:
                self.sizes.append((len(answer), dict((k.lower(), v) for k, v in headers).get("content-encoding", "not packed")))
        answer = self.look(asked.command, route, status, answer)
        if route == POLL and self.hold:
            time.sleep(self.hold)
        if words := call_words(route, body, answer):
            self.note(words)
            if words == "given":
                self.handed = handed_over(answer)
        if route == SDP:
            self.offers.append(status)
            try:
                self.addresses.append(offered("phone", json.loads(body)["sdp"]))
                self.addresses.append(offered("Portal", json.loads(json.loads(answer)["payload"])["sdp"]))
            except (ValueError, KeyError, TypeError):
                self.addresses.append(f"no answer with addresses, {status}")
        asked.send_response(status)
        for key, value in headers:
            if key.lower() not in DROPPED | {"date", "server"}:
                asked.send_header(key, value)
        asked.send_header("Content-Length", str(len(answer)))
        asked.send_header("Connection", "close")
        try:
            asked.end_headers()
            asked.wfile.write(answer)
        except OSError:
            pass

    def look(self, method: str, route: str, status: int, answer: bytes) -> bytes:
        with self.lock:
            self.seen[route] = self.seen.get(route, 0) + 1
            try:
                told = json.loads(answer)
            except ValueError:
                return answer                       # a picture
            if not isinstance(told, dict):
                return answer
            if route == "/remote/pair" and told.get("token"):       # RemoteSessionPolicy.idOf: never the token itself
                self.phone_id = hashlib.sha256(told["token"].encode()).hexdigest()[:16]
                self.call_id = "ph" + hashlib.sha256(f"hearthpane-phone|{told['token']}".encode()).hexdigest()[:16]      # CallPhoneId.of
            if status == 200 and "/call/" not in route:             # calls are signed for one moment: nothing to keep
                self.kept[f"{method} {route}"] = harmless(told)
            touched = 0
            if self.offer and route == "/remote/ota" and isinstance(told.get("ota"), dict):
                told["ota"].update(available=OFFER, status="available")
                touched = 1
            if self.rename and self.rename[0] == route:
                told, count = renamed(told, self.rename[1], self.rename[1] + "Z")
                self.changed += count
                touched += count
        return json.dumps(told).encode() if touched else answer

    def save(self, folder, note: str) -> int:
        folder.mkdir(exist_ok=True)
        with self.lock:
            kept = dict(self.kept)
        for name, told in kept.items():
            file = re.sub(r"[^a-z]+", "-", name.lower().replace("/remote/", "")).strip("-")
            (folder / f"{file}.json").write_text(json.dumps({"from": note, "asked": name, "answer": told}, indent=1, ensure_ascii=False) + "\n")
        return len(kept)
