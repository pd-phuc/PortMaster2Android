# SPDX-License-Identifier: GPL-3.0-or-later
"""Make a port folder around the stand-in runner, shaped like a PortMaster gmloader port, for the packer and the app
shell to be tried end to end without any game:

    python3 -m pm2a.engines.gamemaker.tests.standin.make_port <built libyoyo.so> <new folder>
"""

import shutil
import sys
import zipfile
from pathlib import Path

FIXTURE = Path(__file__).resolve().parent.parent / "fixtures" / "fakegm"


def make_port(libyoyo, dest):
    dest = Path(dest)
    shutil.copytree(FIXTURE, dest)
    with zipfile.ZipFile(dest / "fakegm" / "fakegm.port", "w") as z:
        z.write(libyoyo, "lib/arm64-v8a/libyoyo.so")
        z.writestr("assets/game.droid", b"stand-in: no game")
    return dest


if __name__ == "__main__":
    print(make_port(sys.argv[1], sys.argv[2]))
