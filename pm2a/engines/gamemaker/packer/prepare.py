# SPDX-License-Identifier: GPL-3.0-or-later
"""Run a port's own first-launch steps on the build machine, as PortMaster would on the handheld.

Many GameMaker ports do not ship a ready game: their launch script, on first run, calls a patch step
(tools/patchscript, through PortMaster's utils/patcher.txt) that applies an xdelta patch to data.win, runs
UndertaleModTool scripts (resolution, fixes), re-encodes audio with gmKtool, renames data.win to game.droid and zips
assets/ into the runner archive. Those steps are free-form bash, different in each port, so instead of re-implementing
them this module runs the launch script itself in a stand-in PortMaster:

- a copy of the port in a sandbox folder (the port folder given is never written to),
- a control folder ($XDG_DATA_HOME/PortMaster) with control.txt, device_info.txt and utils/patcher.txt written here,
  and xdelta3 / 7zzs pointing at the build machine's own tools,
- the GMToolkit runtime unpacked from PortMaster's runtimes (gmtoolkit.aarch64.squashfs) with its aarch64 tools
  (oggenc, oggdec, the UndertaleModCli launcher) replaced by the build machine's, and the build machine's dotnet where
  ports mount the dotnet runtime; mount and umount do nothing,
- gmloader replaced by a recorder: when the script launches the game, the recorder notes the folder and the
  gmloader.json it was given and exits, so the packer packs exactly what the port would have run.

Needs a Linux build machine with bash, python3, zip, xdelta3, and for the ports that use them dotnet 8 (UndertaleModTool)
and oggenc/oggdec (vorbis-tools), 7z. A missing tool fails that port's step, with the port's own log.
"""

import os
import shlex
import shutil
import stat
import subprocess
from pathlib import Path

GMLOADER_NAMES = ("gmloadernext.aarch64", "gmlnext.aarch64", "gmloader", "gmloader.aarch64")


class PrepareError(Exception):
    pass


class Prepared:
    def __init__(self, game_dir, gmloader_json, log):
        self.game_dir = Path(game_dir)          # the folder the script launched gmloader from
        self.gmloader_json = Path(gmloader_json)
        self.log = Path(log)


def _write(path, text, executable=False):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)
    if executable:
        path.chmod(path.stat().st_mode | stat.S_IXUSR | stat.S_IXGRP | stat.S_IXOTH)


def _host_tool(*names):
    for n in names:
        p = shutil.which(n)
        if p:
            return p
    return None


def control_txt(roms, width, height):
    # The subset of PortMaster's control.txt that GameMaker launch scripts use (counted over the 578 gmloader ports).
    directory = str(roms).lstrip("/")
    return f"""# PM2A stand-in for PortMaster's control.txt (pm2a/engines/gamemaker/packer/prepare.py)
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
"""


PATCHER_TXT = """# PM2A stand-in for PortMaster's utils/patcher.txt: run the patch script, without PortMaster's progress screen.
echo "pm2a: patch step $PATCHER_FILE for $PATCHER_GAME"
bash "$PATCHER_FILE"
echo "pm2a: patch step exited with $?"
"""

RECORDER = """#!/bin/sh
# PM2A: stands in for gmloader. Notes where and with what the port's launch script started the game, then exits.
{
  echo "cwd=$PWD"
  while [ $# -gt 0 ]; do
    case "$1" in
      -c) echo "config=$2"; shift ;;
      -a) echo "apk=$2"; shift ;;
    esac
    shift
  done
} >> "$PM2A_RECORD"
exit 0
"""


# Texture externalizing (UndertaleModCli dump <in> -e <textures dir> <out>) moves a game's textures out of game.droid
# into ASTC .pvr files that only gmloader's texture loader reads, to save memory on small handhelds. On Android the
# runner keeps its own textures, so the step is answered with the game unchanged (and an empty textures folder).
DOTNET_SHIM = r"""#!/bin/sh
# PM2A: the build machine's dotnet, except for UndertaleModCli's texture externalizing (see prepare.py).
case "$*" in
  *UndertaleModCli.dll\ dump\ *-e\ *)
    shift; shift
    src="$1"; shift
    while [ $# -gt 0 ]; do
      case "$1" in
        -e) mkdir -p "$2"; shift 2 ;;
        *) out="$1"; shift ;;
      esac
    done
    # The real tool leaves its scratch folder behind, and some scripts test for it afterwards.
    [ -n "$TMPDIR" ] && mkdir -p "$TMPDIR"
    echo "pm2a: texture externalizing skipped (textures stay in the game): $src -> $out"
    [ "$src" = "$out" ] || cp "$src" "$out"
    exit 0 ;;
esac
exec @DOTNET@ "$@"
"""


def make_toolkit(source, dest):
    """GMToolkit for the build machine: unpack gmtoolkit.aarch64.squashfs (or copy an unpacked one) and swap its
    aarch64 programs for the build machine's."""
    source = Path(source)
    dest = Path(dest)
    if dest.exists():
        shutil.rmtree(dest)
    if source.is_dir():
        shutil.copytree(source, dest, symlinks=True)
    else:
        if not _host_tool("unsquashfs"):
            raise PrepareError("unsquashfs (squashfs-tools) is needed to unpack the GMToolkit runtime")
        subprocess.run(["unsquashfs", "-q", "-n", "-d", str(dest), str(source)], check=True,
                       stdout=subprocess.DEVNULL)
    for tool in ("oggenc", "oggdec"):
        host = _host_tool(tool)
        target = dest / "gmtools" / tool
        if target.exists() or target.is_symlink():
            target.unlink()
        if host:
            target.symlink_to(host)
    launcher = dest / "utmt-cli" / "UndertaleModCli"
    if launcher.exists():
        launcher.unlink()
        _write(launcher, '#!/bin/sh\nexec dotnet "$(dirname "$0")/UndertaleModCli.dll" "$@"\n', executable=True)
    return dest


