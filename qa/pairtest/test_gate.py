# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""gate.py against a model of the two apps: a good one passes, and every fault is found by the check that is there for it."""
import contextlib
import hashlib
import io
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import gate                                                 # noqa: E402
from address import FIRST                                   # noqa: E402
from results import Fault, Results                          # noqa: E402


class Model(gate.GateTest):
    """The phone in a few lines. Time passes only with its pauses; once a second it asks whoever has the saved address."""
    def __init__(self, folder, results, wrong):
        self.wrong, self.now, self.seen, self.proven = wrong, 0.0, [], False
        self.open, self.stranger, self.told, self.calls, self.list = False, False, False, False, []
        self.old_launcher, self.old_app, self.fresh = "old-launcher" in wrong, "old-app" in wrong, True
        phone = mock.Mock(out=folder)
        phone.pause.side_effect = self.passes
        phone.leave.side_effect = lambda: setattr(self, "open", False)
        phone.stop.side_effect = lambda: setattr(self, "open", False)
        phone.bring.side_effect = lambda: setattr(self, "open", True)
        phone.wifi.side_effect = lambda: setattr(self, "proven", "keeps-proof" in wrong)
        phone.switch.return_value = (False, "box")
        phone.sessions.return_value = '{"sessions":[{"token":"abc"}]}'
        phone.notices.side_effect = lambda: [gate.INCOMING] if self.calls and "deaf" not in wrong else []
        phone.write.side_effect = lambda _, text: self.list.append(text)
        phone.look.side_effect = lambda: mock.Mock(has=lambda _: "asks-again" in wrong)
        phone.wait_for.side_effect = self.shows
        portal = mock.Mock()
        portal.call.side_effect = self.called
        portal.end_call.side_effect = lambda: setattr(self, "calls", False)
        portal.has.side_effect = lambda _: {"items": [{"text": t} for t in self.list]} if "loses" not in wrong else {}
        portal.until.side_effect = lambda _, find, *__: find()
        self.portal_photos, self.photo = [], False
        phone.press.side_effect = lambda label: setattr(self, "photo", self.photo or label.startswith("Send to"))
        phone.device.shell.side_effect = self.shell
        portal.app.device.shell.side_effect = lambda *_, **__: "\n".join(self.portal_photos)
        super().__init__(phone, portal, mock.Mock(), results, folder, "launcher")
        self.add_to_list = lambda *_: None

    def wall(self):
        self.now += 0.01
        return self.now

    def shell(self, command, **_):
        if command.startswith("content query"):
            return "Row: 0 _id=33, _data=/storage/emulated/0/Pictures/kit-gate.png"
        if command.startswith("dumpsys activity permissions"):
            return "" if "no-right" in self.wrong else "UriPermission{1 content://media/external/images/media/33 [user 0]}"
        if command.startswith("cmd jobscheduler"):
            if "no-job" in self.wrong:
                return "Could not find job"
            self.proven = False
            self.asks()
            if "job-leaks" in self.wrong:
                self.send("/remote/photo-upload", True)
            if self.photo and not self.stranger and "loses-photo" not in self.wrong:
                self.portal_photos.append("/sdcard/Pictures/kit-gate.png")
            return "Running job"
        return ""

    def called(self, peer):
        if peer != "ph" + hashlib.sha256(b"hearthpane-phone|abc").hexdigest()[:16]:
            raise AssertionError(peer)
        self.calls = True

    def shows(self, label, *_, **__):
        if label == gate.QUESTION and "silent" in self.wrong or label.startswith("Update") and "no-update-line" in self.wrong:
            raise Fault(f"no {label}")

    def passes(self, seconds):
        end = self.now + seconds
        while self.now < end:
            self.now += 1
            self.asks()

    def send(self, path, key):
        self.seen.append((self.now, FIRST, path, key))

    def asks(self):
        can = not self.stranger and not self.old_launcher
        if self.old_app or "key-first" in self.wrong:
            return self.send("/remote/call/poll", True)
        if not self.proven:
            self.send("/other" if "unasked" in self.wrong and self.stranger else gate.WHEREIS, False)
            self.proven = can
        if self.proven or self.old_launcher and (self.open or "leaks-closed" in self.wrong) or self.stranger and "leaks-to-stranger" in self.wrong:
            self.send("/remote/call/poll", True)
        return None

    def pairs(self):
        self.open = True

    def opened(self):
        self.open, self.proven, begun = True, False, self.wall()
        self.passes(3)
        return begun

    def asked(self, since=0.0):
        return [a for a in self.seen if a[0] >= since]

    def move(self, to, restart=True, away=0):
        self.here = to
        self.proven = False

    def neighbour(self, _):
        self.stranger = True
        return mock.Mock(leave=lambda: setattr(self, "stranger", False))


def outcome(part, *wrong):
    with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
        results = Results(list(gate.NAMES[part]), Path(folder), lambda _: "x.png")
        Model(Path(folder), results, wrong).run(part)
        return {name.partition("/")[2]: word for name, (word, _) in results.found.items()}


class Gate(unittest.TestCase):
    def test_the_picture_is_one(self):
        raw = gate.picture()
        size = int.from_bytes(raw[33:37], "big")
        self.assertEqual(len(gate.zlib.decompress(raw[41:41 + size])), 240 * (1 + 3 * 320))

    def test_good(self):
        self.assertEqual(set(outcome("gate").values()), {"PASS"})
        self.assertEqual(set(outcome("gate-photo").values()), {"PASS"})
        self.assertEqual(set(outcome("gate-old", "old-launcher").values()), {"PASS"})
        self.assertEqual(set(outcome("gate-seen", "old-app").values()), {"PASS"})

    def test_every_fault_is_found(self):
        for fault, name in {"key-first": "proof-before-the-key", "deaf": "rings-a-closed-app", "keeps-proof": "proof-again-after-new-wifi",
                            "leaks-to-stranger": "closed-app-and-a-stranger", "silent": "open-app-and-a-stranger",
                            "asks-again": "open-app-and-a-stranger", "loses": "what-waited-arrives-at-home",
                            "job-leaks": "shared-photo-waits", "loses-photo": "shared-photo-arrives"}.items():
            with self.subTest(fault):
                self.assertEqual(outcome("gate", fault)[name], "FAIL")
        self.assertEqual(outcome("gate", "leaks-to-stranger")["open-app-and-a-stranger"], "FAIL")
        self.assertEqual(outcome("gate-old", "old-launcher", "leaks-closed")["nothing-when-closed"], "FAIL")
        self.assertEqual(outcome("gate-old", "old-launcher", "no-update-line")["says-update"], "FAIL")

    def test_what_proves_nothing_is_no_pass(self):
        self.assertEqual(outcome("gate", "unasked")["closed-app-and-a-stranger"], "NOT RUN")
        self.assertEqual([outcome("gate", "no-job")[name] for name in ("shared-photo-waits", "shared-photo-arrives", "what-waited-arrives-at-home")],
                         ["NOT RUN", "NOT RUN", "PASS"])
        self.assertEqual(outcome("gate-photo", "no-right")["shared-photo-waits"], "NOT RUN")
        self.assertEqual(outcome("gate-seen")["the-stranger-gets-a-key"], "FAIL")


if __name__ == "__main__":
    unittest.main()
