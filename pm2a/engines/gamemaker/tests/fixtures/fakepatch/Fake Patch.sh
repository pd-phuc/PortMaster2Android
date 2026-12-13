#!/bin/bash
# A made-up port for the packer's tests, shaped like a PortMaster gmloader port with a first-run patch step.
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
GAMEDIR="/$directory/ports/fakepatch"
GMLOADER_JSON="$GAMEDIR/gmloader_test.json"
cd $GAMEDIR
if [ ! -f patchlog.txt ] || [ -f "$GAMEDIR/assets/data.win" ]; then
    if [ -f "$controlfolder/utils/patcher.txt" ]; then
        export PATCHER_FILE="$GAMEDIR/tools/patchscript"
        export PATCHER_GAME="$(basename "${0%.*}")"
        export controlfolder ESUDO
        source "$controlfolder/utils/patcher.txt"
    else
        pm_message "This port requires the latest version of PortMaster."
    fi
fi
$GPTOKEYB "gmloadernext.aarch64" &
pm_platform_helper "$GAMEDIR/gmloadernext.aarch64"
./gmloadernext.aarch64 -c "$GMLOADER_JSON"
pm_finish
