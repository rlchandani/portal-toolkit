# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""The Portal's half of finding it at a new address: POST /remote/whereis, asked from the runner, straight over the line to the emulator
(run.sh). The proof names the address that was called, and the Portal compares it with its own end of the connection. So its answers tell
how it sees its own address. The launcher is the released 1.401 with whereis-on-1401.patch; the kit knows a pairing's key only because it
has the launcher make one for tests."""
import hashlib
import hmac
import http.client
import json
import secrets

from pairtest import PairTest
from portal import FACE_ADDRESS
from results import Fault, Unproven

NAMES = {"whereis": ("whereis/plain-ipv4", "whereis/not-written-as-ipv6", "whereis/not-through-a-detour", "whereis/nobody-else",
                     "whereis/no-key-sent")}
PORT = 8723
LABEL = b"hearthpane-where-v1"


def proof(word: str, token: str, *parts) -> str:
    """RemoteWhereis.askProof and hereProof."""
    key = hmac.new(token.encode(), LABEL, hashlib.sha256).digest()
    return hmac.new(key, "|".join(map(str, (word, *parts))).encode(), hashlib.sha256).hexdigest()


class WhereisTest(PairTest):
    place = (FACE_ADDRESS, PORT)

    def run(self, part: str) -> None:
        self.results.group("whereis/", self.all)

    def all(self) -> None:
        self.token = self.portal.fleet.as_phone()
        for name, work in zip(NAMES["whereis"], (self.plain, self.mapped, self.detour, self.stranger, self.clean)):
            with self.results.check(name, go_on=True) as seen:
                seen.append(work())

    def ask(self, named: str, token: str = "", place: tuple = (), method: str = "POST") -> tuple:
        """(status, answer, nonce): asks at `place` with a proof that names the address `named`."""
        nonce = secrets.token_hex(16)
        body = json.dumps({"n": nonce, "ask": proof("ask", token or self.token, nonce, named, PORT)})
        line = http.client.HTTPConnection(*(place or self.place), timeout=10)
        try:
            line.request(method, "/remote/whereis", body, {"Content-Type": "application/json"})
            reply = line.getresponse()
            return reply.status, json.loads(reply.read() or b"{}"), nonce
        except (OSError, http.client.HTTPException, ValueError) as error:
            raise Unproven(f"no answer over the line: {type(error).__name__}: {error}") from error
        finally:
            line.close()

    def knows_us(self) -> None:
        """Without this a 404 could mean anything."""
        if not self.good:
            raise Unproven("the right question was not answered either, so this 404 would say nothing")

    good = False

    def plain(self) -> str:
        status, told, nonce = self.ask(FACE_ADDRESS)
        if status != 200:
            raise Fault(f"asked at {FACE_ADDRESS} with a proof that names it: {status} {told}. The Portal sees another address of its own, or "
                        "does not know the pairing")
        if told.get("here") != proof("here", self.token, nonce, FACE_ADDRESS, PORT, told.get("id")):
            raise Fault("200, but the Portal's own proof is wrong")
        self.good = True
        return f"200 and a right proof for {FACE_ADDRESS}:{PORT}"

    def refused(self, what: str, answer: tuple) -> str:
        if answer[0] != 404:
            raise Fault(f"{what}: {answer[0]} {answer[1]}")
        return f"{what}: 404"

    def mapped(self) -> str:
        self.knows_us()
        return self.refused(f"named ::ffff:{FACE_ADDRESS}", self.ask(f"::ffff:{FACE_ADDRESS}"))

    def detour(self) -> str:
        """Through adb, as through somebody who passes the question on."""
        self.knows_us()
        return self.refused(f"the same proof for {FACE_ADDRESS}, passed on by another", self.ask(FACE_ADDRESS, place=("127.0.0.1", self.portal.fleet.port)))

    def stranger(self) -> str:
        self.knows_us()
        told = self.refused("a proof with another key", self.ask(FACE_ADDRESS, token=secrets.token_urlsafe(32)))
        unknown = self.portal.fleet.get("/remote/no-such-path", "")
        odd = self.ask(FACE_ADDRESS, token=secrets.token_urlsafe(32))
        if (odd[0], odd[1]) != (unknown[0], json.loads(unknown[1] or "{}")):
            raise Fault(f"{told}, but a path that does not exist answers differently: {unknown}")
        return f"{told}, the same as for a path that does not exist"

    def clean(self) -> str:
        """The answer gives away nothing that opens the Portal."""
        self.knows_us()
        status, told, _ = self.ask(FACE_ADDRESS)
        if status != 200 or self.token in json.dumps(told) or set(told) != {"ok", "id", "here"}:
            raise Fault(f"{status}, with {sorted(told)}")
        return f"the answer has only {', '.join(sorted(told))}"
