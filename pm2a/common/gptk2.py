# SPDX-License-Identifier: GPL-3.0-or-later
"""Read a gptokeyb2 controls file (.ini, or a .gptk in gptokeyb2's format) into the same map as pm2a.common.gptk.

gptokeyb2 files have sections: ``[config]`` (deadzones, repeat rates), ``[controls]`` (the ``button = key`` lines the
app shell applies) and ``[controls:<mode>]`` (extra layers switched by a hotkey, which the app shell does not have).
Besides single keys, ``dpad``, ``left_analog`` and ``right_analog`` take a whole set: ``arrow_keys``, ``wasd`` or
``mouse_movement``. Only ``[controls]`` (or lines before any section) is read; the sets are expanded to their four
directions; mouse emulation, settings and extra layers are listed in ``skipped``.
"""

import re

from pm2a.common import gptk

SETS = {
    "arrow_keys": {"up": "up", "down": "down", "left": "left", "right": "right"},
    "wasd": {"up": "w", "down": "s", "left": "a", "right": "d"},
}
# Lines of [controls] that are settings of gptokeyb2 itself, not buttons.
SETTINGS = {"overlay"}

_SECTION = re.compile(r"^\s*\[([^\]]*)\]\s*$")
_LINE = re.compile(r"^\s*([A-Za-z0-9_]+)\s*=\s*(.*?)\s*$")


def parse(text):
    lines = []         # (original line number, rewritten text) for gptk.parse
    skipped = []
    section = None
    for n, raw in enumerate(text.splitlines(), 1):
        line = raw.split("#", 1)[0]
        sec = _SECTION.match(line)
        if sec:
            section = sec.group(1).strip().lower()
            continue
        if not line.strip():
            continue
        if section not in (None, "controls"):
            if section.startswith("controls:"):
                skipped.append((n, raw.strip(), f"in [{section}], a gptokeyb2 layer the app shell does not have"))
            continue
        m = _LINE.match(line)
        if not m:
            continue
        name, value = m.group(1).lower(), m.group(2).strip().strip('"').lower()
        if name in SETTINGS:
            continue
        if name in ("dpad", "left_analog", "right_analog"):
            if value in SETS:
                prefix = "" if name == "dpad" else name + "_"
                for direction, key in SETS[value].items():
                    lines.append((n, f"{prefix}{direction} = {key}"))
            elif value not in ("", "none"):
                skipped.append((n, raw.strip(), f"{value!r} (mouse or other emulation) is not carried over"))
            continue
        lines.append((n, f"{name} = {m.group(2)}"))
    # gptk.parse numbers lines itself: give it one line per entry and put the original numbers back.
    mapping = gptk.parse("\n".join(text for _, text in lines))
    numbers = [n for n, _ in lines]
    mapping.skipped = sorted(skipped + [(numbers[i - 1], t, why) for i, t, why in mapping.skipped])
    return mapping


def looks_like_gptokeyb2(text):
    """True when the text has gptokeyb2 sections (a .gptk can be in either format)."""
    return any(_SECTION.match(line.split("#", 1)[0]) for line in text.splitlines())
