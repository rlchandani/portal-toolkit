# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_nearby.py: no device. A model of a phone that finds the Portal, or stops at one of the steps."""
import contextlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import nearby               # noqa: E402
from portal import NAME     # noqa: E402
from results import Fault, Results, Unproven                # noqa: E402
from test_connect import HEAD, packet                       # noqa: E402
from test_pairtest import node, screen                      # noqa: E402


def outcome(*wrong):
    with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
        out = Path(folder)
        sources = [s for s, word in ((nearby.PORTAL, "silent"), (nearby.PHONE, "elsewhere")) if word not in wrong]
        (out / "line.pcap").write_bytes(HEAD + b"".join(packet(1, s, nearby.GROUP, b"x" + nearby.SERVICE) for s in sources) +
                                        packet(1, nearby.PHONE, nearby.GROUP, b"another service"))
        phone = mock.Mock(out=out)
        words = [] if "unseen" in wrong else [NAME]

        def wait(what, wanted, *_, **__):
            if found := wanted(screen(*(node(w, (0, 500, 900, 600), True) for w in words))):
                return found
            raise Unproven(what)
        phone.wait = wait
        phone.look.return_value = screen(node(NAME))
        phone.device.shell.return_value = ""
        phone.sessions.return_value = '{"endpoint":"http:\\/\\/%s:8723"}' % ("127.0.0.1" if "detour" in wrong else nearby.PORTAL)
        portal = mock.Mock()
        portal.until = lambda _, find, seconds=0: find()
        results = Results(list(nearby.NAMES["nearby"]), out, lambda _: "x.png")
        nearby.NearbyTest(phone, portal, mock.Mock(), results, out, "launcher").run("nearby")
        return {name: word for name, (word, _) in results.found.items()}


class Flow(unittest.TestCase):
    def test_all(self):
        names = nearby.NAMES["nearby"]
        self.assertEqual(outcome(), dict.fromkeys(names, "PASS"))
        for number, wrong in enumerate(("silent", "elsewhere")):
            self.assertEqual([n for n, word in outcome(wrong).items() if word != "PASS"], [names[number]])
        self.assertEqual([outcome("unseen")[n] for n in names[2:]], ["NOT RUN"] * 2)
        self.assertEqual(outcome("detour")[names[3]], "FAIL")
        self.assertTrue(issubclass(Fault, Exception))


if __name__ == "__main__":
    unittest.main()
