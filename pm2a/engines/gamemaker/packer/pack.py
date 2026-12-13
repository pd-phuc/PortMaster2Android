# SPDX-License-Identifier: GPL-3.0-or-later
"""Turn a PortMaster GameMaker port (one that runs with gmloader) into an Android project, and optionally build it.

    python3 -m pm2a.engines.gamemaker.packer.pack <port folder> <work dir>/<port> [--build]

<port folder> is the port as PortMaster ships it: ports/<name>/ with port.json, the launch script and the game folder
holding gmloader.json. The game's files must be in place (a Ready-to-Run port has them; otherwise copy yours in, and
run the port's patch step first where it has one, see pm2a-docs/engines/gamemaker.md).

What it does: it reads gmloader.json for the runner archive (apk_path, usually <name>.port), takes the runner's
libraries (lib/arm64-v8a/*.so) and the game's files (assets/...) out of it, copies the app shell
(pm2a/engines/gamemaker/android) to the output folder, puts the libraries in app/src/main/jniLibs/arm64-v8a and the
files in app/src/main/assets, turns the port's .gptk into assets/pm2a/controls.json, and writes app/pm2a.properties
(application id, label, the extensions to store uncompressed). With --build it then runs Gradle (assembleDebug).

The output folder holds game data: keep it outside the repository, and never commit or share it (AGENTS.md).
"""

import argparse
import json
import re
import shutil
import struct
import subprocess
import sys
import zipfile
from pathlib import Path

from pm2a.common import gptk
from pm2a.common.portinfo import read_port
from pm2a.engines.gamemaker.packer import prepare as prep

SHELL_DIR = Path(__file__).resolve().parent.parent / "android"
ABI = "arm64-v8a"

# Libraries gmloader needs on Linux (bionic's libm and compiler-rt, loaded by its ELF loader) that Android provides
# itself: never packed.
LINUX_ONLY_LIBS = {"libm.so", "libcompiler_rt.so"}
# Libraries every Android device has (NDK stable APIs, plus libstdc++.so, which old runners link).
SYSTEM_LIBS = {
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libz.so", "libandroid.so", "libjnigraphics.so", "libEGL.so",
    "libGLESv1_CM.so", "libGLESv2.so", "libGLESv3.so", "libOpenSLES.so", "libOpenMAXAL.so", "libvulkan.so",
    "libmediandk.so", "libaaudio.so", "libnativewindow.so", "libcamera2ndk.so", "libbinder_ndk.so", "libsync.so",
    "libstdc++.so", "libicu.so", "libamidi.so",
}
# gmloader.json settings. The app shell applies these (assets/pm2a/port.json carries them to it):
GMLOADER_APPLIED = {"save_dir", "apk_path", "force_platform", "disable_controller", "disable_joystick", "disable_depth",
                    "disable_extensions"}
# These only matter to gmloader on Linux: a mouse cursor over the game, and its PNG texture loader.
GMLOADER_LINUX_ONLY = {"show_cursor", "disable_texhack"}
# Rumble is not done yet in the app shell.
GMLOADER_NOT_YET = {"disable_rumble", "rumble_scale"}
# gmloader.json force_platform -> os_type, as gmloader-next's libyoyo.h has them. The app shell forces it (os_type.cpp).
OS_TYPES = {
    "os_unknown": -1, "os_windows": 0, "os_macosx": 1, "os_ios": 3, "os_android": 4, "os_linux": 6, "os_psvita": 12,
    "os_ps4": 14, "os_xboxone": 15, "os_tvos": 20, "os_switch": 21,
}


class PackError(Exception):
    pass


def elf_needed(data):
    """DT_NEEDED names of a 64-bit little-endian ELF shared library, or None if it is not one."""
    if data[:4] != b"\x7fELF" or data[4] != 2 or data[5] != 1:
        return None
    e_shoff, = struct.unpack_from("<Q", data, 0x28)
    e_shentsize, e_shnum = struct.unpack_from("<HH", data, 0x3A)
    sections = [struct.unpack_from("<IIQQQQIIQQ", data, e_shoff + i * e_shentsize) for i in range(e_shnum)]
    needed = []
    for sh in sections:
        if sh[1] != 6:  # SHT_DYNAMIC
            continue
        strtab = sections[sh[6]]  # sh_link: the string table
        for off in range(sh[4], sh[4] + sh[5], 16):
            tag, val = struct.unpack_from("<qQ", data, off)
            if tag == 0:
                break
            if tag == 1:  # DT_NEEDED
                start = strtab[4] + val
                needed.append(data[start:data.index(b"\0", start)].decode())
    return needed


