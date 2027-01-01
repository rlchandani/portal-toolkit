# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_whereis.py: no device, no network but 127.0.0.1. A Portal of a few lines, with and without planted faults."""
import contextlib
import io
import json
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import whereis              # noqa: E402
from portal import FACE_ADDRESS                             # noqa: E402
from results import Results # noqa: E402

TOKEN, ID = "kit-token", "portal-id"
MISSING = {"ok": False, "error": "not_found"}


def server(here: str, *wrong):
    """A Portal that sees `here` as its own address."""
    class Handler(BaseHTTPRequestHandler):
        def do_POST(self):
            body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
            right = body["ask"] == whereis.proof("ask", TOKEN, body["n"], here, whereis.PORT) or "believes-all" in wrong
            told = {"ok": True, "id": ID, "here": whereis.proof("here", TOKEN, body["n"], here, whereis.PORT, ID)} if right else MISSING
            if right and "talks" in wrong:
                told["token"] = TOKEN
            if right and "bad-proof" in wrong:
                told["here"] = "0" * 64
            if not right and "explains" in wrong:
                told = {"ok": False, "error": "wrong_proof"}
            answer = json.dumps(told).encode()
            self.send_response(200 if right else 404)
            self.send_header("Content-Length", str(len(answer)))
            self.end_headers()
            self.wfile.write(answer)

        def log_message(self, *_):
            pass
    made = HTTPServer(("127.0.0.1", 0), Handler)
    threading.Thread(target=made.serve_forever, daemon=True).start()
    return made


def outcome(*wrong):
    straight = server(f"::ffff:{FACE_ADDRESS}" if "sees-ipv6" in wrong else FACE_ADDRESS, *wrong)
    detour = server(FACE_ADDRESS if "blind-to-detours" in wrong else "127.0.0.1", *wrong)
    try:
        with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
            portal = mock.Mock()
            portal.fleet.as_phone.return_value, portal.fleet.port = TOKEN, detour.server_address[1]
            portal.fleet.get.return_value = (404, json.dumps(MISSING))
            results = Results(list(whereis.NAMES["whereis"]), Path(folder), lambda _: "x.png")
            test = whereis.WhereisTest(mock.Mock(), portal, mock.Mock(), results, Path(folder), "launcher")
            test.place = straight.server_address
            test.run("whereis")
            return {name.partition("/")[2]: word for name, (word, _) in results.found.items()}
    finally:
        for one in (straight, detour):
            one.shutdown()
            one.server_close()


class Flow(unittest.TestCase):
    def test_all(self):
        good = outcome()
        self.assertEqual(set(good.values()), {"PASS"})
        rest = dict.fromkeys(list(good)[1:], "NOT RUN")
        self.assertEqual(outcome("sees-ipv6"), {"plain-ipv4": "FAIL", **rest})
        self.assertEqual(outcome("bad-proof"), {"plain-ipv4": "FAIL", **rest})
        for wrong, name in (("blind-to-detours", "not-through-a-detour"), ("explains", "nobody-else"), ("talks", "no-key-sent")):
            self.assertEqual([n for n, word in outcome(wrong).items() if word != "PASS"], [name])
        self.assertEqual(outcome("believes-all")["not-written-as-ipv6"], "FAIL")


if __name__ == "__main__":
    unittest.main()
