# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""python3 -I qa/pairtest/test_pairtest.py: no device, no network but 127.0.0.1. The flow runs against a phone and a launcher of a few lines; without a
fault everything must PASS, and every check must FAIL for at least one planted fault."""
import contextlib
import http.client
import io
import json
import sys
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest import mock
from xml.sax.saxutils import quoteattr

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
sys.dont_write_bytecode = True

import between              # noqa: E402
import check                # noqa: E402
import pairtest             # noqa: E402
import phone                # noqa: E402
from pairtest import FERN, OFFERED, OWNER       # noqa: E402
from portal import NAME     # noqa: E402
from results import Fault, Results, Unproven                # noqa: E402
from screen import Screen   # noqa: E402

VERSION = (45, "1.8.22-household-preview")


def node(text="", box=(0, 0, 10, 10), click=False, kind="android.view.View", desc="", checked=False, focused=False, inner=""):
    yes = {True: "true", False: "false"}
    return (f'<node text={quoteattr(text)} content-desc={quoteattr(desc)} class="{kind}" package="{phone.PACKAGE}" clickable="{yes[click]}" '
            f'enabled="true" checked="{yes[checked]}" focused="{yes[focused]}" scrollable="false" '
            f'bounds="[{box[0]},{box[1]}][{box[2]},{box[3]}]">{inner}</node>')


def screen(*nodes):
    return Screen(f"<hierarchy>{node(box=(0, 0, 1080, 2400), inner=''.join(nodes))}</hierarchy>")


class FakePortal:
    """What the launcher has."""
    def __init__(self, wrong):
        self.wrong, self.people_here = wrong, [OWNER]
        self.told = {"list": {"items": []}, "timers": {"timers": []}, "reminders": {"reminders": []}, "chores": {"state": {"kids": [], "chores": []}},
                     "layout": {"layout": {"widgets": [{"kind": "timers"}]}}}
        self.settings, self.paired = {"groupsOn": True, "dropInsOn": False}, False

    def has(self, route):
        return self.told[route]

    def setting(self, _, key):
        return self.settings[key]

    def until(self, _, find, seconds=0):
        return find()

    def pin(self):
        return "123456"

    def people(self, people):
        self.people_here = list(people)

    def remove(self, _):
        self.paired = "removed-unseen" in self.wrong

    def start_timer(self, name):
        self.told["timers"]["timers"].append({"name": name, "state": "run", "durationMs": 1_800_000})

    def end_timers(self):
        self.told["timers"]["timers"] = []


class FakePhone(phone.Phone):
    """The phone app: the names of the methods are those of the real one, what they do is a model."""
    def __init__(self, folder, portal, between_, wrong=()):
        super().__init__(mock.Mock(), Path(folder), Path(folder), pause=lambda _: None)
        self.portal, self.between, self.wrong = portal, between_, wrong
        self.device.shell.return_value = "package:com.portalinstaller"
        self.at, self.have, self.paired, self.items, self.words, self.asked, self.widget = "", (0, ""), False, [], {}, "", ""

    def install(self, apk, fresh):
        if "refused" in self.wrong or f"refused-{apk.stem}" in self.wrong:
            raise Fault("refused")
        if fresh:
            self.paired, self.items = False, []
        elif "forgets" in self.wrong:
            self.paired = False
        elif "loses-list" in self.wrong:
            self.items = []
        self.have = VERSION if apk.stem == "candidate" else (39, apk.stem.removeprefix("from-") + "-x")
        if not fresh and "stays-old" in self.wrong:
            self.have = (39, "1.8.16-x")

    def version(self):
        return self.have

    def stop(self):
        pass

    def open(self):
        self.at = "Home"
    again = open

    def look(self):
        return screen(*(node(t, (10, 500 + 90 * i, 900, 560 + 90 * i), True) for i, t in enumerate(self.shown())))

    def broken(self, field):
        return self.between.rename and self.between.rename[1] == field

    def shown(self):
        told = self.portal.told
        if self.at == "Home":
            if not self.paired:
                return ["Connect your first Portal", "Add a Portal"]
            if not self.portal.paired:
                return [f"Pair {NAME} again", "Pair again"]
            offered = self.between.offer and not self.broken("ota") and "no-card" not in self.wrong
            return ["Connected", *([OFFERED, "Update now"] if offered else [])]
        if self.at == "List":
            return ["Household list", *self.items]
        if self.at == "Timers":
            return ["‹ Timers"] + [t["name"] for t in told["timers"]["timers"] if not self.broken("timers") and "blind" not in self.wrong]
        if self.at == "Reminders":
            return ["‹ Reminders"] + [r["title"] for r in told["reminders"]["reminders"] if not self.broken("reminders")]
        if self.at == "Chores":
            return ["‹ Chores"] + [c["t"] for c in told["chores"]["state"]["chores"]]
        if self.at == "Calls":
            return ["This home", NAME, "Offline" if "calls-offline" in self.wrong else "Available"]
        if self.at == "Settings":
            return ["Search settings", self.asked]
        return [self.at, "Forget this Portal?"]

    def wait(self, what, wanted, seconds=0, fault=False):
        found = wanted(self.look())
        if found:
            return found
        raise (Fault if fault else Unproven)(f"not there: {what}")

    def connected(self, seconds=0):
        if not self.paired or not self.portal.paired:
            raise Fault("not connected")

    def tab(self, label):
        self.at = label

    def top(self):
        pass

    def page(self, title, row):
        self.at = row

    def write(self, number, text):
        self.words[number] = text

    def pair(self, pin, address=True, title="Pair a Portal"):
        if "never-pairs" in self.wrong or "never-again" in self.wrong and title == f"Pair {NAME} again":
            return
        self.paired = self.portal.paired = True
        self.between.phone_id = "0123456789abcdef"

    def switch(self, title):
        key = {"Group calls": "groupsOn", "Drop-ins on this Portal": "dropInsOn"}.get(title)
        return (self.portal.settings[key] if key else True), (title, key)

    def tap(self, target):
        if not isinstance(target, tuple) or not target or target[0] not in ("Group calls", "Drop-ins on this Portal"):
            return
        key = target[1]
        if key == "dropInsOn":
            self.asked = "1 confirmed · 0 failed, not rejected" if "says-confirmed" in self.wrong else "0 confirmed · 1 failed"
            if "opens-door" in self.wrong:
                self.portal.settings[key] = True
        elif "setting-lost" not in self.wrong:
            self.portal.settings[key] = not self.portal.settings[key]

    def press(self, label, find=None):
        told, words, lost = self.portal.told, self.words, f"lost-{label}" in self.wrong
        timers, reminders = told["timers"]["timers"], told["reminders"]["reminders"]
        if lost:
            return
        if label == "Add":
            told["list"]["items"].append({"text": words[0]})
            self.items.append(words[0])
        elif label == "30 min":
            timers.append({"name": words[0], "state": "run", "durationMs": 1_800_000})
        elif label in ("Pause", "Cancel"):
            timers[-1]["state"] = {"Pause": "pause", "Cancel": "cancel"}[label]
        elif label == FERN:
            self.at = "edit"
        elif label == "Save":
            self.save(reminders)
        elif label == "Save layout" and self.widget:
            told["layout"]["layout"]["widgets"].append({"kind": "world_clock"})
        elif label == "Add Hearthpane widget":
            self.at, self.widget = "World clock", "world_clock"
        elif label == "Forget this Portal":
            self.at = "a question"
        elif label == "Forget" and "remembers" not in self.wrong:
            self.paired, self.at = False, "Home"

    def save(self, reminders):
        state = self.portal.told["chores"]["state"]
        if self.at == "edit":
            reminders[0]["title"], self.at = self.words[0], "Reminders"
            if "to-home" in self.wrong:
                reminders[0].update({"person": "", "for": "Home"})
        elif self.at == "Reminders":
            person, name = ("", "Home") if "no-owner" in self.wrong else OWNER
            reminders.append({"title": self.words[0], "person": person, "for": name})
        elif self.words[0] == "Cleo":
            state["kids"].append({"n": "Cleo"})
        else:
            state["chores"].append({"t": self.words[0]})

    def evidence(self, name):
        return "shots/x.png"


class FakeBetween:
    def __init__(self):
        self.rename, self.offer, self.changed, self.phone_id = None, False, 0, ""

    def break_field(self, route="", field=""):
        self.rename, self.changed = ((route, field) if route else None), int(bool(route))

    def save(self, folder, note):
        return 12


def outcome(*wrong, before=lambda p: None):
    with tempfile.TemporaryDirectory() as folder, contextlib.redirect_stdout(io.StringIO()):
        apks = Path(folder)
        (apks / "version").write_text(f"{VERSION[0]} {VERSION[1]}\n")
        for name in ("candidate", *(f"from-{old}" for old in pairtest.OLD)):
            (apks / f"{name}.apk").write_text("")
        way, portal = FakeBetween(), FakePortal(wrong)
        handset = FakePhone(folder, portal, way, wrong)
        results = Results([n for names in pairtest.NAMES.values() for n in names], apks, handset.evidence)
        test = pairtest.PairTest(handset, portal, way, results, apks, "launcher")
        before(test)
        for part in pairtest.NAMES:
            test.run(part)
        return results.found


FAULTS = {
    "refused": [f"update-{old}/installs" for old in pairtest.OLD],
    "never-pairs": [f"update-{old}/pairs" for old in pairtest.OLD],
    "stays-old": [f"update-{old}/updates" for old in pairtest.OLD],
    "forgets": [f"update-{old}/still-paired" for old in pairtest.OLD],
    "loses-list": [f"update-{old}/keeps-its-list" for old in pairtest.OLD],
    "calls-offline": [*(f"update-{old}/keeps-the-key" for old in pairtest.OLD), "pair/contacts"],
    "lost-Add": ["pair/list"], "lost-Pause": ["pair/timer-from-the-phone"], "blind": ["pair/timer-from-the-portal"],
    "no-owner": ["pair/reminder-with-owner"], "to-home": ["pair/reminder-owner-elsewhere"], "lost-Save": ["pair/chore"],
    "setting-lost": ["pair/setting"], "opens-door": ["pair/locked-switch"], "says-confirmed": ["pair/locked-switch"],
    "lost-Save layout": ["pair/layout"], "no-card": ["pair/update-card"], "removed-unseen": ["again/removed-says-so"],
    "never-again": ["again/pairs-again"], "remembers": ["again/forgotten"]}


class Flow(unittest.TestCase):
    def test_good(self):
        self.assertEqual({n: t for n, t in outcome().items() if t[0] != "PASS"}, {})

    def test_every_fault_is_found(self):
        proven = set()
        for fault, names in FAULTS.items():
            with self.subTest(fault):
                found = outcome(fault)
                self.assertEqual({n: found[n] for n in names if found[n][0] != "FAIL"}, {})
                self.assertNotIn("mistake in the kit", str(found))
            proven |= set(names)
        # these three fail when the check does NOT notice (below); the last pairing is the same step as the first; fixtures judge nothing
        self.assertEqual({n for names in pairtest.NAMES.values() for n in names} - proven, {*pairtest.RED, "again/pairs-anew", *pairtest.FIXTURES})

    def test_a_check_that_sees_nothing_is_told(self):
        def deaf(test):
            test.sees_timer = test.sees_update = lambda: None
            test.sees_reminder = lambda _: None
        found = outcome(before=deaf)
        self.assertEqual([found[name][0] for name in pairtest.RED], ["FAIL"] * 3)

    def test_an_older_version_that_is_missing_is_not_run(self):
        found = outcome(before=lambda test: (test.apks / "from-1.8.16.apk").unlink())
        self.assertEqual({found[n][0] for n in pairtest.UPDATES if "1.8.16" in n}, {"NOT RUN"})
        self.assertEqual({found[n][0] for n in pairtest.UPDATES if "1.8.21" in n}, {"PASS"})


class Hands(unittest.TestCase):
    """The real Phone on made-up screens."""
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.phone = phone.Phone(mock.Mock(), Path(folder.name), Path(folder.name), pause=lambda _: None)
        self.taps = []
        self.phone.tap = lambda box: self.taps.append(tuple(box))

    def shows(self, *nodes):
        self.phone.look = lambda: screen(*nodes)

    def test_the_tab_is_the_one_at_the_bottom(self):
        self.shows(node("Home", (40, 600, 500, 700), True), node("Home", (0, 2130, 180, 2330), True))
        self.phone.tab("Home")
        self.shows(node("Home", (40, 600, 500, 700), True), node("Home", (0, 2130, 180, 2330)))        # as the open tab tells it
        self.phone.tab("Home")
        self.assertEqual(self.taps, [(0, 2130, 180, 2330)] * 2)

    def test_the_switch_of_the_right_row(self):
        self.shows(node("A", (40, 600, 500, 700)), node(box=(900, 610, 1030, 690), click=True),
                   node("B", (40, 900, 500, 1000)), node(box=(900, 910, 1030, 990), click=True, checked=True))
        self.assertEqual(self.phone.switch("B"), (True, (900, 910, 1030, 990)))
        self.assertEqual(self.phone.switch("A"), (False, (900, 610, 1030, 690)))

    def test_writing_into_the_second_field(self):
        text = {"now": ""}
        self.phone.look = lambda: screen(node("http", (40, 900, 1000, 1000), True, "android.widget.EditText"),
                                         node(text["now"], (40, 1100, 1000, 1200), True, "android.widget.EditText", focused=True))

        def types(command, **_):
            if command.startswith("input text"):
                text["now"] = command.split("'")[1].replace("%s", " ")
            elif "KEYCODE_DEL" in command:
                text["now"] = ""
        self.phone.device.shell.side_effect = types
        self.phone.write(1, "123456")
        self.assertEqual((self.taps, text["now"]), ([(40, 1100, 1000, 1200)], "123456"))

    def typing(self, before, after, dead=()):
        """A field with the cursor between `before` and `after`, where KEYCODE_MOVE_END comes too early to count."""
        field = [before, after]
        self.phone.look = lambda: screen(node("".join(field), (40, 900, 1000, 1000), True, "android.widget.EditText", focused=True))

        def types(command, **_):
            if command.startswith("input text"):
                field[0] += command.split("'")[1].replace("%s", " ")
            for key in command.split()[2:] if command.startswith("input keyevent") else ():
                if key == "KEYCODE_DEL" and key not in dead:
                    field[0] = field[0][:-1]
                elif key == "KEYCODE_FORWARD_DEL" and key not in dead:
                    field[1] = field[1][1:]
        self.phone.device.shell.side_effect = types
        return field

    def test_the_cursor_in_the_middle_of_the_old_text(self):
        field = self.typing("http://127.0.0.1:87", "23")
        self.phone.write(0, phone.ADDRESS)
        self.assertEqual("".join(field), phone.ADDRESS)

    def test_nothing_is_typed_into_a_field_that_is_not_empty(self):
        self.phone.wait = lambda what, wanted, *_, **__: wanted(self.phone.look()) or self.fail_as_a_wait(what)
        field = self.typing("http://127.0.0.1:87", "23", dead=("KEYCODE_FORWARD_DEL",))
        self.assertRaises(Unproven, self.phone.write, 0, phone.ADDRESS)
        self.assertEqual("".join(field), "23")

    def fail_as_a_wait(self, what):
        raise Unproven(what)

    def test_a_sheet_is_pulled_up(self):
        up = []
        self.phone.device.shell.side_effect = lambda command, **_: up.append(command)
        self.phone.look = lambda: screen(node(desc="Drag handle", box=(498, 1258, 582, 1269)), *([node("Save", (800, 2200, 1000, 2300), True)] if up else []))
        self.phone.press("Save")
        self.assertEqual((up, self.taps), (["input swipe 540 1263 540 163 400"], [(800, 2200, 1000, 2300)]))

    def test_never_pressed(self):
        self.shows(node("Update now", (0, 0, 500, 100), True))
        self.assertRaises(ValueError, self.phone.press, "Update now")


class Way(unittest.TestCase):
    """between.py against a real little server."""
    ANSWERS = {"/remote/timers": {"ok": True, "timers": [{"name": "x", "timers": 1}], "token": "abc"}, "/remote/pair": {"ok": True, "token": "abc"},
               "/remote/ota": {"ok": True, "ota": {"available": None, "status": "idle"}}}

    def setUp(self):
        case = self

        class Server(BaseHTTPRequestHandler):
            def do_POST(self):
                case.got = (self.path, self.headers.get("Authorization"), self.rfile.read(int(self.headers.get("Content-Length") or 0)))
                body = json.dumps(case.ANSWERS.get(self.path.partition("?")[0], {"ok": False})).encode()
                self.send_response(200 if self.path.partition("?")[0] in case.ANSWERS else 404)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
            do_GET = do_POST

            def log_message(self, *_):
                pass
        self.server = HTTPServer(("127.0.0.1", 0), Server)
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.way = between.Between(self.server.server_address[1])
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        self.addCleanup(self.way.stop)

    def ask(self, path, method="GET", body=None):
        line = http.client.HTTPConnection("127.0.0.1", self.way.own_port, timeout=5)
        line.request(method, path, body, {"Authorization": "Bearer t"})
        reply = line.getresponse()
        told = reply.status, json.loads(reply.read())
        line.close()
        return told

    def test_unchanged(self):
        self.assertEqual(self.ask("/remote/timers?a=1"), (200, self.ANSWERS["/remote/timers"]))
        self.assertEqual(self.got[:2], ("/remote/timers?a=1", "Bearer t"))
        self.ask("/remote/timers", "POST", b"words")
        self.assertEqual(self.got[2], b"words")
        self.assertEqual((self.ask("/remote/none")[0], self.way.count("/remote/timers")), (404, 2))

    def test_renamed_and_back(self):
        self.way.break_field("/remote/timers", "timers")
        self.assertEqual(self.ask("/remote/timers")[1]["timersZ"], [{"name": "x", "timersZ": 1}])
        self.assertEqual((self.way.changed, self.ask("/remote/ota")[1]), (2, self.ANSWERS["/remote/ota"]))
        self.way.break_field()
        self.assertEqual(self.ask("/remote/timers")[1], self.ANSWERS["/remote/timers"])

    def test_offer(self):
        self.way.offer = True
        self.assertEqual(self.ask("/remote/ota")[1]["ota"]["available"]["versionName"], "9.999")
        self.way.break_field("/remote/ota", "ota")
        self.assertIn("otaZ", self.ask("/remote/ota")[1])

    def test_fixtures_have_no_token(self):
        self.ask("/remote/pair", "POST", b"{}")
        self.ask("/remote/timers")
        self.assertRegex(self.way.phone_id, r"^[0-9a-f]{16}$")
        with tempfile.TemporaryDirectory() as folder:
            self.assertEqual(self.way.save(Path(folder) / "f", "x"), 2)
            text = "".join(p.read_text() for p in (Path(folder) / "f").iterdir())
            self.assertNotIn("abc", text)
            self.assertIn("REMOVED", text)

    def test_the_size_of_all_settings(self):
        with mock.patch.dict(self.ANSWERS, {"/remote/settings": {"ok": True}}):
            self.ask("/remote/settings")
            self.ask("/remote/settings?domain=calling")
        self.assertEqual(self.way.sizes, [(len(json.dumps({"ok": True})), "not packed")])

    def test_the_launcher_away(self):
        self.way.port = 1
        self.assertRaises((OSError, http.client.HTTPException), self.ask, "/remote/timers")



class Marks(unittest.TestCase):
    """Android drops lines when many come at once: the mark is written again until it is in the file."""
    def log(self, folder, lost):
        path, written = Path(folder) / "logcat.txt", []

        def shell(command, **_):
            if command.startswith("log -t"):
                written.append(command)
                if len(written) > lost:
                    with path.open("a") as file:
                        file.write(f"01-02 16:04:18.814  1  1 I {check.MARK}: {command.split()[-1]}\n")
            return ""
        path.write_text("")
        device = mock.Mock(shell=shell)
        return check.Log(device, path), written

    def test_dropped_mark_is_written_again(self):
        with tempfile.TemporaryDirectory() as folder, mock.patch.object(check.time, "sleep"):
            log, written = self.log(folder, lost=3)
            self.assertEqual(len(written), 4)
            self.assertIn("end", log.end())
            self.assertEqual(len(written), 5)

    def test_mark_that_never_arrives_is_said(self):
        with tempfile.TemporaryDirectory() as folder, mock.patch.object(check.time, "sleep"):
            log, written = self.log(folder, lost=1000)
            self.assertEqual(len(written), check.TRIES)
            self.assertRaisesRegex(Unproven, "no begin mark", log.end)


if __name__ == "__main__":
    unittest.main()
