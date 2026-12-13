# SPDX-License-Identifier: GPL-3.0-or-later
"""Run a LÖVE port's launch script on the build machine, to learn exactly what it starts LÖVE with.

LÖVE launch scripts name the game in many ways ($LOVE_RUN "$GAMEDIR/gamedata/game.love", ./love "snowman stack.love",
./bin/love "$launch_file" with no extension, a folder holding main.lua), and some change the game first: unzip a Lua
file, sed it, zip it back (Absolute Reflex), swap main.lua (Snowman Stack). Instead of guessing, the script runs in the
stand-in PortMaster (pm2a/common/standin.py), with:

- every runtimes/<name>/love.txt the script sources written here, with $LOVE_RUN and $LOVE_BINARY pointing at a
  recorder,
- every LÖVE binary the port ships itself (love, love.aarch64, bin/love, ...) replaced by the same recorder,
- $GPTOKEYB / $GPTOKEYB2 replaced by a recorder too, which notes the -c controls file,
- 7-Zip programs the port ships (bin/7za) replaced by the build machine's 7-Zip.

When the script starts LÖVE, the recorder notes the folder it was started in, its arguments and the environment, and
exits. The packer packs that game (the last one started: a few scripts run a LÖVE setup tool of their own first), and
the variables the script exported for it.
"""

import re
import shlex
import time
from pathlib import Path

from pm2a.common.standin import SEVEN_ZIP, Sandbox, StandinError, write

# Names of the LÖVE program in the ports (bundled with the port, or in PortMaster's love runtime).
LOVE_NAMES = ("love", "love.aarch64", "love.armhf", "love.x86_64", "love2d", "love-11.5", "love-11.4")

RECORDER = """#!/bin/sh
# PM2A: stands in for {what}. Notes the folder and the arguments it was started with, then exits.
# One file per start (gptokeyb runs in the background, beside LÖVE), named so that they sort in start order.
out="$PM2A_RECORD/$(date +%s%N)-$$.{what}"
{{
  echo "cwd=$PWD"
  for a in "$@"; do printf 'arg=%s\\n' "$a"; done
}} > "$out.tmp" && env -0 > "$out.env" && mv "$out.tmp" "$out"
exit 0
"""

LOVE_TXT = """# PM2A stand-in for PortMaster's runtimes/{name}/love.txt (pm2a/engines/love/packer/prepare.py)
export LOVE_VERSION={version}
export RUNTIME_DIR="$controlfolder/runtimes/{name}"
export LOVE_GPTK="love.$DEVICE_ARCH"
export LOVE_BINARY={recorder}
export LOVE_RUN={recorder}
"""


# Environment variables of PortMaster, of Linux or of the stand-in itself, which mean nothing to the game on Android.
# What else the script exports when it starts LÖVE is the port's own (Balatro's BALATRO_PM_*): the app sets it.
ENV_IGNORED = {
    "PATH", "HOME", "PWD", "OLDPWD", "SHLVL", "_", "LANG", "LC_ALL", "TERM", "USER", "SHELL", "HOSTNAME",
    "LD_LIBRARY_PATH", "LD_PRELOAD", "TMPDIR", "controlfolder", "directory", "ESUDO", "CFW_NAME", "DEVICE_ARCH",
    "DISPLAY_WIDTH", "DISPLAY_HEIGHT", "GAMEDIR", "CONFDIR", "SDL_GAMECONTROLLERCONFIG", "SDL_GAMECONTROLLERCONFIG_FILE",
    "RUNTIME_DIR", "PM2A_RECORD", "PATCHER_FILE", "PATCHER_GAME", "PATCHER_TIME", "DISPLAY", "SDL_VIDEODRIVER",
}
ENV_IGNORED_PREFIXES = ("XDG_", "LOVE_", "PM_", "PM2A_", "DOTNET_", "GPTOKEYB", "MESA_", "LIBGL_", "SDL_VIDEO_",
                        "SDL_AUDIO", "BASH_", "LESS", "LS_")


def game_env(env):
    """The variables the script exported for the game itself (env: {name: value} at LÖVE's start)."""
    return {k: v for k, v in sorted(env.items())
            if k not in ENV_IGNORED and not k.startswith(ENV_IGNORED_PREFIXES)}


