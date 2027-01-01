# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""The checks. Each one touches the phone and then asks the launcher what it really has, or the other way round."""
from phone import Phone
from portal import NAME
from results import Fault, Unproven

OLD = ("1.8.16", "1.8.21")
STEPS = ("installs", "pairs", "updates", "still-paired", "keeps-its-list", "keeps-the-key")
UPDATES = tuple(f"update-{old}/{step}" for old in OLD for step in STEPS)
PAIR = ("pair/list", "pair/timer-from-the-phone", "pair/timer-from-the-portal", "pair/reminder-with-owner", "pair/reminder-owner-elsewhere",
        "pair/chore", "pair/setting", "pair/locked-switch", "pair/layout", "pair/update-card", "pair/contacts")
AGAIN = ("again/removed-says-so", "again/pairs-again", "again/forgotten", "again/pairs-anew")
RED = ("red/timers", "red/reminders", "red/update-card")
FIXTURES = ("fixtures/kept",)
NAMES = {"pair": (*PAIR, *AGAIN, *RED, *FIXTURES), **{f"update-{old}": tuple(n for n in UPDATES if n.startswith(f"update-{old}/")) for old in OLD}}
OWNER, OTHER = ("wtoperatortest", "Ada"), ("kitpersonbram", "Bram")
KITE, FERN, SOIL, OFFERED = "Red kite", "Water the fern", "Water the moss", f"Hearthpane 9.999 available on {NAME}"
WIDGETS = (("world_clock", "World clock"), ("timers", "Timers"), ("crypto", "Crypto"), ("options", "Options"))
REACHED = ("Available", "In a call", "Quiet hours", "Doesn’t take calls")        # ContactPresence: only an answer says these


def holding(told, word: str):
    """The innermost object that has this word as a value, anywhere in an answer."""
    if isinstance(told, dict):
        if word in [part for part in told.values() if isinstance(part, str)]:
            return told
        told = list(told.values())
    if isinstance(told, list):
        return next((found for part in told if (found := holding(part, word)) is not None), None)
    return None


