# SPDX-License-Identifier: GPL-3.0-or-later
"""Which Godot a port runs on, and the official Android engine library (godot-lib .aar) for it.

PortMaster runs Godot ports on its runtimes: FRT builds (frt_<version>) for Godot 2 and 3 and up to 4.1, official
Linux builds (godot_<version>) from 4.2 on, listed in runtimes/runtimes.json. The app shell uses the same engine
version, from the official Android library Godot publishes with each stable release on GitHub
(godot-lib.<version>.stable.release.aar for 3.x, .template_release.aar for 4.x), so the port's pack runs on the
engine it was made for.

The library's Java side changed twice, so the shell has one small source set per family:

- "g32": 3.2.x, where org.godotengine.godot.Godot is the activity itself;
- "g33": 3.3 to 4.1, a FullScreenGodotApp activity holding Godot as a fragment;
- "g42": 4.2 on, GodotActivity, with the engine reached through getGodot().
"""

import re

AAR_URL = "https://github.com/godotengine/godot/releases/download/{version}-stable/{name}"

# Versions that have no official Android library (Godot 2, 3.0, 3.1; 3.7 is a development build in PortMaster).
NO_ANDROID_LIBRARY = {(2, 1, 6), (3, 0, 6), (3, 1, 2), (3, 7, 0)}

RUNTIME_RE = re.compile(r"^(?:frt|godot)_(\d+)\.(\d+)(?:\.(\d+))?(?:_v\d+)?(\.mono)?(?:\.squashfs)?$")


class VersionError(Exception):
    pass


class Godot:
    def __init__(self, major, minor, patch=0, mono=False, runtime=None):
        self.major, self.minor, self.patch = major, minor, patch
        self.mono = mono
        self.runtime = runtime

    @property
    def tuple(self):
        return (self.major, self.minor, self.patch)

    @property
    def name(self):
        """As Godot names its releases: 3.5.2, 4.3 (no .0)."""
        return f"{self.major}.{self.minor}" + (f".{self.patch}" if self.patch else "")

    @property
    def family(self):
        v = (self.major, self.minor)
        if v == (3, 2):
            return "g32"
        if (3, 3) <= v < (4, 2):
            return "g33"
        if v >= (4, 2):
            return "g42"
        return None

    @property
    def aar_name(self):
        kind = "release" if self.major == 3 else "template_release"
        return f"godot-lib.{self.name}.stable.{kind}.aar"

    @property
    def aar_url(self):
        return AAR_URL.format(version=self.name, name=self.aar_name)

    def problem(self):
        """Why this version cannot be packed (None if it can)."""
        if self.mono:
            return f"Godot {self.name} with C# (Mono/.NET): the app shell has no .NET runtime yet"
        if self.tuple in NO_ANDROID_LIBRARY or self.family is None:
            return f"Godot {self.name}: Godot publishes no Android library for this version"
        return None

    def __repr__(self):
        return f"Godot({self.name}{', mono' if self.mono else ''})"


def from_runtime(name):
    """The Godot of a PortMaster runtime name (frt_3.5.2, godot_4.3, godot_4.4.1.mono, frt_3.0.6_v1.squashfs)."""
    m = RUNTIME_RE.match(name.strip())
    if not m:
        raise VersionError(f"{name!r} is not a Godot runtime")
    return Godot(int(m.group(1)), int(m.group(2)), int(m.group(3) or 0), bool(m.group(4)), name)


def from_string(text):
    """A version the user gives (--godot 3.5.3)."""
    m = re.match(r"^(\d+)\.(\d+)(?:\.(\d+))?$", text.strip())
    if not m:
        raise VersionError(f"{text!r} is not a Godot version (like 3.5.2 or 4.3)")
    return Godot(int(m.group(1)), int(m.group(2)), int(m.group(3) or 0))


def runtime_in_script(text):
    """The Godot runtime a launch script names (runtime="frt_3.5.2"), or None."""
    m = re.search(r"""^\s*runtime=["']?((?:frt|godot)_[0-9][^"'\s]*)""", text, re.M)
    if m:
        return m.group(1)
    m = re.search(r"\b((?:frt|godot)_\d+\.\d+(?:\.\d+)?(?:_v\d+)?(?:\.mono)?)(?:\.squashfs)?\b", text)
    return m.group(1) if m else None
