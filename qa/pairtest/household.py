# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""Made-up people in the launcher's own sealed file, and the launcher's own door for tests (Fleet). No name of a real person."""
import http.client
import json
import random
import secrets
import time

import facts
from device import PACKAGE, TMP
from results import Unproven

PEOPLE = (("wtoperatortest", "Ada"), ("kitpersonbram", "Bram"))
PEOPLE_FILE = ("hearthpane.whosthere.household", "no_backup/whos_there/household.bin")
FLEET_PORT = 8723
DAY = 86_400_000


def people(now: int) -> dict:
    """The "looks" are chance numbers: they fit no face."""
    def look(seed: int) -> list:
        chance = random.Random(seed)
        numbers = [chance.gauss(0, 1) for _ in range(128)]
        length = sum(n * n for n in numbers) ** 0.5
        return [round(n / length, 6) for n in numbers]
    return {"v": 1, "people": [{"id": number, "name": name, "role": "ADULT", "color": 5 + 9 * i, "created": now - 30 * DAY, "paused": 0}
                               for i, (number, name) in enumerate(PEOPLE)],
            "templates": [{"person": number, "looks": [look(7 + i)]} for i, (number, _) in enumerate(PEOPLE)]}


def seal(app, files: list) -> None:
    """With the launcher stopped. Under its own user id, for the Keystore gives a key only to the one that made it."""
    device, home, there = app.device, f"/data/data/{PACKAGE}", f"{TMP}/seal"
    local = app.out / "seal.tmp"
    device.shell(f"rm -rf {there}; mkdir -p {there}; chmod 755 {there}")
    lines = []
    for number, (alias, path, text) in enumerate(files):
        local.write_text(text, encoding="utf-8")
        device.run("push", local, f"{there}/{number}")
        lines.append(f"{alias}\t{there}/{number}\t{home}/{path}")
    local.write_text("\n".join(lines) + "\n")
    device.run("push", local, f"{there}/list")
    local.unlink()
    folders = " ".join(sorted({f"{home}/no_backup", *(f"{home}/{path.rpartition('/')[0]}" for _, path, _ in files)}))
    label = f"chcon -R \"$(ls -Zd {home} | cut -d ' ' -f 1)\" {home}/no_backup"       # else the launcher may read, but not write
    device.shell(f"set -e; chmod 644 {there}/*; o=$(stat -c %u:%g {home}); mkdir -p {folders}; chown $o {folders}; chmod 771 {folders}; {label}")
    told = device.shell(f"su $(stat -c %u {home}) env CLASSPATH={TMP}/eyes.jar app_process /system/bin Seal {there}/list", seconds=90, must=False)
    if f"SEALED {len(files)}" not in told.splitlines():
        raise Unproven(f"the made-up household cannot be sealed: {told[-240:]}")
    device.shell(f"set -e; {label}; chmod 600 {' '.join(f'{home}/{path}' for _, path, _ in files)}; rm -rf {there}")


class Fleet:
    """The launcher's own door for tests, with a made-up token, only through adb."""
    def __init__(self, app):
        self.app, self.token, self.port, self.phone = app, "kit-" + secrets.token_hex(16), 0, ""

    def seed(self) -> None:
        self.app.write_prefs("fleet_agent", {"enabled": True, "token": self.token})
        self.app.write_prefs("remote_pairing", {"enabled": True})       # the phone remote is on, with no phone paired
        self.phone = ""

    def connect(self) -> None:
        """After every start of the launcher."""
        if not self.port:
            self.port = int(self.app.device.run("forward", "tcp:0", f"tcp:{FLEET_PORT}").split()[-1])
        until = time.monotonic() + 60
        while True:
            try:
                self.status()
                return
            except Unproven:
                if time.monotonic() >= until:
                    raise
                self.app.pause(1)

    def send(self, path: str, body: dict, token: str = "") -> tuple:
        """(status, text)"""
        line = http.client.HTTPConnection("127.0.0.1", self.port, timeout=20)
        try:
            line.request("POST", path, json.dumps(body), {"Authorization": f"Bearer {token or self.token}", "Content-Type": "application/json"})
            reply = line.getresponse()
            return reply.status, reply.read().decode("utf-8", "replace")
        except (OSError, http.client.HTTPException) as error:
            raise Unproven(f"{path}: {type(error).__name__}: {error}") from error
        finally:
            line.close()

    def post(self, path: str, body: dict, token: str = "") -> dict:
        status, text = self.send(path, body, token)
        if status != 200:
            raise Unproven(f"{path} {json.dumps(body)[:80]}: {status} {text[:160]}")
        try:
            return json.loads(text)
        except ValueError as error:
            raise Unproven(f"{path}: no JSON: {text[:120]}") from error

    def get(self, path: str, token: str = None) -> tuple:
        """(status, text). `token`: another one than ours; an empty one sends none."""
        line, token = http.client.HTTPConnection("127.0.0.1", self.port, timeout=20), self.token if token is None else token
        try:
            line.request("GET", path, headers={"Authorization": f"Bearer {token}"} if token else {})
            reply = line.getresponse()
            return reply.status, reply.read().decode("utf-8", "replace")
        except (OSError, http.client.HTTPException) as error:
            raise Unproven(f"{path}: {type(error).__name__}: {error}") from error
        finally:
            line.close()

    def who(self, **switches) -> dict:
        return self.post("/action", {"action": "whos_there_debug", **switches}).get("result", {}).get("status", {})

    def status(self) -> dict:
        return self.who()

    def as_phone(self) -> str:
        """The household's own pages (/remote/guests) take only a paired phone, never the fleet token (RemoteCompanionRoutes.kt). The
        launcher has a test phone for that; this is asked for with the fleet token, once after every new beginning."""
        if not self.phone:
            told = self.post("/action", {"action": "phone_test_session", "op": "mint"})
            if not told.get("token") or not told.get("remoteEnabled"):
                raise Unproven(f"no test phone: the remote is {'on' if told.get('remoteEnabled') else 'off'}")
            self.phone = told["token"]
        return self.phone


def prefs(now: int) -> dict:
    """"Who's there?" is on, with consent given."""
    return {"enabled": True, "hide_private_near": True, "consent_at": facts.Long(now - 30 * DAY), "paused_until": facts.Long(0)}
