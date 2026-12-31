# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""What each check found. A check that was planned and never decided is NOT RUN, whatever the reason."""
import datetime
from contextlib import contextmanager
from pathlib import Path


class Fault(Exception):
    """The app did something wrong."""


class Unproven(Exception):
    """The test did not get as far as the app, or cannot tell."""


class Over(Exception):
    """This group of checks cannot go on."""


class Stopped(BaseException):
    """Time is over, or somebody stopped us."""


class Results:
    def __init__(self, plan: list, out: Path, evidence=None):
        if len(set(plan)) != len(plan):
            raise ValueError("a check is planned twice")
        self.plan, self.out, self.evidence = list(plan), out, evidence
        self.found, self.notes = {}, []

    def say(self, word: str, name: str, detail: str = "") -> None:
        line = f"{word:8}{name}" + (f": {detail}" if detail else "")
        print(f"{datetime.datetime.now():%H:%M:%S} {line}", flush=True)

    def put(self, word: str, name: str, detail: str = "") -> None:
        if name not in self.plan:
            raise ValueError(f"not a planned check: {name}")
        if name in self.found and self.found[name][0] != "PASS":
            return                          # a FAIL is never taken back
        self.found[name] = (word, " ".join(str(detail).split()))
        self.say(word, name, self.found[name][1])

    def note(self, word: str, name: str, detail: str) -> None:
        """LOOK: a person must look. REPORT: a finding that is not a fault of the app. Neither changes the result."""
        self.notes.append((word, name, detail))
        self.say(word, name, detail)

    def picture(self, name: str) -> str:
        try:
            return self.evidence(name) if self.evidence else ""
        except Exception as error:          # noqa: BLE001 - the result matters more than its picture
            return f"no picture: {error}"

    @contextmanager
    def check(self, name: str, go_on: bool = False):
        """PASS when the block ends without an error. The block adds to the list what it saw."""
        details = []
        try:
            yield details
        except Fault as error:
            self.put("FAIL", name, f"{error} [{self.picture(name)}]")
        except Unproven as error:
            self.put("NOT RUN", name, f"{error} [{self.picture(name)}]")
        except Exception as error:          # noqa: BLE001 - a mistake of this kit is no fault of the app
            self.put("NOT RUN", name, f"mistake in the kit, {type(error).__name__}: {error} [{self.picture(name)}]")
        else:
            self.put("PASS", name, "; ".join(map(str, details)))
            return
        if not go_on:
            raise Over(name)

    def group(self, prefix: str, work) -> None:
        """Runs `work`. What it did not decide of the checks that begin with `prefix` is NOT RUN."""
        why = "the steps before it ended without it"
        try:
            work()
        except Over as error:
            why = f"not reached after {error}"
        except Exception as error:          # noqa: BLE001
            why = f"{type(error).__name__}: {error} [{self.picture(prefix)}]"
        for name in self.plan:
            if name.startswith(prefix) and name not in self.found:
                self.put("NOT RUN", name, why)

    def finish(self, why: str = "not reached") -> int:
        """Writes results.txt. 0 only if every planned check is a PASS."""
        for name in self.plan:
            if name not in self.found:
                self.put("NOT RUN", name, why)
        words = [word for word, _ in self.found.values()]
        total = f"{words.count('PASS')} PASS, {words.count('FAIL')} FAIL, {words.count('NOT RUN')} NOT RUN"
        lines = [f"{word:8}{name}: {detail}" for name, (word, detail) in self.found.items()]
        lines += [f"{word:8}{name}: {detail}" for word, name, detail in self.notes]
        (self.out / "results.txt").write_text("\n".join([total, *lines]) + "\n")
        print("\n==== " + total, flush=True)
        for line in lines:
            if not line.startswith("PASS"):
                print(line, flush=True)
        if "FAIL" in words:
            return 1
        return 0 if words and set(words) == {"PASS"} else 4