def find_game_dir(port):
    """The folder holding gmloader.json: ports/<name>/<gamedir>/, as the launch script cd's into it."""
    found = sorted(port.folder.glob("*/gmloader.json")) + sorted(port.folder.glob("gmloader.json"))
    if not found:
        raise PackError(f"{port.folder}: no gmloader.json, so not a gmloader (GameMaker) port")
    return found[0].parent


def find_gptk(port, game_dir):
    """The .gptk the launch script hands gptokeyb (-c "<name>.gptk"), else the only one in the game folder."""
    m = re.search(r'\$GPTOKEYB\b[^\n]*?-c\s+"?([^"\s]+\.gptk)"?', port.script_text())
    if m:
        name = Path(m.group(1).replace("$GAMEDIR/", "").replace("${GAMEDIR}/", ""))
        if (game_dir / name).is_file():
            return game_dir / name
    found = sorted(game_dir.glob("*.gptk"))
    return found[0] if len(found) == 1 else None


class Plan:
    """What goes into the Android project: {path in the APK: (source, bytes or a file)} plus the notes to print."""

    def __init__(self):
        self.libs = {}      # name -> bytes
        self.assets = {}    # path under assets/ -> bytes or Path
        self.notes = []


def plan_port(port, game_dir, config_path=None):
    plan = Plan()
    config_path = Path(config_path) if config_path else game_dir / "gmloader.json"
    config = json.loads(config_path.read_text(encoding="utf-8"))
    archive = game_dir / config.get("apk_path", "")
    if not config.get("apk_path") or not archive.is_file():
        raise PackError(f"{config_path}: apk_path {config.get('apk_path')!r} is not a file here")

    for key, value in sorted(config.items()):
        if key in GMLOADER_NOT_YET and value not in (True, 0, 0.0):
            plan.notes.append(f"gmloader.json sets {key} = {value!r}; the app shell has no rumble yet")
        elif key not in GMLOADER_APPLIED | GMLOADER_LINUX_ONLY | GMLOADER_NOT_YET:
            plan.notes.append(f"gmloader.json sets {key} = {value!r}, which the packer does not know")

    with zipfile.ZipFile(archive) as z:
        for info in z.infolist():
            if info.is_dir():
                continue
            if info.filename.startswith(f"lib/{ABI}/"):
                plan.libs[Path(info.filename).name] = z.read(info)
            elif info.filename.startswith("assets/"):
                plan.assets[info.filename[len("assets/"):]] = z.read(info)

    # Libraries the port ships beside the archive (newer ports keep libc++_shared.so there).
    for lib in sorted((game_dir / "lib" / ABI).glob("*.so")):
        if lib.name not in LINUX_ONLY_LIBS and lib.name not in plan.libs:
            plan.libs[lib.name] = lib.read_bytes()
    if "libyoyo.so" not in plan.libs:
        raise PackError(f"{archive}: no lib/{ABI}/libyoyo.so (the GameMaker runner)")

    # Game files not yet zipped into the archive (before the port's first run, its patch step zips assets/ in).
    loose = game_dir / "assets"
    if loose.is_dir():
        for f in sorted(p for p in loose.rglob("*") if p.is_file()):
            rel = f.relative_to(loose).as_posix()
            plan.assets.setdefault(rel, f)
    if "game.droid" not in plan.assets:
        if "data.win" in plan.assets:
            plan.assets["game.droid"] = plan.assets.pop("data.win")
            plan.notes.append("used assets/data.win as game.droid; the port's patch step (if any) was not run")
        else:
            raise PackError(f"{port.folder}: no game.droid or data.win, neither in {archive.name} nor in assets/: "
                            "copy the game's files in first (pm2a-docs/engines/gamemaker.md)")

    needed = elf_needed(plan.libs["libyoyo.so"])
    if needed is None:
        plan.notes.append("libyoyo.so is not a 64-bit ELF library; its dependencies were not checked")
    else:
        missing = [n for n in needed if n not in SYSTEM_LIBS and n not in plan.libs]
        if missing:
            raise PackError(f"libyoyo.so needs {', '.join(missing)}, which neither Android nor the port provides")

    gptk_file = find_gptk(port, game_dir)
    if gptk_file:
        mapping = gptk.parse(gptk_file.read_text(errors="replace"))
        plan.assets["pm2a/controls.json"] = (json.dumps(mapping.as_json(), indent=2) + "\n").encode()
        for n, text, why in mapping.skipped:
            plan.notes.append(f"{gptk_file.name}:{n}: {text!r} not carried over: {why}")
    else:
        plan.notes.append("no .gptk found: the device's buttons reach the runner as they are")
    # gmloader's default is os_android, which is also what the runner says on its own: then nothing is forced.
    platform = str(config.get("force_platform", "os_android")).lower()
    if platform not in OS_TYPES:
        plan.notes.append(f"gmloader.json force_platform {platform!r} is unknown; os_type left as os_android")
    os_type = OS_TYPES.get(platform)
    if os_type == OS_TYPES["os_android"]:
        os_type = None
    plan.assets["pm2a/port.json"] = (json.dumps({"title": port.title, "slug": port.slug, "os_type": os_type,
                                                 "gmloader": config}, indent=2) + "\n").encode()
    return plan


