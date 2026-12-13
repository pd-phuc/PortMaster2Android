#!/bin/bash
# A made-up port for the packer's tests: shaped like a PortMaster gmloader port, with no game in it.
GAMEDIR="/$directory/ports/fakegm"
cd $GAMEDIR
$GPTOKEYB "gmloadernext.aarch64" -c "./fakegm.gptk" &
./gmloadernext.aarch64 -c gmloader.json