class Prepared:
    def __init__(self, cwd, args, controls, runtime, log, env=None):
        self.cwd = Path(cwd)          # the folder LÖVE was started in
        self.args = args              # LÖVE's arguments, options included
        self.controls = controls      # the gptokeyb -c file (a Path), or None
        self.runtime = runtime        # the runtime folder the script sourced (love_11.5), or None
        self.log = Path(log)
        self.env = env or {}           # what the script exported for the game (game_env)

    def _game_index(self):
        # LÖVE's own options (--fused, --console) come before the game; everything after it is the game's.
        for i, a in enumerate(self.args):
            if not a.startswith("--"):
                return i
        return None

    @property
    def game(self):
        """The game LÖVE was given: the first argument that is not an option, as a path."""
        i = self._game_index()
        if i is None:
            return None
        p = Path(self.args[i])
        return p if p.is_absolute() else self.cwd / p

    @property
    def game_args(self):
        """What follows the game on LÖVE's command line (the game reads them from arg)."""
        i = self._game_index()
        return [] if i is None else self.args[i + 1:]


def runtimes_sourced(script_text):
    """The runtimes/<name>/love.txt files a launch script sources: [name, ...]."""
    names = re.findall(r'runtimes/"?([A-Za-z0-9_.\-]+)"?/love\.txt', script_text)
    return sorted(set(names))


def prepare(port, sandbox, display=(1920, 1080), timeout=1800):
    box = Sandbox(sandbox)
    record = box.root / "record"
    love_rec = box.bin / "pm2a-love"
    gptk_rec = box.bin / "pm2a-gptokeyb"
    extra = f"GPTOKEYB={shlex.quote(str(gptk_rec))}\nGPTOKEYB2={shlex.quote(str(gptk_rec))}\n"
    box.install(port, display, control_extra=extra)
    write(love_rec, RECORDER.format(what="love"), executable=True)
    write(gptk_rec, RECORDER.format(what="gptokeyb"), executable=True)
    runtimes = runtimes_sourced(port.script_text())
    for name in runtimes:
        version = name.split("_", 1)[1] if "_" in name else ""
        write(box.control / "runtimes" / name / "love.txt",
              LOVE_TXT.format(name=name, version=shlex.quote(version), recorder=shlex.quote(str(love_rec))))
    for f in sorted(box.ports.rglob("*")):
        if f.name in LOVE_NAMES and (f.is_file() or f.is_symlink()):
            f.unlink()
            write(f, RECORDER.format(what="love"), executable=True)
    box.replace_tools(("7za", "7zz", "7zzs", "7za.aarch64", "7zzs.aarch64"), SEVEN_ZIP)
    record.mkdir()
    box.env["PM2A_RECORD"] = str(record)
    box.run(timeout)
    # gptokeyb is started in the background (&): give its recorder a moment if the script has ended first.
    if "GPTOKEYB" in port.script_text():
        for _ in range(20):
            if any(record.glob("*.gptokeyb")):
                break
            time.sleep(0.05)

    starts = []
    for f in sorted(record.iterdir()):
        if f.suffix not in (".love", ".gptokeyb"):
            continue
        current = {"start": f.suffix[1:], "args": [], "cwd": "", "env": {}}
        for line in f.read_text().splitlines():
            k, _, v = line.partition("=")
            if k == "cwd":
                current["cwd"] = v
            elif k == "arg":
                current["args"].append(v)
        envfile = f.with_name(f.name + ".env")
        if envfile.is_file():
            for item in envfile.read_bytes().split(b"\0"):
                k, eq, v = item.decode("utf-8", "replace").partition("=")
                if eq:
                    current["env"][k] = v
        starts.append(current)
    # The last start: scripts that run a setup tool first (a LÖVE program of their own) start the game after it.
    loves = [s for s in starts if s["start"] == "love"]
    love = loves[-1] if loves else None
    if not love:
        raise StandinError(f"the launch script never started LÖVE; see {box.log}")
    controls = None
    for s in starts:
        if s["start"] != "gptokeyb":
            continue
        args = s["args"]
        for i, a in enumerate(args[:-1]):
            if a == "-c":
                p = Path(args[i + 1])
                controls = p if p.is_absolute() else Path(s["cwd"]) / p
        if controls:
            break
    return Prepared(love["cwd"], love["args"], controls, runtimes[0] if runtimes else None, box.log,
                    game_env(love["env"]))
