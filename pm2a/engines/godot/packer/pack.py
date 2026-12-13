# SPDX-License-Identifier: GPL-3.0-or-later
"""Turn a PortMaster Godot port into an Android project on the official Godot Android library, and optionally build it.

    python3 -m pm2a.engines.godot.packer.pack <port folder> <work dir>/<port> [--prepare] [--build]

<port folder> is the port as PortMaster ships it: ports/<name>/ with port.json, the launch script and the game folder.
The game's pack must be in place (a Ready-to-Run port has it; otherwise copy yours in). With --prepare the port's launch
script is run first in a stand-in PortMaster (prepare.py), so a port that patches or renames the player's pack on first
run gets it as it would on a handheld, and the pack is the one the script starts Godot with. Without it, the pack is
found from the script's --main-pack argument, or given with --pck.

What it does: it finds the Godot version the port runs on (its runtime, frt_<v> or godot_<v>; --godot overrides),
fetches that version's official Android library (godot-lib .aar, from Godot's GitHub releases, cached), copies the app
shell (pm2a/engines/godot/android, with the shared input library) to the output folder, unpacks the pack's files into
app/src/main/assets (as Godot's own Android export lays them out), writes the engine's command line (assets/_cl_), turns
the port's .gptk into assets/pm2a/controls.json and writes app/pm2a.properties. With --build it then runs Gradle.

The output folder holds game data: keep it outside the repository, and never commit or share it (AGENTS.md).
"""

import argparse
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import urllib.request
from pathlib import Path

from pm2a.common import appshell, gptk
from pm2a.common.portinfo import read_port
from pm2a.engines.godot.packer import pck, prepare as prep, versions

SHELL_DIR = Path(__file__).resolve().parent.parent / "android"
REPO_ROOT = Path(__file__).resolve().parents[4]
RUNTIMES_JSON = REPO_ROOT / "runtimes" / "runtimes.json"
DEFAULT_CACHE = Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache")) / "pm2a" / "godot"
PACK_SUFFIXES = (".pck", ".zip")

# Options from the launch script that mean the same on Android. Everything else ($GODOT_OPTS: window size, full
# screen; --audio-driver ALSA; Linux-only drivers) is left out.
KEPT_OPTIONS = {"--video-driver", "--rendering-driver", "--rendering-method"}
# Linux driver names -> Android ones.
DRIVERS = {"opengl3_es": "opengl3", "opengl3": "opengl3", "vulkan": "vulkan", "GLES2": "GLES2", "GLES3": "GLES3"}


class PackError(Exception):
    pass


class Plan:
    def __init__(self):
        self.godot = None          # versions.Godot
        self.pack = None           # pck.Pack, or a folder (a project unpacked)
        self.args = []             # the engine's command line
        self.controls = None       # gptk.Mapping or None
        self.notes = []


def application_id(slug):
    part = re.sub(r"[^a-z0-9_]", "_", slug.lower())
    if not part or not part[0].isalpha():
        part = "p" + part
    return f"dev.pm2a.godot.{part}"


def find_game_dir(port):
    """The folder the launch script runs the game in: GAMEDIR=/$directory/ports/<dir>, else the port's only folder."""
    m = re.search(r"""^\s*GAMEDIR=["']?/?\$\{?directory\}?/ports/([^"'\s/]+)""", port.script_text(), re.M)
    if m and (port.folder / m.group(1)).is_dir():
        return port.folder / m.group(1)
    dirs = [d for d in sorted(port.folder.iterdir()) if d.is_dir()]
    if len(dirs) == 1:
        return dirs[0]
    raise PackError(f"{port.folder}: cannot tell the game folder from the launch script")


def find_gptk(port, game_dir):
    """The .gptk the launch script hands gptokeyb (-c "<name>.gptk"), else the only one in the game folder."""
    m = re.search(r'\$GPTOKEYB\b[^\n]*?-c\s+"?([^"\s]+\.gptk)"?', port.script_text())
    if m:
        name = Path(m.group(1).replace("$GAMEDIR/", "").replace("${GAMEDIR}/", ""))
        if (game_dir / name).is_file():
            return game_dir / name
    found = sorted(game_dir.glob("*.gptk"))
    return found[0] if len(found) == 1 else None


def _script_values(text):
    """Simple NAME=value assignments in the script (pck_filename="Game.pck"), for reading --main-pack."""
    values = {}
    for m in re.finditer(r"""^\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)=(["']?)([^"'\n$`]*)\2\s*$""", text, re.M):
        values.setdefault(m.group(1), m.group(3))
    return values


