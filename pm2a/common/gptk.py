# SPDX-License-Identifier: GPL-3.0-or-later
"""Read a port's gptokeyb mapping (.gptk) into Android key names.

PortMaster runs gptokeyb beside a port to turn controller buttons into keyboard keys for games that only read the
keyboard. A .gptk file is ``button = key`` lines. On Android there is no gptokeyb: the app shell applies the same map
to the device's own buttons. This module turns the file into ``{android button: android key}``, both as Android
KeyEvent names without the ``KEYCODE_`` prefix (``BUTTON_A``, ``DPAD_UP``, ``Z``, ``ENTER``), plus the four
``LEFT_ANALOG_*`` directions, which the app shell reads from the left stick.
"""

import re

# gptokeyb button names -> Android key names (KeyEvent.KEYCODE_<name>).
BUTTONS = {
    "a": "BUTTON_A", "b": "BUTTON_B", "x": "BUTTON_X", "y": "BUTTON_Y",
    "l1": "BUTTON_L1", "r1": "BUTTON_R1", "l2": "BUTTON_L2", "r2": "BUTTON_R2",
    "l3": "BUTTON_THUMBL", "r3": "BUTTON_THUMBR",
    "start": "BUTTON_START", "back": "BUTTON_SELECT", "select": "BUTTON_SELECT", "guide": "BUTTON_MODE",
    "up": "DPAD_UP", "down": "DPAD_DOWN", "left": "DPAD_LEFT", "right": "DPAD_RIGHT",
    "left_analog_up": "LEFT_ANALOG_UP", "left_analog_down": "LEFT_ANALOG_DOWN",
    "left_analog_left": "LEFT_ANALOG_LEFT", "left_analog_right": "LEFT_ANALOG_RIGHT",
}

# gptokeyb key names -> Android key names. Letters and digits are added below.
KEYS = {
    "esc": "ESCAPE", "enter": "ENTER", "return": "ENTER", "tab": "TAB", "space": "SPACE",
    "backspace": "DEL", "del": "FORWARD_DEL", "delete": "FORWARD_DEL", "insert": "INSERT",
    "home": "MOVE_HOME", "end": "MOVE_END", "pageup": "PAGE_UP", "pagedown": "PAGE_DOWN",
    "up": "DPAD_UP", "down": "DPAD_DOWN", "left": "DPAD_LEFT", "right": "DPAD_RIGHT",
    "shift": "SHIFT_LEFT", "leftshift": "SHIFT_LEFT", "rightshift": "SHIFT_RIGHT",
    "ctrl": "CTRL_LEFT", "leftctrl": "CTRL_LEFT", "rightctrl": "CTRL_RIGHT",
    "alt": "ALT_LEFT", "leftalt": "ALT_LEFT", "rightalt": "ALT_RIGHT",
    "minus": "MINUS", "equal": "EQUALS", "equals": "EQUALS", "comma": "COMMA", "dot": "PERIOD", "period": "PERIOD",
    "slash": "SLASH", "backslash": "BACKSLASH", "semicolon": "SEMICOLON", "apostrophe": "APOSTROPHE",
    "grave": "GRAVE", "leftbrace": "LEFT_BRACKET", "rightbrace": "RIGHT_BRACKET",
    "/": "SLASH", "-": "MINUS", "=": "EQUALS", ",": "COMMA", ".": "PERIOD", ";": "SEMICOLON",
}
KEYS.update({c: c.upper() for c in "abcdefghijklmnopqrstuvwxyz"})
KEYS.update({str(d): str(d) for d in range(10)})
KEYS.update({f"f{n}": f"F{n}" for n in range(1, 13)})

# Values that map a button to nothing.
NONE_VALUES = {"", '"', '\\"', "none"}

_LINE = re.compile(r"^\s*([A-Za-z0-9_]+)\s*=\s*(.*?)\s*$")


class Mapping:
    def __init__(self):
        self.keys = {}        # android button -> android key ("" = dropped)
        self.skipped = []     # (line number, text, reason) for what could not be carried over

    def as_json(self):
        return dict(sorted(self.keys.items()))


def parse(text):
    """Parse the text of a .gptk file. Unknown buttons, mouse targets and settings are listed in ``skipped``."""
    m = Mapping()
    for n, raw in enumerate(text.splitlines(), 1):
        line = raw.split("#", 1)[0]
        match = _LINE.match(line)
        if not match:
            continue
        button, value = match.group(1).lower(), match.group(2)
        # "key repeat" asks gptokeyb to auto-repeat; the key is the first word.
        key = value.split()[0].lower() if value.split() else ""
        if button not in BUTTONS:
            if key not in NONE_VALUES:
                m.skipped.append((n, raw.strip(), "not a button this app maps (setting, right stick or unknown)"))
            continue
        if key in NONE_VALUES:
            m.keys[BUTTONS[button]] = ""
            continue
        if key not in KEYS:
            m.skipped.append((n, raw.strip(), f"key {key!r} has no Android equivalent here (mouse or unknown)"))
            continue
        m.keys[BUTTONS[button]] = KEYS[key]
    return m
