# SPDX-License-Identifier: GPL-3.0-or-later
"""Run a Godot port's launch script in the stand-in PortMaster (pm2a/common/standin.py) to see how it starts the game.

Godot ports mount a runtime (frt_<version> or godot_<version>) at $HOME/godot (or put it on PATH) and run it as
``"$runtime" $GODOT_OPTS --main-pack <pack> [options]``, often after a first-run step that patches the player's pack
with xdelta or renames it. Here every Godot runtime name is a recorder, both in $HOME/godot and on PATH: when the script
starts the game, it notes the runtime's name, the folder and the arguments and exits. The packer then packs that pack,
patched exactly as the port would have run it.
"""

import json
import os
from pathlib import Path

from pm2a.common import standin
from pm2a.engines.godot.packer.versions import runtime_in_script

PrepareError = standin.StandinError

RECORDER = """#!/bin/sh
# PM2A: stands in for the Godot runtime. Notes how the port's launch script started the game, then exits.
{
  echo "runtime=$(basename "$0")"
  echo "cwd=$PWD"
  for a in "$@"; do printf 'arg=%s\\n' "$a"; done
  echo "end="
} >> "$PM2A_RECORD"
exit 0
"""


class Launch:
    def __init__(self, runtime, cwd, args, log):
        self.runtime = runtime      # the runtime's name as the script ran it (frt_3.5.2)
        self.cwd = Path(cwd)
        self.args = args            # the arguments after it
        self.log = Path(log)

    def option(self, *names):
        """The value after the first of `names` in the arguments (--main-pack x), or None."""
        for i, a in enumerate(self.args[:-1]):
            if a in names:
                return self.args[i + 1]
        return None

    def main_pack(self):
        pack = self.option("--main-pack", "-main_pack", "--path", "-path")
        if pack is None:
            return None
        p = Path(pack)
        return p if p.is_absolute() else self.cwd / p


def runtime_names(runtimes_json=None):
    """Every Godot runtime name PortMaster has (from runtimes/runtimes.json when given), without .squashfs."""
    names = set()
    if runtimes_json and Path(runtimes_json).is_file():
        for key in json.loads(Path(runtimes_json).read_text()):
            stem = key[:-len(".squashfs")] if key.endswith(".squashfs") else key
            if stem.startswith(("frt_", "godot_")):
                names.add(stem)
    return names


def prepare(port, sandbox, runtimes_json=None, display=(1920, 1080), timeout=3600):
    """Copy the port into `sandbox` and run its launch script there. Returns how it started Godot."""
    sb = standin.Sandbox(sandbox)
    sb.install(port, display)
    record = sb.root / "godot-record.txt"
    names = runtime_names(runtimes_json)
    for r in port.attr.get("runtime") or []:
        stem = r[:-len(".squashfs")] if r.endswith(".squashfs") else r
        if stem.startswith(("frt_", "godot_")):
            names.add(stem)
    named = runtime_in_script(port.script_text()) if port.script else None
    if named:
        names.add(named)
    if not names:
        raise PrepareError(f"{port.folder}: no Godot runtime named in port.json or the launch script")
    for name in sorted(names):
        for path in (sb.home / "godot" / name, sb.bin / name):
            standin.write(path, RECORDER, executable=True)
    sb.env["PM2A_RECORD"] = str(record)
    sb.run(timeout)
    if not record.is_file():
        raise PrepareError(f"the launch script never started Godot; see {sb.log}")
    runtime, cwd, args = None, None, []
    for line in record.read_text().splitlines():
        k, _, v = line.partition("=")
        if k == "end":
            break  # the first launch counts
        if k == "runtime":
            runtime = v
        elif k == "cwd":
            cwd = v
        elif k == "arg":
            args.append(v)
    if (Path(cwd) / "patcherr.txt").is_file():
        raise PrepareError(f"the port's patch step failed; see {Path(cwd) / 'patcherr.txt'} and {sb.log}")
    launch = Launch(runtime, cwd, args, sb.log)
    pack = launch.main_pack()
    if pack is None or not pack.exists():
        raise PrepareError(f"Godot was started without a pack that is there ({' '.join(args) or 'no arguments'}); "
                           f"see {sb.log}")
    if not os.access(pack, os.R_OK):
        raise PrepareError(f"{pack} cannot be read")
    return launch