def find_pack_static(port, game_dir):
    """The pack the launch script names after --main-pack, read without running the script."""
    text = port.script_text()
    values = _script_values(text)
    values["GAMEDIR"] = str(game_dir)
    candidates = []
    for m in re.finditer(r"""(?:--main-pack|-main_pack)\s+("[^"]+"|'[^']+'|\S+)""", text):
        token = m.group(1).strip("\"'")
        token = re.sub(r"\$\{?([A-Za-z_][A-Za-z0-9_]*)\}?", lambda v: values.get(v.group(1), v.group(0)), token)
        if "$" in token:
            continue
        p = Path(token)
        candidates.append(p if p.is_absolute() else game_dir / p)
    for p in candidates:
        if p.exists():
            return p
    found = sorted(p for p in game_dir.rglob("*") if p.suffix.lower() == ".pck" and p.is_file())
    if len(found) == 1:
        return found[0]
    names = ", ".join(str(c.relative_to(game_dir)) if c.is_relative_to(game_dir) else str(c) for c in candidates)
    if found:
        raise PackError(f"several packs in {game_dir} ({', '.join(p.name for p in found)}); give one with --pck")
    raise PackError(f"no game pack in {game_dir}" + (f" (the script runs {names})" if names else "")
                    + "; copy the game's files in (and run with --prepare if the port patches them), or give --pck")


def engine_args(launch_args, godot):
    """The command line for the engine on Android, from the arguments the launch script ran it with."""
    out = []
    args = list(launch_args or [])
    i = 0
    while i < len(args):
        a = args[i]
        if a == "--" or a == "++":
            out.extend(args[i:])  # the game's own arguments
            break
        if a in KEPT_OPTIONS and i + 1 < len(args):
            value = DRIVERS.get(args[i + 1], args[i + 1])
            out += [a, value]
            if a == "--rendering-driver" and value == "opengl3" and "--rendering-method" not in args:
                out += ["--rendering-method", "gl_compatibility"]
            i += 2
            continue
        i += 1
    # Hide the system bars, as Godot's own export does.
    return ["--use_immersive"] + out


def cl_file(args):
    """assets/_cl_, the command line Godot's Android library reads at start: a count, then length-prefixed UTF-8."""
    data = struct.pack("<I", len(args))
    for a in args:
        b = a.encode("utf-8")
        data += struct.pack("<I", len(b)) + b
    return data


def check_pack(plan):
    """Notes about what may not work on Android, from the pack's file list."""
    paths = plan.pack.paths() if isinstance(plan.pack, pck.Pack) else []
    lower = [p.lower() for p in paths]
    native = [p for p in paths if p.lower().endswith((".gdnlib", ".gdextension", ".gdns"))]
    if native:
        plan.notes.append("the game uses native extensions (GDNative/GDExtension: " + ", ".join(native[:3])
                          + "); their Linux libraries cannot load on Android, so the parts that need them will fail")
    if any(p.endswith((".cs", ".csproj")) for p in lower) or any("/.mono/" in p or p.startswith(".mono/") for p in lower):
        plan.notes.append("the pack holds C# files: a C# (Mono/.NET) game will not run on this shell")
    if plan.godot.major >= 4:
        desktop = {p.rsplit(".", 2)[0] for p in lower if p.endswith((".s3tc.ctex", ".bptc.ctex"))}
        mobile = {p.rsplit(".", 2)[0] for p in lower if p.endswith((".etc2.ctex", ".astc.ctex"))}
        missing = desktop - mobile
        if missing:
            plan.notes.append(f"{len(missing)} textures are imported only for desktop GPUs (S3TC/BPTC, no ETC2/ASTC);"
                              " Godot 4 on Android may show them missing")
    if isinstance(plan.pack, pck.Pack) and plan.pack.version:
        made = plan.pack.version[:2]
        if made != (plan.godot.major, plan.godot.minor):
            plan.notes.append(f"the pack was written by Godot {made[0]}.{made[1]}, the port runs Godot "
                              f"{plan.godot.name}; packing for {plan.godot.name}")
    for p in paths:
        if p in ("_cl_", "THIRD_PARTY_LICENSES.txt") or p.startswith("pm2a/"):
            raise PackError(f"the pack has a file the app shell needs the name of: {p}")


def plan_port(port, game_dir, launch=None, pack_path=None, godot=None):
    plan = Plan()
    runtime = launch.runtime if launch and launch.runtime else versions.runtime_in_script(port.script_text())
    if godot:
        plan.godot = versions.from_string(godot)
    elif runtime:
        plan.godot = versions.from_runtime(runtime)
    else:
        raise PackError(f"{port.folder}: no Godot runtime in the launch script, so not a Godot port (or give --godot)")
    problem = plan.godot.problem()
    if problem:
        raise PackError(problem)
    if pack_path is None:
        pack_path = launch.main_pack() if launch else find_pack_static(port, game_dir)
    pack_path = Path(pack_path)
    if pack_path.is_dir():
        if not (pack_path / "project.godot").is_file() and not (pack_path / "project.binary").is_file():
            raise PackError(f"{pack_path} is a folder without project.godot")
        plan.pack = pack_path
    else:
        try:
            plan.pack = pck.read_pack(pack_path)
        except pck.PackError as e:
            raise PackError(str(e))
    plan.args = engine_args(launch.args if launch else [], plan.godot)
    gptk_path = find_gptk(port, game_dir) if game_dir else None
    if gptk_path:
        plan.controls = gptk.parse(gptk_path.read_text(errors="replace"))
        for n, text, why in plan.controls.skipped:
            plan.notes.append(f"{gptk_path.name}:{n}: {text!r}: {why}")
    check_pack(plan)
    return plan


