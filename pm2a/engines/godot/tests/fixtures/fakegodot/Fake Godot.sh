#!/bin/bash
# A made-up port for the packer's tests, shaped like a PortMaster Godot port that renames the player's pack on first run.
XDG_DATA_HOME=${XDG_DATA_HOME:-$HOME/.local/share}
if [ -d "/opt/system/Tools/PortMaster/" ]; then
  controlfolder="/opt/system/Tools/PortMaster"
elif [ -d "$XDG_DATA_HOME/PortMaster/" ]; then
  controlfolder="$XDG_DATA_HOME/PortMaster"
else
  controlfolder="/roms/ports/PortMaster"
fi
source $controlfolder/control.txt
get_controls
GAMEDIR=/$directory/ports/fakegodot
cd $GAMEDIR

if [ -f "gamedata/FakeGame_linux.pck" ]; then
  mv "gamedata/FakeGame_linux.pck" "gamedata/fakegame.pck"
fi

runtime="frt_3.5.2"
if [ ! -f "$controlfolder/libs/${runtime}.squashfs" ]; then
  echo "no runtime"
  exit 1
fi
godot_dir="$HOME/godot"
godot_file="$controlfolder/libs/${runtime}.squashfs"
$ESUDO mkdir -p "$godot_dir"
$ESUDO umount "$godot_file" || true
$ESUDO mount "$godot_file" "$godot_dir"
PATH="$godot_dir:$PATH"

$GPTOKEYB "$runtime" -c "./fakegodot.gptk" &
pm_platform_helper "$runtime"
"$runtime" $GODOT_OPTS --video-driver GLES2 --audio-driver ALSA --main-pack "gamedata/fakegame.pck"

$ESUDO umount "$godot_dir"
pm_finish
