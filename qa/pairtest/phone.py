# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""The phone app on its emulator, used as a person uses it. Looking, scrolling and tapping come from device.App; the rest is different:
another app, a phone's screen, and no keyboard on the screen (the emulator says it has one of its own)."""
import base64
import json
import re
import xml.etree.ElementTree as ET

import device
from device import TMP, App
from results import Fault, Unproven
from screen import Screen

PACKAGE = "com.portalinstaller"
ADDRESS = "http://127.0.0.1:8723"       # the phone's own port 8723 leads to between.py, through adb
device.SCREENS["phone"] = (1080, 2400, 420)
WIRE = "02:15:b2:77:00:03"
AWAY_PORT = 8724                        # a Portal without power: nothing answers there, not even with a refusal
SESSIONS = f"/data/data/{PACKAGE}/no_backup/companion/companion-sessions.json"
# as the icon starts it: in other words Android opens a second copy of the app's page on top of the first
ICON = f"-a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n {PACKAGE}/.MainActivity"
CALL_SCREEN = ".ui.calls.PhoneCallActivity"
SHADE = "com.android.systemui"
INCOMING = 0x7300                       # CallAlerts.INCOMING_ID
NEVER = ("Update now", "Update", "Open", "Send")


def in_front(dump: str) -> str:
    """The activity in front, from "dumpsys activity activities"."""
    found = re.search(r"topResumedActivity=ActivityRecord\{\S+ \S+ (\S+)", dump)
    return found[1] if found else ""


def records(dump: str, activity: str) -> int:
    """How many copies of this activity there are, in front or not. Android also still names one that it has destroyed ("last paused ...");
    those that exist stand in the lines "Hist #"."""
    dump = "\n".join(line for line in dump.splitlines() if re.search(r"\bHist +#", line)) or dump
    return len(set(re.findall(rf"ActivityRecord\{{(\w+) \S+ {re.escape(PACKAGE)}/{re.escape(activity)}\b", dump)))


def lowest(boxes: list):
    return max(boxes, key=lambda b: b.center[1], default=None)


