# SPDX-License-Identifier: GPL-3.0-or-later
"""Make a PortMaster-shaped Godot port around a stand-in game's pack, for the packer's end-to-end check in CI:

    python3 -m pm2a.engines.godot.tests.standin.make_port <game.pck> <runtime, like frt_3.5.2> <new port folder>

The pack comes from one of the stand-in projects beside this file (godot3/, godot4/), exported by Godot's own headless
editor. The port is laid out as PortMaster's Godot ports are: port.json, a launch script that mounts the runtime and
runs it with --main-pack, the game folder with gamedata/ and a .gptk.
"""

import json
import shutil
import sys
from pathlib import Path

SCRIPT = """#!/bin/bash
# PM2A stand-in port (pm2a/engines/godot/tests/standin), shaped like PortMaster's Godot ports.
XDG_DATA_HOME=${{XDG_DATA_HOME:-$HOME/.local/share}}
if [ -d "/opt/system/Tools/PortMaster/" ]; then
  controlfolder="/opt/system/Tools/PortMaster"
elif [ -d "$XDG_DATA_HOME/PortMaster/" ]; then
  controlfolder="$XDG_DATA_HOME/PortMaster"
else
  controlfolder="/roms/ports/PortMaster"
fi
source $controlfolder/control.txt
get_controls
GAMEDIR=/$directory/ports/standin
cd $GAMEDIR
runtime="{runtime}"
godot_dir="$HOME/godot"
godot_file="$controlfolder/libs/${{runtime}}.squashfs"
$ESUDO mkdir -p "$godot_dir"
$ESUDO mount "$godot_file" "$godot_dir"
PATH="$godot_dir:$PATH"
$GPTOKEYB "$runtime" -c "./standin.gptk" &
pm_platform_helper "$runtime"
"$runtime" $GODOT_OPTS {driver} --main-pack "gamedata/standin.pck"
$ESUDO umount "$godot_dir"
pm_finish
"""

GPTK = """back = esc
start = enter
a = z
b = x
"""


def main(argv):
    pck, runtime, out = argv
    out = Path(out)
    if out.exists():
        raise SystemExit(f"{out} exists")
    game = out / "standin"
    (game / "gamedata").mkdir(parents=True)
    shutil.copyfile(pck, game / "gamedata/standin.pck")
    (game / "standin.gptk").write_text(GPTK)
    driver = "--rendering-driver opengl3_es --audio-driver ALSA" if runtime.startswith("godot_4") else ""
    (out / "Stand-in.sh").write_text(SCRIPT.format(runtime=runtime, driver=driver))
    (out / "port.json").write_text(json.dumps({
        "version": 4, "name": "standin.zip", "items": ["Stand-in.sh", "standin"],
        "attr": {"title": "PM2A Godot stand-in", "rtr": True, "runtime": [runtime + ".squashfs"]},
    }, indent=2) + "\n")


if __name__ == "__main__":
    main(sys.argv[1:])
