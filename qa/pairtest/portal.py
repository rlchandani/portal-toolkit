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
SOUND_ADDRESS, PHONE_WIFI = "10.0.3.16", "10.0.2.16"
WIRE = "02:15:b2:77:00:02"                          # run.sh gives the Portal this second network card for a call's sound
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
        card = shell(f"grep -l {WIRE} /sys/class/net/*/address", must=False)
        if card.startswith("/sys/class/net/"):
            face = card.split("/")[4]
            said = shell(f"ip link set {face} up; ip addr add {FACE_ADDRESS}/24 dev {face}; ip rule add to 192.168.77.0/24 lookup main pref 500; "
                         f"ip addr show {face}", must=False)
            print(f"the Portal's card for calls: {' '.join(said.split())[-300:]}", flush=True)
            if FACE_ADDRESS in said:
                self.shows_code = True
                return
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

    # ---- calls: /perf/calling, which only a build with -PportalCallLoopback=true answers ----

    def calling(self) -> dict:
        """{"call": {"phase", ...}} while there is one, {"ended": {"reason"}} afterwards, until end_call()."""
        status, text = self.fleet.get("/perf/calling")
        if status != 200:
            raise Unproven(f"this launcher tells nothing about calls: {status} {text[:120]}")
        return json.loads(text)

    def sound(self) -> str:
        """A way for a call's sound. WebRTC only offers the address of a network that Android itself knows: the emulator's Wi-Fi. Every
        emulator gives its Android the same one there, so the Portal's is changed; Android notices and keeps the Wi-Fi. The way to the phone
        leads over the card of run.sh, and the launcher gets no other."""
        shell = self.app.device.shell
        user = shell(f"stat -c %u /data/data/{PACKAGE}")
        shell(f"iptables -I OUTPUT -m owner --uid-owner {user} ! -o lo -j REJECT && "
              f"iptables -I OUTPUT -m owner --uid-owner {user} -d {PHONE_WIFI} -j ACCEPT && "
              f"ip6tables -I OUTPUT -m owner --uid-owner {user} ! -o lo -j REJECT")
        shell("svc wifi enable")
        if not self.until("Wi-Fi", lambda: f"inet {PHONE_WIFI}/" in shell("ip addr show wlan0", must=False), 30):
            return "the Portal has no Wi-Fi as it was expected: " + " ".join(shell("ip -o -4 addr show", must=False).split())
        card = shell(f"grep -l {WIRE} /sys/class/net/*/address", must=False).split("/")
        said = shell(f"ip addr add {SOUND_ADDRESS}/24 dev wlan0; ip route add default via 10.0.3.2 dev wlan0 onlink table wlan0 metric 9; "
                     f"ip addr del {PHONE_WIFI}/24 dev wlan0", must=False)
        if len(card) > 4:
            said += shell(f"ip route add {PHONE_WIFI}/32 via 192.168.77.4 dev {card[4]} src {SOUND_ADDRESS} onlink table 77; ip rule add to {PHONE_WIFI}/32 lookup 77 pref 499",
                          must=False)
        self.app.pause(3)
        return " ".join(f"{said} {shell('ip -o -4 addr show', must=False)}; {shell('ip route show table wlan0', must=False)}".split())

    def answers_names(self) -> None:
        """The phone asks for names from its Wi-Fi address (Phone.line), and may want the answer there."""
        shell = self.app.device.shell
        card = shell(f"grep -l {WIRE} /sys/class/net/*/address", must=False).split("/")
        if len(card) > 4:
            shell(f"ip route add {PHONE_WIFI}/32 via 192.168.77.4 dev {card[4]} onlink table 77; ip rule add to {PHONE_WIFI}/32 lookup 77 pref 499",
                  must=False)

    def told(self, action: str) -> None:
        status, text = self.fleet.send(f"/perf/calling?action={action}", {})
        if status != 200:
            raise Unproven(f"the Portal refuses “{action}”: {status} {text[:200]}")

    def accept(self) -> None:
        self.told("accept")

    def microphone(self, on: bool) -> None:
        self.told(f"mic&on={int(on)}")

    def camera(self, on: bool) -> None:
        self.told(f"camera&on={int(on)}")

    def frames(self, on: bool) -> None:
        """A drawn pattern instead of the camera, which the emulator does not have; then no sound is sent."""
        self.told(f"frames&on={int(on)}")

    def call(self, phone: str, video: bool = False) -> None:
        status, text = self.fleet.send(f"/perf/calling?action=dial&video={int(video)}&peer={phone}", {})
        if status != 200:
            raise Unproven(f"the Portal did not call: {status} {text[:300]}")

    def end_call(self) -> None:
        """The call and the page that tells how it ended."""
        for action in ("hangup", "dismiss"):
            self.fleet.send(f"/perf/calling?action={action}", {})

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

    def start_timer(self, name: str, lasts: int = 1_800_000) -> None:
        self.fleet.post("/remote/timers", {"action": "start", "name": name, "durationMs": lasts, "from": NAME}, self.fleet.as_phone())

    def end_timers(self) -> None:
        """Nothing may ring later."""
        for timer in self.has("timers")["timers"]:
            if timer["state"] in ("run", "pause", "ring"):
                self.fleet.post("/remote/timers", {"action": "cancel", "id": timer["id"]}, self.fleet.as_phone())


__all__ = ["NAME", "PACKAGE", "Portal"]
