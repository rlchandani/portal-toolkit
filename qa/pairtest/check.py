#!/usr/bin/env python3
# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""The phone app and the real Portal launcher, each on an emulator; run.sh starts it. Exit: 0 all PASS, 1 a FAIL, 4 a check is NOT RUN."""
import argparse
import signal
import sys
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
sys.dont_write_bytecode = True

import address                                              # noqa: E402
import alarm                                                # noqa: E402
import busy                                                 # noqa: E402
import connect as connected                                 # noqa: E402
import dialled                                              # noqa: E402
import doorbell                                             # noqa: E402
import duo                                                  # noqa: E402
import facts                                                # noqa: E402
import gate                                                 # noqa: E402
import listen                                               # noqa: E402
import goodbye                                              # noqa: E402
import looks                                                # noqa: E402
import longer                                               # noqa: E402
import mixed                                                # noqa: E402
import nearby                                               # noqa: E402
import pairtest                                             # noqa: E402
import phone                                                # noqa: E402
import mute                                                 # noqa: E402
import power                                                # noqa: E402
import portal                                               # noqa: E402
import ring                                                 # noqa: E402
import stays                                                # noqa: E402
import trio                                                 # noqa: E402
import turn                                                 # noqa: E402
import whereis                                              # noqa: E402
from between import Between                                 # noqa: E402
from device import App, Device, eleven_o_clock              # noqa: E402
from results import Fault, Results, Stopped, Unproven       # noqa: E402

LOG = ("log/complete", "log/no-crash")
MARK = "phonekit"
TRIES = 15
NAMES = {**pairtest.NAMES, **ring.NAMES, **connected.NAMES, **nearby.NAMES, **whereis.NAMES, **address.NAMES, **gate.NAMES, **duo.NAMES, **listen.NAMES, **turn.NAMES, **doorbell.NAMES, **busy.NAMES, **longer.NAMES, **alarm.NAMES, **mixed.NAMES, **stays.NAMES, **dialled.NAMES, **looks.NAMES, **power.NAMES, **mute.NAMES, **goodbye.NAMES, **trio.NAMES}


class Log:
    """logcat of one device for the whole run, with a mark at both ends."""
    def __init__(self, device: Device, path: Path):
        self.device, self.path = device, path
        device.shell("logcat -G 16M", must=False)
        self.process = device.follow_log(path)
        self.mark("begin")

    def mark(self, word: str) -> None:
        """Android drops lines when many come at once, as after its start: written again until it is in the file."""
        for _ in range(TRIES):
            self.device.shell(f"log -t {MARK} {word}")
            time.sleep(1)
            if self.marked(self.path.read_text(encoding="utf-8", errors="replace"), word):
                return

    @staticmethod
    def marked(text: str, word: str) -> bool:
        return any(MARK in line and word in line for line in text.splitlines())

    def end(self) -> str:
        """Its text; what is missing raises."""
        if self.process:
            self.mark("end")
            time.sleep(4)
            self.stop()
        text = self.path.read_text(encoding="utf-8", errors="replace")
        for word in ("begin", "end"):
            if not self.marked(text, word):
                raise Unproven(f"{self.path.name} has no {word} mark")
        return text

    def stop(self) -> None:
        if self.process:
            process, self.process = self.process, None
            process.terminate()
            process.wait(10)


def judge(results: Results, logs, out: Path) -> None:
    """`logs`: pairs of package and Log"""
    found = []
    with results.check(LOG[0], go_on=True) as seen:
        for package, log in logs:
            dropbox = log.device.shell("dumpsys dropbox --print", seconds=90)
            if "Drop box contents" not in dropbox:
                raise Unproven("Android's list of crashes cannot be read")
            found += facts.crash_lines(log.end(), package) + facts.dropbox_lines(dropbox, package)
        seen.append("both devices, from the first check to the last")
    with results.check(LOG[1], go_on=True) as seen:
        if found:
            (out / "crashes.txt").write_text("\n".join(found) + "\n")
            raise Fault(f"{len(found)} lines, all in crashes.txt; the first: {found[0]}")
        if results.found[LOG[0]][0] != "PASS":
            raise Unproven("no crash in what there is, but the log is not complete")
        seen.append("neither app")


def connect(portal_app: App, handset: phone.Phone, room: portal.Portal) -> Between:
    """phone 127.0.0.1:8723 -> adb -> between.py -> adb -> launcher 8723"""
    between = Between(room.fleet.port)
    handset.device.run("reverse", "tcp:8723", f"tcp:{between.own_port}")
    return between


