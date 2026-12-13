#!/bin/bash
# A made-up port for the packer's tests, shaped like a PortMaster LÖVE port that changes its game on first run.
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
GAMEDIR=/$directory/ports/fakelove
cd $GAMEDIR
# First run: put the screen size into the game, the way ports patch Lua files.
if [ ! -f game/patched.txt ]; then
  echo "return { w = $DISPLAY_WIDTH, h = $DISPLAY_HEIGHT }" > game/screen.lua
  echo yes > game/patched.txt
fi
source $controlfolder/runtimes/"love_11.5"/love.txt
export FAKELOVE_LEVEL=2
export XDG_DATA_HOME="$GAMEDIR/conf"
$GPTOKEYB2 "$LOVE_GPTK" -c "./fakelove.ini" &
pm_platform_helper "$LOVE_BINARY"
$LOVE_RUN "$GAMEDIR/game" --level 2
pm_finish
