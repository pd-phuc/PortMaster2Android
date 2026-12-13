# SPDX-License-Identifier: GPL-3.0-or-later
"""A stand-in PortMaster on the build machine, for running a port's own launch script there.

Launch scripts do more than start the game: on first run many patch the game's files (xdelta patches, sed over Lua
files, UndertaleModTool scripts, unzip and re-zip), and they say exactly which file the engine is started with. Those
steps are free-form bash, different in each port, so instead of re-implementing them the engines' packers run the
script itself in a sandbox:

- a copy of the port, installed as PortMaster installs it (the script and the game folder side by side in
  roms/ports/; the port folder given is never written to),
- a control folder ($XDG_DATA_HOME/PortMaster) with the control.txt below, device_info.txt, utils/patcher.txt,
  and xdelta3 / 7zzs pointing at the build machine's own tools,
- commands that need root or a handheld (mount, umount, sudo, taskset) made harmless.

The engine's packer adds what its ports need (a runtime, a recorder standing in for the engine) and reads back what
the recorder noted. This module holds what every engine shares.
"""

import os
import shlex
import shutil
import stat
import subprocess
from pathlib import Path


class StandinError(Exception):
    pass


def write(path, text, executable=False):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)
    if executable:
        path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


def host_tool(*names):
    for n in names:
        p = shutil.which(n)
        if p:
            return p
    return None


def control_txt(roms, width, height, extra=""):
    """The subset of PortMaster's control.txt that launch scripts use (counted over the gmloader and LÖVE ports)."""
    directory = str(roms).lstrip("/")
    return f"""# PM2A stand-in for PortMaster's control.txt (pm2a/common/standin.py)
directory={shlex.quote(directory)}
ESUDO=""
ESUDOKILL="-1"
CFW_NAME="PM2A"
CFWNAME="PM2A"
OS_NAME="PM2A"
DEVICE_NAME="PM2A"
DEVICE_ARCH="aarch64"
DEVICE_CPU="unknown"
DEVICE_RAM=8
DISPLAY_WIDTH={width}
DISPLAY_HEIGHT={height}
DISPLAY_ORIENTATION=0
ASPECT_X={width}
ASPECT_Y={height}
ANALOG_STICKS=2
ANALOGSTICKS=2
LOWRES="N"
GPTOKEYB="true"
GPTOKEYB2="true"
SDL_GAMECONTROLLERCONFIG_FILE="/dev/null"
sdl_controllerconfig=""
export ESUDO CFW_NAME DEVICE_ARCH DISPLAY_WIDTH DISPLAY_HEIGHT controlfolder directory
get_controls() {{ :; }}
pm_message() {{ echo "[pm_message] $*"; }}
pm_show_error() {{ echo "[pm_show_error] $*" >&2; }}
pm_platform_helper() {{ :; }}
pm_plateform_helper() {{ :; }}
pm_helper() {{ :; }}
pm_gptokeyb_finish() {{ :; }}
pm_finish() {{ :; }}
{extra}"""


PATCHER_TXT = """# PM2A stand-in for PortMaster's utils/patcher.txt: run the patch script, without PortMaster's progress screen.
echo "pm2a: patch step $PATCHER_FILE for $PATCHER_GAME"
bash "$PATCHER_FILE"
echo "pm2a: patch step exited with $?"
"""

# 7-Zip under the names ports call it (PortMaster's 7zzs, and the 7za some ports ship in their own bin/).
SEVEN_ZIP = ("7zzs", "7zz", "7z", "7za")


class Sandbox:
    """The folders of one stand-in run: <root>/roms/ports (the port), <root>/home (HOME, the control folder),
    <root>/bin (shims, first on PATH)."""

    def __init__(self, root):
        self.root = Path(root).resolve()
        self.roms = self.root / "roms"
        self.ports = self.roms / "ports"
        self.home = self.root / "home"
        self.control = self.home / ".local/share/PortMaster"
        self.bin = self.root / "bin"
        self.log = self.root / "launch.log"
        self.env = {}

    def install(self, port, display=(1920, 1080), control_extra=""):
        """Copy the port in and write the control folder."""
        if self.root.exists() and any(self.root.iterdir()):
            raise StandinError(f"{self.root} is not empty")
        if not port.script:
            raise StandinError(f"{port.folder}: port.json names no launch script")
        self.ports.mkdir(parents=True)
        for item in port.info.get("items", []):
            src = port.folder / item
            if src.is_dir():
                shutil.copytree(src, self.ports / item, symlinks=True)
            elif src.is_file():
                shutil.copy2(src, self.ports / item)
        write(self.control / "control.txt", control_txt(self.roms, *display, extra=control_extra))
        write(self.control / "device_info.txt", "# PM2A: no device information\n")
        write(self.control / "utils/patcher.txt", PATCHER_TXT)
        for name, tools in (("xdelta3", ("xdelta3",)), ("7zzs", SEVEN_ZIP), ("7zzs.aarch64", SEVEN_ZIP)):
            host = host_tool(*tools)
            if host:
                (self.control / name).symlink_to(host)
        (self.control / "libs").mkdir(parents=True, exist_ok=True)
        for runtime in port.attr.get("runtime") or []:
            # Scripts check that the runtime file exists before they mount it; mount is a no-op here.
            (self.control / "libs" / runtime).write_bytes(b"")
        for name in ("mount", "umount", "sudo", "taskset"):
            write(self.bin / name, "#!/bin/sh\n" + ('exec "$@"\n' if name == "sudo" else "exit 0\n"), executable=True)
        self.script = self.ports / port.script.name

    def replace_tools(self, names, host_names):
        """Put the build machine's tool (the first of `host_names` found) in place of every file called one of
        `names` in the port copy (aarch64 programs a port ships for its own patch steps)."""
        host = host_tool(*host_names)
        for f in sorted(self.ports.rglob("*")):
            if f.name in names and (f.is_file() or f.is_symlink()):
                f.unlink()
                if host:
                    f.symlink_to(host)

    def run(self, timeout=3600):
        env = {
            "PATH": f"{self.bin}:{os.environ.get('PATH', '/usr/bin:/bin')}",
            "HOME": str(self.home),
            "XDG_DATA_HOME": str(self.home / ".local/share"),
            "LANG": "C.UTF-8",
            "TERM": "dumb",
        }
        env.update(self.env)
        with open(self.log, "w") as out:
            try:
                subprocess.run(["bash", str(self.script)], cwd=self.ports, env=env, stdin=subprocess.DEVNULL,
                               stdout=out, stderr=subprocess.STDOUT, timeout=timeout)
            except subprocess.TimeoutExpired:
                raise StandinError(f"the launch script ran over {timeout} s; see {self.log}")