def stop(*_) -> None:
    signal.signal(signal.SIGTERM, signal.SIG_IGN)
    raise Stopped("time is over, or somebody stopped it")


def arguments():
    parser = argparse.ArgumentParser()
    parser.add_argument("--part", required=True, choices=NAMES)
    for name in ("--portal", "--phone"):
        parser.add_argument(name, required=True)
    for name in ("--launcher", "--apks", "--out"):
        parser.add_argument(name, type=Path, required=True)
    parser.add_argument("--second", type=Path, help="the launcher of the second Portal, if it is another one")
    given = parser.parse_args()
    given.second = given.second or given.launcher
    if not all(serial.startswith("emulator-") for serial in (given.portal, given.phone)):
        parser.error("only emulators: this test changes settings and deletes the phone app")
    return given


def two_portals(given) -> int:
    """The same frame for duo.py: two launchers and no phone; the second one is where the phone is otherwise."""
    folders = [given.out / name for name in ("launcher", "launcher-b")]
    for folder in folders:
        folder.mkdir(parents=True, exist_ok=True)
    builds = (given.second, given.second) if given.part == "duo-mix-update" else (given.launcher, given.second)
    apps = [App(Device(["adb", "-s", serial]), build, folder) for serial, build, folder in zip((given.portal, given.phone), builds, folders)]
    results = Results([*NAMES[given.part], *LOG], given.out,
                      lambda name: ", ".join(f"{folder.name}/{app.photo(name)}" for app, folder in zip(apps, folders)))
    signal.signal(signal.SIGTERM, stop)
    why, logs = "not reached", []
    try:
        for app in apps:
            app.device.rooted()
        logs = [(portal.PACKAGE, Log(app.device, given.out / f"logcat-{folder.name}.txt")) for app, folder in zip(apps, folders)]
        rooms = duo.pair_of(*apps)
        for room, build in zip(rooms, builds):
            print(f"{room.name}: launcher {room.prepare(build)}, {(build / 'commit').read_text().strip()}", flush=True)
        for room, other in (rooms, rooms[::-1]):
            print(room.join(other), flush=True)
        test = next(kind for kind, names in ((listen.ListenTest, listen.NAMES), (turn.TurnTest, turn.NAMES), (doorbell.DoorbellTest, doorbell.NAMES),
                                             (busy.BusyTest, busy.NAMES), (longer.LongerTest, longer.NAMES),
                                             (alarm.AlarmTest, alarm.NAMES), (mixed.MixedTest, mixed.NAMES),
                                             (stays.StaysTest, stays.NAMES), (dialled.DialledTest, dialled.NAMES), (looks.LooksTest, looks.NAMES), (power.PowerTest, power.NAMES), (mute.MuteTest, mute.NAMES), (goodbye.GoodbyeTest, goodbye.NAMES),
                                             (duo.DuoTest, duo.NAMES)) if given.part in names)
        running = test(*rooms, results, given.out)
        running.newer = given.launcher          # mixed.py updates to it
        running.run(given.part)
        judge(results, logs, given.out)
    except Stopped as error:
        why = str(error)
    except Exception as error:              # noqa: BLE001 - whatever it is, the results must be written
        why = f"{type(error).__name__}: {error}"
        print(f"ended early: {why}; last seen: {results.picture('ended early')}", flush=True)
    finally:
        for _, log in logs:
            log.stop()
        signal.signal(signal.SIGTERM, signal.SIG_IGN)
    return results.finish(why)