class PairTest:
    def __init__(self, phone: Phone, portal, between, results, apks, launcher_name: str):
        self.phone, self.portal, self.between, self.results = phone, portal, between, results
        self.apks, self.launcher_name = apks, launcher_name

    def run(self, part: str) -> None:
        if part != "pair":
            old = part.removeprefix("update-")
            self.results.group(f"update-{old}/", lambda: self.update(old))
            return
        self.results.group("pair/", self.pair)
        self.results.group("again/", self.again)
        self.results.group("red/", self.red)
        self.results.group("fixtures/", self.fixtures)

    # ---- helpers ----

    def first_pairing(self) -> None:
        self.phone.press("Add a Portal")
        self.phone.pair(self.portal.pin())
        self.phone.connected()

    def ready(self) -> None:
        """On the candidate and paired, whatever happened before."""
        want = int((self.apks / "version").read_text().split()[0])
        if self.phone.device.shell("pm list packages com.portalinstaller", must=False) and self.phone.version()[0] == want:
            self.phone.again()
            try:
                return self.phone.connected(20)
            except Fault:
                pass
        self.phone.install(self.apks / "candidate.apk", fresh=True)
        self.phone.open()
        try:
            self.first_pairing()
        except Fault as error:
            raise Unproven(f"not paired, so nothing can be checked: {error}") from error

    def add_to_list(self, item: str) -> None:
        phone = self.phone
        phone.tab("List")
        phone.wait_for("Household list")
        phone.write(0, item)
        phone.press("Add")
        if not self.portal.until(item, lambda: holding(self.portal.has("list"), item)):
            raise Fault(f"“{item}” was added on the phone, the launcher does not have it")

    # ---- an older version becomes the candidate ----

    def update(self, old: str) -> None:
        phone, check, name = self.phone, self.results.check, f"update-{old}/"
        apk, item = self.apks / f"from-{old}.apk", f"Apples {old.replace('.', '')}"
        with check(name + "installs") as seen:
            if not apk.is_file():
                raise Unproven(f"{old} is not there")
            phone.install(apk, fresh=True)
            seen.append(phone.version()[1])
            if not phone.version()[1].startswith(old):
                raise Unproven(f"this is {phone.version()[1]}, not {old}")
        with check(name + "pairs"):
            phone.open()
            self.first_pairing()
            self.add_to_list(item)
        with check(name + "updates") as seen:
            code, title = (self.apks / "version").read_text().split()
            phone.stop()
            phone.install(self.apks / "candidate.apk", fresh=False)
            if phone.version() != (int(code), title):
                raise Fault(f"Android has {phone.version()}, not {code} {title}")
            seen.append(f"{title} ({code})")
        with check(name + "still-paired"):
            phone.open()
            phone.connected()
        with check(name + "keeps-its-list", go_on=True):
            phone.tab("List")
            phone.wait_for(item, 15, fault=True)
        with check(name + "keeps-the-key") as seen:
            seen.append(self.contact())

    # ---- the phone and the launcher together ----

    def pair(self) -> None:
        self.ready()
        for name, work in zip(PAIR, (self.list, self.timer, self.other_timer, self.reminder, self.elsewhere, self.chore, self.setting,
                                     self.locked, self.layout, self.update_card, self.contact)):
            with self.results.check(name, go_on=True) as seen:
                told = work()
                if told:
                    seen.append(told)
            self.phone.again()                  # one that failed must not leave its dialog to the next

    def list(self) -> None:
        self.add_to_list("Pears")
        self.phone.wait_for("Pears", 10, fault=True)

    def timer(self) -> str:
        phone, portal = self.phone, self.portal
        phone.page("‹ Timers", "Timers")
        phone.write(0, "Blue pot")
        phone.press("30 min")
        timer = portal.until("the timer", lambda: holding(portal.has("timers"), "Blue pot"))
        if not timer or timer["state"] != "run" or timer["durationMs"] != 1_800_000:
            raise Fault(f"30 minutes “Blue pot” were started on the phone, the launcher has {timer}")
        phone.press("Pause")
        if not portal.until("the pause", lambda: holding(portal.has("timers"), "Blue pot")["state"] == "pause"):
            raise Fault("paused on the phone, it still runs on the launcher")
        phone.press("Cancel")
        if not portal.until("the end", lambda: holding(portal.has("timers"), "Blue pot")["state"] == "cancel"):
            raise Fault("cancelled on the phone, but not on the launcher")
        return "started, paused, cancelled"

    def other_timer(self) -> None:
        self.portal.start_timer(KITE)
        self.sees_timer()

    def sees_timer(self) -> None:
        self.phone.page("‹ Timers", "Timers")
        self.phone.wait_for(KITE, 12, fault=True)

    def reminder(self) -> str:
        phone = self.phone
        phone.page("‹ Reminders", "Reminders")
        phone.press("Add reminder")
        phone.write(0, FERN)
        phone.press(OWNER[1])
        on, box = phone.switch("Private")
        if on:
            phone.tap(box)
        phone.press("Save")
        saved = self.portal.until("the reminder", lambda: holding(self.portal.has("reminders"), FERN))
        if not saved or (saved["person"], saved["for"]) != OWNER:
            raise Fault(f"“{FERN}” for {OWNER[1]} was saved on the phone, the launcher has {saved}")
        self.sees_reminder(FERN)
        return "for Ada, on both"

    def sees_reminder(self, title: str) -> None:
        if not self.phone.look().has("‹ Reminders"):
            self.phone.page("‹ Reminders", "Reminders")
        self.phone.wait_for(title, 12, fault=True)

    def elsewhere(self) -> str:
        """Ada does not live here any more, as if she were enrolled on another Portal only. Her reminder stays hers."""
        if not holding(self.portal.has("reminders"), FERN):
            raise Unproven("there is no reminder of Ada's to change")
        self.portal.people((OTHER,))
        phone = self.phone
        phone.again()
        phone.connected()
        self.sees_reminder(FERN)
        phone.press(FERN)
        phone.write(0, SOIL)
        phone.press("Save")
        saved = self.portal.until("the new title", lambda: holding(self.portal.has("reminders"), SOIL))
        if not saved:
            raise Fault("the new title did not arrive")
        if saved["person"] != OWNER[0]:
            raise Fault(f"changing the title gave the reminder to {saved['for']}")
        return f"still for {saved['for']}"

    def chore(self) -> str:
        phone = self.phone
        phone.page("‹ Chores", "Chores")
        phone.press("Add a kid")
        phone.write(0, "Cleo")
        phone.press("Save")
        if not self.portal.until("the kid", lambda: holding(self.portal.has("chores"), "Cleo")):
            raise Fault("the kid “Cleo” did not arrive")
        phone.press("Add a chore")
        phone.write(0, "Feed the fish")
        phone.press("Save")
        if not self.portal.until("the chore", lambda: holding(self.portal.has("chores"), "Feed the fish")):
            raise Fault("the chore did not arrive")
        phone.wait_for("Feed the fish", 12, fault=True)
        return "a kid and a chore"

    def find_setting(self, title: str):
        self.phone.tab("Settings")
        self.phone.wait_for("Search settings")
        self.phone.write(0, title)
        return self.phone.switch(title)

    def setting(self) -> str:
        before = self.portal.setting("calling", "groupsOn")
        on, box = self.find_setting("Group calls")
        if on != before:
            raise Fault(f"“Group calls” is {before} on the launcher, the phone shows {on}")
        self.phone.tap(box)
        if not self.portal.until("the change", lambda: self.portal.setting("calling", "groupsOn") != before):
            raise Fault("switched on the phone, the launcher did not change it")
        return f"{before} to {not before}"

    def locked(self) -> str:
        """Drop-ins may be turned on only at the Portal. The phone must not say that it worked."""
        if self.portal.setting("calling", "dropInsOn"):
            raise Unproven("drop-ins are on already")
        _, box = self.find_setting("Drop-ins on this Portal")
        self.phone.tap(box)
        self.phone.top()
        self.phone.wait("an answer of the phone", lambda s: next((t for t in s.texts if "1 failed" in t or "only" in t.lower() and
                                                                  "turn" in t.lower() or "rejected" in t), None), 20, fault=True)
        texts = self.phone.look().texts
        if self.portal.setting("calling", "dropInsOn"):
            raise Fault("the phone has turned drop-ins on")
        if any(t.startswith("1 confirmed") for t in texts):
            raise Fault("the phone says it is confirmed, but it is not")
        said = next((t for t in texts if "rejected" in t or "Only" in t), "a failure without words")
        self.results.note("LOOK", "pair/locked-switch", f"{self.phone.evidence('locked-switch')}: “{said}”")
        return "still off"

    def layout(self) -> str:
        phone = self.phone
        kinds = [w.get("kind") for w in self.portal.has("layout")["layout"]["widgets"]]
        kind, title = next((w for w in WIDGETS if w[0] not in kinds), (None, None))
        if kind is None:
            raise Unproven(f"all of them are on Home already: {kinds}")
        phone.page("Save layout", "Home layout")
        phone.press("Add Hearthpane widget")
        phone.tap(phone.wait(f"“{title}” in the menu", lambda s: s.buttons(title)[-1:])[0])
        phone.press("Save layout")
        if not self.portal.until("the widget", lambda: kind in [w.get("kind") for w in self.portal.has("layout")["layout"]["widgets"]]):
            raise Fault(f"“{title}” was saved on the phone, it is not on the launcher")
        return title

    def update_card(self) -> str:
        """The offer is made up by between.py: the launcher has no way to GitHub here."""
        self.between.offer = True
        self.phone.again()
        self.sees_update()
        if not self.phone.look().buttons("Update now"):
            raise Fault("the offer has no button")
        return "an offer made up here; “Update now” is not pressed"

    def sees_update(self) -> None:
        self.phone.tab("Home")
        self.phone.top()
        self.phone.wait_for(OFFERED, 15, fault=True)

    def contact(self) -> str:
        """The launcher signs its answers for calls with the household's key: only with the same key the phone knows its state."""
        phone = self.phone
        phone.page("This home", "Calls")

        def state(screen):
            row = screen.named(NAME)
            words = [n.text for w in row for n in screen.nodes if n.text and n.text != NAME and 0 <= n.box.top - w.box.top < 130 and
                     n.box.top > 400 and w.box.top > 400]
            return next((t for t in words if t.startswith(REACHED)), None)
        return phone.wait(f"{NAME} among the contacts, reached", state, 20, fault=True)

    # ---- the end of a pairing ----

    def again(self) -> None:
        phone, portal, check = self.phone, self.portal, self.results.check
        self.ready()
        with check(AGAIN[0]):
            phone.tab("Home")
            if not self.between.phone_id:
                raise Unproven("no pairing was seen, so the phone's number is not known")
            portal.remove(self.between.phone_id)
            phone.top()
            phone.wait_for(f"Pair {NAME} again", 45, fault=True)
        with check(AGAIN[1]):
            phone.press("Pair again")
            # the app doesn't fill in the old address: it could be somebody else's by now
            phone.pair(portal.pin(), title=f"Pair {NAME} again")
            phone.connected()
        with check(AGAIN[2]):
            phone.press("Active Portal")
            phone.press("Forget this Portal")
            phone.wait_for("Forget this Portal?")
            phone.press("Forget")
            phone.wait_for("Connect your first Portal", 15, fault=True)
        with check(AGAIN[3]):
            self.first_pairing()

    # ---- can this test fail at all? ----

    def red(self) -> None:
        self.ready()
        if not holding(self.portal.has("timers"), KITE):
            self.portal.start_timer(KITE)
        title = next((t for t in (SOIL, FERN) if holding(self.portal.has("reminders"), t)), "")
        self.between.offer = True
        try:
            self.must_fail(RED[0], "timers", "timers", self.sees_timer)
            self.must_fail(RED[1], "reminders", "reminders", lambda: self.sees_reminder(title), bool(title))
            self.must_fail(RED[2], "ota", "ota", self.sees_update)
        finally:
            self.between.break_field()
            self.between.offer = False
            self.portal.end_timers()

    def must_fail(self, name: str, route: str, field: str, work, there: bool = True) -> None:
        """The same check as before: good first, then with one field renamed on its way, and good once more."""
        with self.results.check(name, go_on=True) as seen:
            if not there:
                raise Unproven("the thing to look for is not there")
            for broken in (False, True, False):
                self.between.break_field(f"/remote/{route}" if broken else "", field)
                self.phone.again()
                try:
                    work()
                except Fault as error:
                    if not broken:
                        raise Unproven(f"it fails also without a renamed field: {error}") from error
                    if not self.between.changed:
                        raise Unproven("it failed, but no field was renamed") from error
                    seen.append(f"with “{field}” as “{field}Z” it fails, as it must")
                else:
                    if broken:
                        raise Fault(f"“{field}” was renamed {self.between.changed} times and the check did not notice")

    # ---- real answers for the phone's unit tests ----

    def fixtures(self) -> None:
        with self.results.check(FIXTURES[0]) as seen:
            count = self.between.save(self.phone.out / "fixtures", self.launcher_name)
            if count < 10:
                raise Unproven(f"only {count} answers were seen")
            seen.append(f"{count} answers of {self.launcher_name}")
            if sizes := getattr(self.between, "sizes", []):
                self.results.note("REPORT", FIXTURES[0], f"GET /remote/settings: {len(sizes)} answers, first {sizes[0][0]} bytes, last {sizes[-1][0]}, "
                                  f"largest {max(sizes)[0]}; {', '.join(sorted({how for _, how in sizes}))}")
