# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""Reads what Android and the app's own files say. Pure: no device here."""
import re
from xml.sax.saxutils import escape, quoteattr


# ---- the app's own files ----

class Long(int):
    """A whole number that the app reads with getLong: with an <int> it would crash."""


def prefs_xml(values: dict) -> str:
    lines = ["<?xml version='1.0' encoding='utf-8' standalone='yes' ?>", "<map>"]
    for key, value in values.items():
        if isinstance(value, bool):
            lines.append(f"    <boolean name={quoteattr(key)} value=\"{str(value).lower()}\" />")
        elif isinstance(value, (set, frozenset)):
            lines += [f"    <set name={quoteattr(key)}>", *(f"        <string>{escape(word)}</string>" for word in sorted(value)), "    </set>"]
        elif isinstance(value, int):
            lines.append(f"    <{'long' if isinstance(value, Long) else 'int'} name={quoteattr(key)} value=\"{value:d}\" />")
        else:
            lines.append(f"    <string name={quoteattr(key)}>{escape(value)}</string>")
    return "\n".join([*lines, "</map>", ""])


# ---- the log ----

def crash_lines(log: str, package: str) -> list:
    """Every line that says that a process of the launcher crashed or did not answer."""
    name = re.escape(package) + r"(?::[\w.]+)?"
    signs = (re.compile(rf"AndroidRuntime\s*: Process: {name}, PID"), re.compile(rf">>> {name} <<<"), re.compile(rf"ANR in {name}\b"),
             re.compile(rf"am_(?:crash|anr)\s*: \[\d+,\d+,{name},"))
    return [line.strip() for line in log.splitlines() if any(sign.search(line) for sign in signs)]


def dropbox_lines(text: str, package: str) -> list:
    """"dumpsys dropbox --print": the crash entries of the launcher, also of the time before a restart of the device."""
    found, kind = [], ""
    for line in text.splitlines():
        head = re.match(r"^\d{4}-\d\d-\d\d \d\d:\d\d:\d\d (\S+)", line)
        if head:
            kind = head[1]
        elif kind.startswith(("data_app_crash", "data_app_anr", "data_app_native_crash")) and \
                re.match(rf"Process: {re.escape(package)}(?::|\s|$)", line):
            found.append(f"{kind}: {line.strip()}")
    return found