def phone_and_two(given) -> int:
    """trio.py: two launchers as in two_portals(), and the phone app on a third emulator, with a between.py for each of them."""
    folders = [given.out / name for name in ("launcher", "launcher-b")]
    for folder in folders:
        folder.mkdir(parents=True, exist_ok=True)
    builds = (given.launcher, given.second)
    apps = [App(Device(["adb", "-s", serial]), build, folder) for serial, build, folder in zip((given.portal, given.phone), builds, folders)]
    handset = phone.Phone(Device(["adb", "-s", "emulator-5558"]), given.launcher, given.out)
    results = Results([*NAMES[given.part], *LOG], given.out, lambda name: ", ".join(
        [handset.evidence(name), *(f"{folder.name}/{app.photo(name)}" for app, folder in zip(apps, folders))]))
    signal.signal(signal.SIGTERM, stop)
    why, logs, betweens = "not reached", [], []
    try:
        for one in (*apps, handset):
            one.device.rooted()
        logs = [(portal.PACKAGE, Log(app.device, given.out / f"logcat-{folder.name}.txt")) for app, folder in zip(apps, folders)]
        logs.append((phone.PACKAGE, Log(handset.device, given.out / "logcat-phone.txt")))
        rooms = duo.pair_of(*apps)
        for room, build in zip(rooms, builds):
            room.key = ""
            print(f"{room.name}: launcher {room.prepare(build)}, {(build / 'commit').read_text().strip()}", flush=True)
        for room, other in (rooms, rooms[::-1]):
            print(room.join(other), flush=True)
        print(f"phone on Android {phone.prepare(handset, eleven_o_clock())}", flush=True)
        for room, port in zip(rooms, (8723, 8725)):
            betweens.append(Between(room.fleet.port))
            handset.device.run("reverse", f"tcp:{port}", f"tcp:{betweens[-1].own_port}")
        trio.TrioTest(rooms, handset, tuple(betweens), results, given.apks).run(given.part)
        judge(results, logs, given.out)
    except Stopped as error:
        why = str(error)
    except Exception as error:              # noqa: BLE001 - whatever it is, the results must be written
        why = f"{type(error).__name__}: {error}"
        print(f"ended early: {why}; last seen: {results.picture('ended early')}", flush=True)
    finally:
        for _, log in logs:
            log.stop()
        for between in betweens:
            between.stop()
        (given.out / "line.pcap").unlink(missing_ok=True)
        signal.signal(signal.SIGTERM, signal.SIG_IGN)
    return results.finish(why)


def main() -> int:
    given = arguments()
    if given.part in trio.NAMES:
        return phone_and_two(given)
    if given.part in {**duo.NAMES, **listen.NAMES, **turn.NAMES, **doorbell.NAMES, **busy.NAMES, **longer.NAMES, **alarm.NAMES, **mixed.NAMES, **stays.NAMES, **dialled.NAMES, **looks.NAMES, **power.NAMES, **mute.NAMES, **goodbye.NAMES}:
        return two_portals(given)

    def device(serial: str) -> Device:
        return Device(["adb", "-s", serial])
    (given.out / "launcher").mkdir(parents=True, exist_ok=True)
    portal_app = App(device(given.portal), given.launcher, given.out / "launcher")
    handset = phone.Phone(device(given.phone), given.launcher, given.out)
    room, logs, between = portal.Portal(portal_app), {}, None

    def pictures(name: str) -> str:
        return f"{handset.evidence(name)}, launcher/{portal_app.photo(name)}"
    results = Results([*NAMES[given.part], *LOG], given.out, pictures)
    signal.signal(signal.SIGTERM, stop)
    why = "not reached"
    try:
        for one in (portal_app, handset):
            one.device.rooted()             # restarts adb on the device, which would end a logcat
        logs = {portal.PACKAGE: Log(portal_app.device, given.out / "logcat-launcher.txt"),
                phone.PACKAGE: Log(handset.device, given.out / "logcat-phone.txt")}
        launcher = room.prepare(given.launcher)
        commit = (given.launcher / "commit").read_text().strip()
        print(f"launcher {launcher} {commit[:10]}; phone on Android {phone.prepare(handset, eleven_o_clock())}", flush=True)
        between = connect(portal_app, handset, room)
        test = gate.GateTest if given.part in gate.NAMES else address.AddressTest if given.part in address.NAMES else whereis.WhereisTest if given.part in whereis.NAMES else nearby.NearbyTest if given.part in nearby.NAMES else connected.ConnectTest if given.part in connected.NAMES else ring.RingTest if given.part in ring.NAMES else pairtest.PairTest
        test(handset, room, between, results, given.apks, f"launcher {launcher.partition(';')[0]}, {commit}").run(given.part)
        judge(results, logs.items(), given.out)
    except Stopped as error:
        why = str(error)
        if between:
            between.save(given.out / "fixtures", "a run that was stopped")
    except Exception as error:              # noqa: BLE001 - whatever it is, the results must be written
        why = f"{type(error).__name__}: {error}"
        print(f"ended early: {why}", flush=True)
        print(f"last seen: {results.picture('ended early')}", flush=True)
    finally:
        for log in logs.values():
            log.stop()
        if between:
            between.stop()
        signal.signal(signal.SIGTERM, signal.SIG_IGN)
    return results.finish(why)


if __name__ == "__main__":
    sys.exit(main())
