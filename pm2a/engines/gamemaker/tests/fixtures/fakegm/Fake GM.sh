#!/bin/bash
# A made-up port for the packer's tests: shaped like a PortMaster gmloader port, with no game in it.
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
GAMEDIR="/$directory/ports/fakegm"
cd $GAMEDIR
$GPTOKEYB "gmloadernext.aarch64" -c "./fakegm.gptk" &
pm_platform_helper "$GAMEDIR/gmloadernext.aarch64"
./gmloadernext.aarch64 -c gmloader.json
pm_finish