def application_id(slug):
    part = re.sub(r"[^a-z0-9_]", "_", slug.lower())
    if not part or not part[0].isalpha():
        part = "p" + part
    return f"dev.pm2a.gm.{part}"


def write_project(port, plan, out):
    out = Path(out)
    if out.exists() and any(out.iterdir()):
        raise PackError(f"{out} is not empty; give a new folder (or delete it first)")
    shutil.copytree(SHELL_DIR, out, ignore=shutil.ignore_patterns("build", ".gradle", ".cxx", "local.properties",
                                                                  "pm2a.properties", "jniLibs", "test"),
                    dirs_exist_ok=True)
    libs = out / "app/src/main/jniLibs" / ABI
    libs.mkdir(parents=True)
    for name, data in sorted(plan.libs.items()):
        (libs / name).write_bytes(data)
    assets = out / "app/src/main/assets"
    for rel, src in sorted(plan.assets.items()):
        dest = assets / rel
        dest.parent.mkdir(parents=True, exist_ok=True)
        if isinstance(src, Path):
            shutil.copyfile(src, dest)
        else:
            dest.write_bytes(src)
    extensions = sorted({Path(r).suffix.lstrip(".").lower() for r in plan.assets if Path(r).suffix} | {"droid"})
    props = {
        "applicationId": application_id(port.slug),
        "appLabel": port.title,
        "versionCode": "1",
        "versionName": "1.0",
        "noCompress": ",".join(extensions),
    }
    with open(out / "app/pm2a.properties", "w", encoding="utf-8") as f:
        f.write("# Written by pm2a/engines/gamemaker/packer/pack.py\n")
        for k, v in props.items():
            f.write(f"{k}={v.replace(chr(92), chr(92) * 2)}\n")
    return props


def build(out, gradle):
    cmd = [gradle, "-p", str(out), "assembleDebug"]
    print("running:", " ".join(cmd))
    subprocess.run(cmd, check=True)
    apk = Path(out) / "app/build/outputs/apk/debug/app-debug.apk"
    print("APK:", apk)
    return apk


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("port", help="the port folder (ports/<name>/, with port.json)")
    ap.add_argument("out", help="a new, empty folder outside the repository for the Android project")
    ap.add_argument("--build", action="store_true", help="also build a debug APK with Gradle")
    ap.add_argument("--gradle", default="gradle", help="the Gradle command (default: gradle)")
    ap.add_argument("--prepare", action="store_true",
                    help="first run the port's launch script in a stand-in PortMaster (its patch step), see prepare.py")
    ap.add_argument("--gmtoolkit", help="PortMaster's gmtoolkit.aarch64.squashfs (or it unpacked), for --prepare")
    ap.add_argument("--display", default="1920x1080", help="the screen size the patch step is told (default 1920x1080)")
    args = ap.parse_args(argv)
    try:
        port = read_port(args.port)
        config_path = None
        if args.prepare:
            width, height = (int(v) for v in args.display.lower().split("x"))
            out = Path(args.out)
            if out.exists() and any(out.iterdir()):
                raise PackError(f"{out} is not empty; give a new folder (or delete it first)")
            done = prep.prepare(port, out.parent / (out.name + ".prepare"), args.gmtoolkit, (width, height))
            print(f"patch step done (log: {done.log})")
            game_dir, config_path = done.game_dir, done.gmloader_json
        else:
            game_dir = find_game_dir(port)
        plan = plan_port(port, game_dir, config_path)
        props = write_project(port, plan, args.out)
    except (PackError, prep.PrepareError, OSError, ValueError, zipfile.BadZipFile,
            subprocess.CalledProcessError) as e:
        print(f"pack: {e}", file=sys.stderr)
        return 1
    print(f"{port.title}: {props['applicationId']}, {len(plan.libs)} libraries ({', '.join(sorted(plan.libs))}), "
          f"{len(plan.assets)} files")
    for note in plan.notes:
        print("note:", note)
    if args.build:
        build(args.out, args.gradle)
    return 0


if __name__ == "__main__":
    sys.exit(main())