def prepare(port, sandbox, toolkit=None, display=(1920, 1080), timeout=3600):
    """Copy the port into `sandbox` and run its launch script there. Returns where gmloader would have started."""
    sandbox = Path(sandbox).resolve()
    if sandbox.exists() and any(sandbox.iterdir()):
        raise PrepareError(f"{sandbox} is not empty")
    if not port.script:
        raise PrepareError(f"{port.folder}: port.json names no launch script")
    roms = sandbox / "roms"
    ports_dir = roms / "ports"
    home = sandbox / "home"
    control = home / ".local/share/PortMaster"
    shims = sandbox / "bin"
    record = sandbox / "gmloader-record.txt"
    log = sandbox / "launch.log"

    # The port, as PortMaster installs it: the script and the game folder side by side in ports/.
    ports_dir.mkdir(parents=True)
    for item in port.info.get("items", []):
        src = port.folder / item
        if src.is_dir():
            shutil.copytree(src, ports_dir / item, symlinks=True)
        elif src.is_file():
            shutil.copy2(src, ports_dir / item)
    # gmloader, under each name ports use, beside every gmloader*.json (present or not: the recorder must be there).
    for folder in sorted({j.parent for j in ports_dir.rglob("gmloader*.json")}):
        for name in GMLOADER_NAMES:
            target = folder / name
            if target.exists() or target.is_symlink():
                target.unlink()
            _write(target, RECORDER, executable=True)

    # The control folder.
    _write(control / "control.txt", control_txt(roms, *display))
    _write(control / "device_info.txt", "# PM2A: no device information\n")
    _write(control / "utils/patcher.txt", PATCHER_TXT)
    for name, tools in (("xdelta3", ("xdelta3",)), ("7zzs", ("7zzs", "7zz", "7z")), ("7zzs.aarch64", ("7zzs", "7zz", "7z"))):
        host = _host_tool(*tools)
        if host:
            (control / name).symlink_to(host)
    (control / "libs").mkdir(parents=True, exist_ok=True)
    for runtime in port.attr.get("runtime") or []:
        # Scripts check that the runtime file exists before they mount it; mount is a no-op here.
        (control / "libs" / runtime).write_bytes(b"")

    # What the runtimes would have mounted.
    if toolkit:
        make_toolkit(toolkit, home / "gmtoolkit")
    dotnet = _host_tool("dotnet")
    if dotnet:
        _write(shims / "dotnet", DOTNET_SHIM.replace("@DOTNET@", shlex.quote(dotnet)), executable=True)
    for mono in ("mono", "dotnet"):
        (home / mono).mkdir(parents=True, exist_ok=True)
        if dotnet:
            (home / mono / "dotnet").symlink_to(shims / "dotnet")

    # Commands that need root or a handheld on PortMaster, made harmless.
    for name in ("mount", "umount", "sudo", "taskset"):
        _write(shims / name, "#!/bin/sh\n" + ('exec "$@"\n' if name == "sudo" else "exit 0\n"), executable=True)

    env = {
        "PATH": f"{shims}:{os.environ.get('PATH', '/usr/bin:/bin')}",
        "HOME": str(home),
        "XDG_DATA_HOME": str(home / ".local/share"),
        "PM2A_RECORD": str(record),
        "LANG": "C.UTF-8",
        "TERM": "dumb",
        "DOTNET_CLI_TELEMETRY_OPTOUT": "1",
        "DOTNET_NOLOGO": "1",
    }
    script = ports_dir / port.script.name
    with open(log, "w") as out:
        try:
            subprocess.run(["bash", str(script)], cwd=ports_dir, env=env, stdin=subprocess.DEVNULL, stdout=out,
                           stderr=subprocess.STDOUT, timeout=timeout)
        except subprocess.TimeoutExpired:
            raise PrepareError(f"the launch script ran over {timeout} s; see {log}")
    if not record.is_file():
        raise PrepareError(f"the launch script never started gmloader; see {log}")
    rec = {}
    for line in record.read_text().splitlines():
        k, _, v = line.partition("=")
        rec.setdefault(k, v)  # the first launch counts
    game_dir = Path(rec["cwd"])
    # Patch scripts that fail keep their log as patcherr.txt (and the launch script starts the game anyway).
    if (game_dir / "patcherr.txt").is_file():
        raise PrepareError(f"the port's patch step failed; see {game_dir / 'patcherr.txt'} and {log}")
    config = rec.get("config", "gmloader.json")
    config_path = Path(config) if os.path.isabs(config) else game_dir / config
    if not config_path.is_file():
        raise PrepareError(f"gmloader was started with {config}, which is not there; see {log}")
    if "apk" in rec:
        raise PrepareError(f"gmloader was started with -a {rec['apk']} (an apk_path override), not handled yet")
    return Prepared(game_dir, config_path, log)
