# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""The launcher's side: a made-up household with two people, its pairing code on its own screen, and what it really has saved, asked
through its own doors (household.Fleet). The phone's screen is never believed alone."""
import json
import re

import household
from device import PACKAGE, SLOW, TMP, App, eleven_o_clock
from results import Unproven

NAME = "Kit room"
FACE, FACE_ADDRESS = "dummy0", "192.168.77.2"       # RemotePairUi.kt shows a code only when the Portal has an address at home
CODE = re.compile(r"\d{3} ?\d{3}")


class Portal:
    def __init__(self, app: App):
        self.app, self.fleet = app, household.Fleet(app)
        self.shows_code = False

    def prepare(self, launcher) -> str:
        app, zone = self.app, eleven_o_clock()
        for command in ("svc wifi disable", "svc data disable", "settings put global auto_time 0", "settings put global auto_time_zone 0",
                        f"service call alarm 3 s16 {zone}", f"setprop persist.sys.timezone {zone}", "settings put global hide_error_dialogs 1",
                        "settings put global stay_on_while_plugged_in 7", "settings put system screen_off_timeout 2147483647",
                        "settings put secure screensaver_enabled 0", "settings put secure immersive_mode_confirmations confirmed",
                        "settings put global policy_control 'immersive.status=*'", "settings put system accelerometer_rotation 0"):
            app.device.shell(command)
        app.device.shell("locksettings set-disabled true", must=False)
        app.device.shell("input keyevent KEYCODE_WAKEUP", must=False)
        app.device.shell("wm dismiss-keyguard", must=False)
        self.address()
        app.device.run("install", "-r", "-t", "-g", launcher / "launcher.apk", seconds=240)
        app.device.run("push", launcher / "eyes.jar", f"{TMP}/eyes.jar")
        app.set_size("plus")
        app.write_prefs("immortal_help", {"seen": True})
        self.fresh()
        return f"{(launcher / 'version').read_text().strip()}; {app.choose_eyes()}"

    def address(self) -> None:
        """An address that leads nowhere. Without one the launcher shows no code; then it is asked for one through the door for tests."""
        shell = self.app.device.shell
        shell(f"ip link add {FACE} type dummy", must=False)         # Android has one from the start; then this fails
        said = []
        for face in (FACE, "radio0", "eth0", "wlan0"):
            said.append(shell(f"ip link set {face} up; ip addr add {FACE_ADDRESS}/24 dev {face}; ip addr show {face}", must=False))
            if FACE_ADDRESS in said[-1]:
                self.shows_code = True
                return
        print("no address for the launcher:", " | ".join(" ".join(words.split())[-300:] for words in said), flush=True)

    def fresh(self, people: tuple = household.PEOPLE) -> None:
        """A start with these people. Without a word about people everything else stays as it is."""
        app = self.app
        app.stop()
        now, _ = app.now()
        self.fleet.seed()
        app.write_prefs("fleet_agent", {"enabled": True, "token": self.fleet.token, "name": NAME})
        app.write_prefs("hearthpane_whos_there", household.prefs(now))
        app.write_prefs("immortal_chime", {"quiet_hours_on": False})
        self.people(people, now)

    def people(self, people: tuple, now: int = 0) -> None:
        """Only who lives here changes; paired phones, lists and reminders stay."""
        app = self.app
        app.stop()
        told = household.people(now or app.now()[0])
        ids = [number for number, _ in people]
        told = {**told, "people": [p for p in told["people"] if p["id"] in ids], "templates": [t for t in told["templates"] if t["person"] in ids]}
        household.seal(app, [(*household.PEOPLE_FILE, json.dumps(told))])
        app.home()
        self.fleet.connect()
        self.fleet.phone = ""
        status = self.fleet.status()
        if status.get("enrolled") != len(people):
            raise Unproven(f"the launcher has other people than {len(people)} made-up ones: {json.dumps(status)[:160]}")

    def pin(self) -> str:
        """From its screen, as a person reads it."""
        app = self.app
        if not self.shows_code:
            return self.fleet.post("/action", {"action": "phone_test_session", "op": "pin"})["pin"]
        app.start("RemotePairActivity")
        app.press("Show pairing code")
        code = app.wait("a pairing code", lambda s: next((t for t in s.texts if CODE.fullmatch(t)), None), 20)
        return code.replace(" ", "")

    def remove(self, phone_id: str) -> None:
        """What "Remove" in Settings does (RemotePairing.revokeSession), through the door for tests."""
        told = self.fleet.post("/action", {"action": "phone_test_session", "op": "revoke_id", "id": phone_id})
        if not told.get("removed"):
            raise Unproven("the launcher does not know this phone")

    # ---- what it has ----

    def has(self, route: str) -> dict:
        status, text = self.fleet.get(f"/remote/{route}", self.fleet.as_phone())
        if status != 200:
            raise Unproven(f"{route}: {status} {text[:120]}")
        return json.loads(text)

    def setting(self, domain: str, key: str):
        for part in self.has(f"settings?domain={domain}")["settings"]["domains"]:
            for control in part["controls"]:
                if control["key"] == key:
                    return control["value"]
        raise Unproven(f"{domain}.{key} is not there")

    def until(self, what: str, find, seconds: float = 15):
        """The first thing `find()` gives, or None."""
        for _ in range(round(seconds * SLOW)):
            found = find()
            if found:
                return found
            self.app.pause(1)
        return find()

    def start_timer(self, name: str) -> None:
        self.fleet.post("/remote/timers", {"action": "start", "name": name, "durationMs": 1_800_000, "from": NAME}, self.fleet.as_phone())

    def end_timers(self) -> None:
        """Nothing may ring later."""
        for timer in self.has("timers")["timers"]:
            if timer["state"] in ("run", "pause", "ring"):
                self.fleet.post("/remote/timers", {"action": "cancel", "id": timer["id"]}, self.fleet.as_phone())


__all__ = ["NAME", "PACKAGE", "Portal"]
