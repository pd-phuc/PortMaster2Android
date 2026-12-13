# SPDX-License-Identifier: GPL-3.0-or-later
"""Read what PortMaster ships for a port: its port.json and its launch script."""

import json
import re
from pathlib import Path


class Port:
    def __init__(self, folder, info, script):
        self.folder = Path(folder)     # ports/<name>
        self.info = info               # port.json
        self.script = script           # the launch script's path, or None

    @property
    def attr(self):
        return self.info.get("attr", {})

    @property
    def title(self):
        return self.attr.get("title") or self.slug

    @property
    def slug(self):
        name = self.info.get("name") or self.folder.name
        return re.sub(r"\.zip$", "", name)

    def script_text(self):
        return self.script.read_text(errors="replace") if self.script else ""


def read_port(folder):
    """Read ports/<name>/: port.json and the launch script it lists (the first .sh in "items")."""
    folder = Path(folder)
    info = json.loads((folder / "port.json").read_text(encoding="utf-8"))
    script = None
    for item in info.get("items", []):
        if item.endswith(".sh") and (folder / item).is_file():
            script = folder / item
            break
    return Port(folder, info, script)