class Phone(App):
    def __init__(self, dev, launcher, out, pause=None):
        super().__init__(dev, launcher, out, *([pause] if pause else []))
        self.size = "phone"

    # ---- the app ----

    def stop(self) -> None:
        self.pause(1)
        self.device.shell(f"am force-stop {PACKAGE}")
        self.pause(1)

    def open(self) -> None:
        told = self.device.shell(f"am start -W {ICON}", seconds=120)
        if "Error" in told:
            raise Unproven(f"the phone app did not start: {told[-160:]}")
        self.wait("the phone app", lambda s: s.package == PACKAGE, 60)
        self.pause(2)

    def again(self) -> None:
        self.stop()
        self.open()

    def install(self, apk, fresh: bool) -> None:
        if fresh:
            self.device.run("uninstall", PACKAGE, must=False, seconds=60)
        told = self.device.run("install", "-r", "-g", apk, seconds=240, must=False)
        if "Success" not in told:
            raise Fault(f"Android refuses {apk.name}: {told[-200:]}")
        self.device.shell(f"pm grant {PACKAGE} android.permission.POST_NOTIFICATIONS", must=False)      # not there before Android 13

    def version(self) -> tuple:
        """(code, name) as Android has it."""
        told = self.device.shell(f"dumpsys package {PACKAGE}", seconds=60)
        code, name = re.search(r"versionCode=(\d+)", told), re.search(r"versionName=(\S+)", told)
        if not code or not name:
            raise Unproven("Android does not say which version is installed")
        return int(code[1]), name[1]

    # ---- looking and touching ----

    def keyboard(self):
        return None

    def press(self, label: str, find=None) -> None:
        """Scrolls to it if it must. Things that would change another device for good are never pressed."""
        if label in NEVER:
            raise ValueError(f"this kit never presses “{label}”")
        find = find or (lambda s: self.button(s, label))
        self.tap(self.seek(f"the button “{label}”", find))

    def seek(self, what: str, wanted, tries: int = 7, step: float = 0.5):
        """A sheet opens half-way, and nothing in it can be scrolled then: it is pulled up first, as a person does."""
        screen = self.look()
        found = wanted(screen)
        if found:
            return found
        for handle in screen.named("Drag handle")[:1]:
            x, y = handle.box.center
            self.device.shell(f"input swipe {x} {y} {x} {max(100, y - 1100)} 400")
            self.pause(1.5)
        return super().seek(what, wanted, tries, step)

    def tab(self, label: str) -> None:
        """In the bar at the bottom: the same word can be on the page too. The tab that is open says it cannot be tapped, but it can: that
        closes the page that is open over it."""
        self.tap(self.wait(f"the tab “{label}”", lambda s: lowest([n.box for n in s.named(label) if n.box.top > 2000])))
        self.pause(1)

    def top(self) -> None:
        for _ in range(12):
            if not self.scroll(self.look(), up=False):
                return

    def page(self, title: str, row: str) -> None:
        """Home, then one row under "Manage"."""
        self.tab("Home")
        self.top()
        self.press(row)
        self.wait(f"the page {title}", lambda s: s.starting(title), 15)

    def write(self, number: int, text: str) -> None:
        """Into the field with this number on the screen, from the top: Compose does not always tell a field's label."""
        def fields(screen) -> list:
            return sorted((n for n in screen.nodes if n.kind.endswith("EditText") and not n.box.empty), key=lambda n: (n.box.top, n.box.left))
        self.wait(f"field {number + 1}", lambda s: len(fields(s)) > number, 12)
        self.tap(fields(self.look())[number].box)
        self.wait(f"the focus in field {number + 1}", lambda s: len(fields(s)) > number and fields(s)[number].focused, 8)
        # by keys: Android 14 refuses to have the text of a Compose field set from outside
        for _ in range(3):
            had = fields(self.look())[number].text
            if not had:
                break
            # in both directions: the tap can put the cursor into the middle after KEYCODE_MOVE_END was sent
            self.device.shell("input keyevent KEYCODE_MOVE_END " + "KEYCODE_DEL " * (len(had) + 1) + "KEYCODE_FORWARD_DEL " * (len(had) + 1))
            self.pause(0.5)
        else:
            self.wait(f"field {number + 1} empty", lambda s: len(fields(s)) > number and not fields(s)[number].text, 4)
        self.device.shell("input text '" + text.replace(" ", "%s") + "'")
        self.pause(0.5)
        self.wait(f"{text!r} in field {number + 1}", lambda s: len(fields(s)) > number and fields(s)[number].text == text, 8)

    def switch(self, title: str):
        """(on?, box) of the switch in the row of this title."""
        def find(screen):
            for words in screen.named(title):
                row = [n for n in screen.nodes if n.clickable and not n.box.empty and n.kind.endswith("Switch") or
                       n.clickable and not n.box.empty and not n.text and not n.desc and n.box.left > 700]
                row = [n for n in row if abs(n.box.center[1] - words.box.center[1]) < 80]
                if row:
                    return min(row, key=lambda n: abs(n.box.center[1] - words.box.center[1]))
            return None
        node = self.seek(f"the switch of “{title}”", find)
        return node.checked, node.box

    # ---- calls ----

    def activities(self) -> str:
        return self.device.shell("dumpsys activity activities")

    def in_front(self) -> str:
        return in_front(self.activities())

    def calling(self) -> bool:
        return self.in_front() == f"{PACKAGE}/{CALL_SCREEN}"

    def call_screens(self) -> int:
        return records(self.activities(), CALL_SCREEN)

    def has_main(self) -> bool:
        return records(self.activities(), ".MainActivity") > 0

    def bring(self) -> None:
        """A tap on the app's icon, in the words of Android's own home screen; does not wait."""
        self.device.shell(f"am start {ICON}")

    def leave(self) -> None:
        self.device.shell("am start -a android.intent.action.MAIN -c android.intent.category.HOME")

    def look_all(self) -> Screen:
        """Every window, the one on top first."""
        for _ in range(4):
            text = self.device.shell(f"CLASSPATH={TMP}/eyes.jar:/system/framework/uiautomator.jar app_process /system/bin Eyes dump all",
                                     seconds=40, must=False)
            try:
                screen = Screen(text)
                if screen.nodes:
                    return screen
            except (ValueError, ET.ParseError):
                pass
            self.pause(0.5)
        raise Unproven(f"the windows cannot be read: {text[-160:]}")

    def in_shade(self, front: str):
        """The box of the first thing in the open notices whose words begin so."""
        return next((n.box for n in self.look_all().nodes if n.package == SHADE and not n.box.empty and
                     (n.text.lower().startswith(front.lower()) or n.desc.lower().startswith(front.lower()))), None)

    def process(self) -> str:
        return self.device.shell(f"pidof {PACKAGE}", must=False)

    def turn(self, side: bool) -> None:
        self.device.shell(f"settings put system user_rotation {int(side)}")
        self.pause(3)

    def screen(self, on: bool) -> None:
        self.device.shell(f"input keyevent KEYCODE_{'WAKEUP' if on else 'SLEEP'}")
        self.pause(1)

    def shade(self, down: bool) -> None:
        for _ in range(4):                      # a page that has just opened takes the notices away again
            self.device.shell(f"cmd statusbar {'expand-notifications' if down else 'collapse'}")
            self.pause(1 if down else 0.3)
            if not down or self.in_shade("Manage"):
                return
        raise Unproven("the notices do not open")

    def press_in_shade(self, front: str) -> None:
        """Several notices of one app lie in a pile: the first tap only spreads it."""
        for number in range(3):
            box = self.in_shade(front)
            for _ in range(0 if number else 8):     # the row comes a moment after the shade
                if box:
                    break
                self.pause(0.5)
                box = self.in_shade(front)
            if not box and number:
                return                              # it went a moment after the tap
            if not box:
                raise Unproven(f"not among the notices: “{front}”")
            self.tap(box)
            if not self.in_shade(front):
                return
        raise Unproven(f"“{front}” among the notices does nothing")

    def clear_notices(self) -> None:
        """Else the old ones and the new one lie in a pile."""
        self.shade(True)
        if box := self.in_shade("Clear all"):
            self.tap(box)
            self.pause(1)
        self.shade(False)

    def go_home_page(self) -> None:
        """Else the page Timers would be there anyway."""
        self.tab("Home")

    def sweep_away(self) -> None:
        """As from the list of recent apps: its pages are gone, what it does in the background stays."""
        self.leave()
        self.pause(2)
        for task in re.findall(rf"taskId=(\d+): {re.escape(PACKAGE)}/", self.device.shell("am stack list")):
            self.device.shell(f"am stack remove {task}")
        self.pause(2)
        if self.has_main() or not self.device.shell(f"pidof {PACKAGE}", must=False):
            raise Unproven("the app could not be swept away with its background part still there")

    def notices(self) -> list:
        """The numbers of the app's notices."""
        return [int(n) for n in re.findall(rf"\|{re.escape(PACKAGE)}\|(\d+)\|", self.device.shell("cmd notification list"))]

    def told(self, title: str) -> bool:
        return f"({title})" in self.device.shell("dumpsys notification --noredact")

    def wifi(self) -> None:
        """“Ring when closed” listens only on Wi-Fi. The emulator has one of its own."""
        self.device.shell("svc wifi enable")
        for number in range(30):
            if "Wifi is connected" in self.device.shell("cmd wifi status", must=False):
                return
            if number == 10:
                self.device.shell("cmd wifi connect-network AndroidWifi open", must=False)
            self.pause(2)
        raise Unproven("the phone has no Wi-Fi")

    def line(self) -> str:
        """The second card, for everything that must come straight from the Portal and not through the runner."""
        shell = self.device.shell
        card = shell(f"grep -l {WIRE} /sys/class/net/*/address", must=False).split("/")
        if len(card) < 5:
            raise Unproven("the phone has no second card")
        shell(f"ip link set {card[4]} up; ip addr add 192.168.77.4/24 dev {card[4]}; ip rule add to 192.168.77.0/24 lookup main pref 499; "
              f"ip route add {'224.0.0.0/4'} dev {card[4]} table main", must=False)
        # Android searches for names only on the Wi-Fi it runs itself. So this one kind of packet, UDP port 5353, goes from there to the line
        # as well, and what comes from the line arrives on the Wi-Fi: as if both were one network. Nothing in it is changed.
        self.card = card[4]
        shell(f"ip link set {self.card} promisc on", must=False)
        self.join_names()
        return " ".join(f"{shell('ip -o -4 addr show', must=False)}; names pass between both networks".split())

    card = ""

    def join_names(self) -> bool:
        """True if it had to be done (again): Android takes it away when it makes its Wi-Fi anew, and then the phone asks nobody."""
        shell, done = self.device.shell, False
        names = "protocol ip prio 99 u32 match ip protocol 17 0xff match ip dport 5353 0xffff"
        for here, way, action in (("wlan0", "egress", f"egress mirror dev {self.card}"), (self.card, "ingress", "ingress redirect dev wlan0")):
            if "mirred" not in shell(f"tc filter show dev {here} {way}", must=False):
                done = True
                shell(f"tc qdisc add dev {here} clsact", must=False)
                shell(f"tc filter add dev {here} {way} {names} action mirred {action}", must=False)
                if "mirred" not in shell(f"tc filter show dev {here} {way}", must=False):
                    raise Unproven(f"names cannot pass between the phone's Wi-Fi and the line ({here}, {way})")
        return done

    def sound(self) -> str:
        """The Portal's Wi-Fi address (portal.py) is reached over the card of run.sh."""
        shell = self.device.shell
        card = shell(f"grep -l {WIRE} /sys/class/net/*/address", must=False)
        if card.startswith("/sys/class/net/"):
            face = card.split("/")[4]
            shell(f"ip link set {face} up; ip addr add 192.168.77.4/24 dev {face}; "
                  f"ip route add 10.0.3.0/24 via 192.168.77.2 dev {face} src 10.0.2.16 onlink table 77; ip rule add to 10.0.3.0/24 lookup 77 pref 499", must=False)
        return " ".join(shell("ip -o -4 addr show", must=False).split())

    def only_at_home(self) -> None:
        """With Wi-Fi there would be a way to the internet: the app gets none, only the Portal's address."""
        user = self.device.shell(f"stat -c %u /data/data/{PACKAGE}")
        self.device.shell(f"iptables -I OUTPUT -m owner --uid-owner {user} ! -o lo -j REJECT && "
                          f"iptables -I OUTPUT -m owner --uid-owner {user} -d 10.0.3.0/24 -j ACCEPT && "
                          f"iptables -I OUTPUT -m owner --uid-owner {user} -d 192.168.77.0/24 -j ACCEPT && "
                          f"ip6tables -I OUTPUT -m owner --uid-owner {user} ! -o lo -j REJECT && "
                          f"iptables -I OUTPUT -o lo -p tcp --dport {AWAY_PORT} -j DROP")

    def sessions(self, text: str = "") -> str:
        """The app's list of paired Portals; with a text it is replaced (the app must be stopped). Never printed: it has a key."""
        if text:
            coded = base64.b64encode(text.encode()).decode()
            self.device.shell(f"echo {coded} | base64 -d > {SESSIONS}")
        return self.device.shell(f"cat {SESSIONS}")

    def add_away(self, name: str) -> str:
        """One more paired Portal that does not answer. Returns the list as it was."""
        before = self.sessions()
        told = json.loads(before)
        told["sessions"].append({**told["sessions"][0], "id": "00000000-0000-4000-8000-0000000000aa", "name": name,
                                 "endpoint": f"http://127.0.0.1:{AWAY_PORT}", "token": "nobody"})
        self.sessions(json.dumps(told))
        return before

    def away_tries(self) -> int:
        rules = self.device.shell("iptables -L OUTPUT -v -n -x")
        return sum(int(line.split()[0]) for line in rules.splitlines() if f"dpt:{AWAY_PORT}" in line)

    # ---- pairing ----

    def pair(self, pin: str, address: bool = True, title: str = "Pair a Portal", at: str = ADDRESS) -> None:
        """In the dialog with this title, which is open."""
        self.wait_for(title)
        if address:
            self.write(0, at)
        self.write(1, pin)
        self.tap(self.wait("“Pair” can be pressed", lambda s: lowest(s.buttons("Pair"))))

    def pairing_address(self) -> str:
        """What stands in the address field of the open pairing dialog."""
        def fields(screen):
            found = sorted((n for n in screen.nodes if n.kind.endswith("EditText") and not n.box.empty), key=lambda n: n.box.top)
            return found if len(found) > 1 else None
        return self.wait("the pairing dialog with its two fields", fields)[0].text

    def connected(self, seconds: float = 30) -> None:
        self.wait("“Connected” in the header", lambda s: s.has("Connected") or "Connected," in " ".join(s.texts), seconds, fault=True)

    def files_are_there(self) -> bool:
        return "companion-sessions.json" in self.device.shell(f"ls /data/data/{PACKAGE}/no_backup/companion 2>/dev/null", must=False)


def prepare(phone: Phone, zone: str) -> str:
    """No network at all: the only way out is port 8723, which adb takes to between.py."""
    for command in ("svc wifi disable", "svc data disable", "settings put global auto_time 0", "settings put global auto_time_zone 0",
                    f"setprop persist.sys.timezone {zone}", "settings put global hide_error_dialogs 1",
                    "settings put global stay_on_while_plugged_in 7", "settings put system screen_off_timeout 2147483647",
                    "settings put secure show_ime_with_hard_keyboard 0", "settings put system accelerometer_rotation 0",
                    "settings put global window_animation_scale 0", "settings put global transition_animation_scale 0",
                    "settings put global animator_duration_scale 0"):
        phone.device.shell(command)
    phone.device.shell("locksettings set-disabled true", must=False)
    phone.device.shell("input keyevent KEYCODE_WAKEUP", must=False)
    phone.device.shell("wm dismiss-keyguard", must=False)
    phone.device.run("push", phone.builds / "eyes.jar", f"{TMP}/eyes.jar")
    return phone.device.shell("getprop ro.build.version.release") + "; " + phone.choose_eyes()
