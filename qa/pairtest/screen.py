# Copyright (c) 2026 Starbright Lab.
#
# This source code is licensed under the MIT license found in the
# LICENSE file in the root directory of this source tree.

"""What is on the screen, read from an accessibility dump. Pure: no device here."""
import re
import xml.etree.ElementTree as ET
from dataclasses import dataclass
from typing import NamedTuple, Optional

BOUNDS = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")

TICKS = re.compile(r"\b\d+:\d\d(:\d\d)?\b")


class Box(NamedTuple):
    left: int
    top: int
    right: int
    bottom: int

    @property
    def width(self) -> int:
        return self.right - self.left

    @property
    def height(self) -> int:
        return self.bottom - self.top

    @property
    def center(self) -> tuple:
        return (self.left + self.right) // 2, (self.top + self.bottom) // 2

    @property
    def empty(self) -> bool:
        return self.width <= 0 or self.height <= 0

    def inside(self, other: "Box", slack: int = 1) -> bool:
        return (self.left >= other.left - slack and self.top >= other.top - slack and
                self.right <= other.right + slack and self.bottom <= other.bottom + slack)

    def overlap(self, other: "Box", slack: int = 2) -> bool:
        return (min(self.right, other.right) - max(self.left, other.left) > slack and
                min(self.bottom, other.bottom) - max(self.top, other.top) > slack)


@dataclass(frozen=True)
class Node:
    number: int
    parent: Optional[int]
    text: str
    desc: str
    kind: str
    package: str
    clickable: bool
    enabled: bool
    checked: bool
    focused: bool
    scrollable: bool
    box: Box


class Screen:
    def __init__(self, xml: str):
        start, end = xml.find("<hierarchy"), xml.rfind("</hierarchy>")
        if start < 0 or end < 0:
            raise ValueError("no hierarchy in the dump")
        self.xml = xml[start:end + len("</hierarchy>")]
        self.nodes = []
        for top in ET.fromstring(self.xml).findall("node"):
            self._add(top, None)

    def _add(self, element, parent) -> None:
        get, yes = element.get, lambda key: element.get(key) == "true"
        place = BOUNDS.fullmatch(get("bounds", ""))
        number = len(self.nodes)
        self.nodes.append(Node(number, parent, get("text", ""), get("content-desc", ""), get("class", ""), get("package", ""),
                               yes("clickable"), yes("enabled"), yes("checked"), yes("focused"), yes("scrollable"),
                               Box(*map(int, place.groups())) if place else Box(0, 0, 0, 0)))
        for child in element.findall("node"):
            self._add(child, number)

    @property
    def package(self) -> str:
        return self.nodes[0].package if self.nodes else ""

    @property
    def texts(self) -> list:
        """Every text and description that can be seen."""
        return [word for n in self.nodes if not n.box.empty for word in dict.fromkeys((n.text, n.desc)) if word]

    def has(self, label: str) -> bool:
        return label in self.texts

    def starting(self, front: str) -> Optional[str]:
        return next((t for t in self.texts if t.startswith(front)), None)

    def named(self, label: str) -> list:
        return [n for n in self.nodes if label in (n.text, n.desc) and not n.box.empty]

    def control(self, node: Node) -> Optional[Node]:
        """The node itself or the nearest one around it that can be tapped."""
        while node is not None and not node.clickable:
            node = self.nodes[node.parent] if node.parent is not None else None
        return node

    def buttons(self, label: str, matches=None) -> list:
        """The boxes of everything with this label that can be tapped now, each once. Not the fields."""
        fits = matches or (lambda text: text == label)
        found = {}
        for node in self.nodes:
            if node.box.empty or not (fits(node.text) or fits(node.desc)):
                continue
            control = self.control(node)
            if control is not None and control.enabled and not control.box.empty and not control.kind.endswith("EditText"):
                found[control.box] = control
        return list(found)

    def scrollables(self) -> list:
        found = {n.box for n in self.nodes if n.scrollable and n.box.height >= 150 and n.box.width >= 150}
        return sorted(found, key=lambda box: -box.width * box.height)

    def part(self, box: Box) -> tuple:
        """What is in this box, to tell whether it has moved. The clock above changes by itself, and so does a running timer:
        of a time only the height on the screen counts."""
        def told(n) -> tuple:
            if TICKS.search(n.text) or TICKS.search(n.desc):
                return TICKS.sub("#", n.text), TICKS.sub("#", n.desc), n.box.top, n.box.bottom
            return n.text, n.desc, n.box
        return tuple(told(n) for n in self.nodes if not n.box.empty and n.box != box and n.box.inside(box))