def fetch_aar(godot, cache, given=None):
    """The godot-lib .aar for this version: `given`, else from the cache, else downloaded into it."""
    if given:
        return Path(given)
    target = Path(cache) / godot.aar_name
    if target.is_file() and target.stat().st_size > 0:
        return target
    target.parent.mkdir(parents=True, exist_ok=True)
    print(f"downloading {godot.aar_url}")
    part = target.with_suffix(".part")
    with urllib.request.urlopen(godot.aar_url) as r, open(part, "wb") as out:
        shutil.copyfileobj(r, out)
    part.rename(target)
    return target


def write_project(port, plan, out, aar):
    out = Path(out)
    if out.exists() and any(out.iterdir()):
        raise PackError(f"{out} is not empty; give a new folder (or delete it first)")
    appshell.copy_shell(SHELL_DIR, out, ignore=("pm2a.properties", "libs", "test"))
    libs = out / "app/libs"
    libs.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(aar, libs / "godot-lib.aar")
    assets = out / "app/src/main/assets"
    assets.mkdir(parents=True, exist_ok=True)
    if isinstance(plan.pack, Path):
        shutil.copytree(plan.pack, assets, dirs_exist_ok=True, ignore=shutil.ignore_patterns(".git"))
    else:
        try:
            plan.pack.extract(assets)
        except pck.PackError as e:
            raise PackError(str(e))
    (assets / "_cl_").write_bytes(cl_file(plan.args))
    (assets / "pm2a").mkdir(exist_ok=True)
    if plan.controls is not None:
        (assets / "pm2a/controls.json").write_text(json.dumps(plan.controls.as_json(), indent=1) + "\n")
    (assets / "pm2a/port.json").write_text(json.dumps({
        "title": port.title,
        "godot": plan.godot.name,
        "runtime": plan.godot.runtime,
        "args": plan.args,
    }, indent=1) + "\n")
    props = {
        "applicationId": application_id(port.slug),
        "appLabel": port.title,
        "versionCode": "1",
        "versionName": "1.0",
        "godotVersion": plan.godot.name,
        "godotFamily": plan.godot.family,
    }
    with open(out / "app/pm2a.properties", "w", encoding="utf-8") as f:
        f.write("# Written by pm2a/engines/godot/packer/pack.py\n")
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
    ap.add_argument("--prepare", action="store_true",
                    help="first run the port's launch script in a stand-in PortMaster (its patch step), see prepare.py")
    ap.add_argument("--pck", help="the game's pack (.pck, .zip, or an executable with one), instead of finding it")
    ap.add_argument("--godot", help="the Godot version to pack for (like 3.5.2), instead of the port's runtime")
    ap.add_argument("--aar", help="a godot-lib .aar to use instead of downloading Godot's")
    ap.add_argument("--cache", default=str(DEFAULT_CACHE), help=f"where downloaded .aar files are kept ({DEFAULT_CACHE})")
    ap.add_argument("--display", default="1920x1080", help="the screen size the patch step is told (default 1920x1080)")
    ap.add_argument("--build", action="store_true", help="also build a debug APK with Gradle")
    ap.add_argument("--gradle", default="gradle", help="the Gradle command (default: gradle)")
    args = ap.parse_args(argv)
    try:
        port = read_port(args.port)
        out = Path(args.out)
        if out.exists() and any(out.iterdir()):
            raise PackError(f"{out} is not empty; give a new folder (or delete it first)")
        launch = None
        if args.prepare:
            width, height = (int(v) for v in args.display.lower().split("x"))
            launch = prep.prepare(port, out.parent / (out.name + ".prepare"), RUNTIMES_JSON, (width, height))
            print(f"patch step done (log: {launch.log}); the script runs {launch.runtime} {' '.join(launch.args)}")
            game_dir = launch.cwd
        else:
            game_dir = find_game_dir(port)
        plan = plan_port(port, game_dir, launch, args.pck, args.godot)
        aar = fetch_aar(plan.godot, args.cache, args.aar)
        props = write_project(port, plan, out, aar)
    except (PackError, prep.PrepareError, versions.VersionError, OSError, ValueError,
            subprocess.CalledProcessError) as e:
        print(f"pack: {e}", file=sys.stderr)
        return 1
    count = len(plan.pack.paths()) if isinstance(plan.pack, pck.Pack) else "a folder of"
    print(f"{port.title}: {props['applicationId']}, Godot {plan.godot.name} ({plan.godot.family}), {count} files, "
          f"command line: {' '.join(plan.args)}")
    for note in plan.notes:
        print("note:", note)
    if args.build:
        build(out, args.gradle)
    return 0


if __name__ == "__main__":
    sys.exit(main())
