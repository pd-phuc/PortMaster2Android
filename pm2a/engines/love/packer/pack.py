# SPDX-License-Identifier: GPL-3.0-or-later
"""Turn a PortMaster LÖVE port into an Android project, and optionally build it.

    python3 -m pm2a.engines.love.packer.pack <port folder> <work dir>/<port> [--love-android <dir>] [--build]

<port folder> is the port as PortMaster ships it: ports/<name>/ with port.json, the launch script and the game folder.
The game's files must be in place (a Ready-to-Run port has them; otherwise copy yours in as the port's README says).

What it does: it runs the port's launch script in a stand-in PortMaster (prepare.py), which records the game the script
starts LÖVE with, after any first-run patching the script does (--no-prepare looks for the game instead). It packs that
game as assets/game.love (a folder is zipped), checks which LÖVE version it needs, turns the port's gptokeyb controls
file into assets/pm2a/controls.json, copies the app shell (pm2a/engines/love/android) to the output folder and writes
app/pm2a.properties (application id, label) and pm2a-love.properties (where love-android's sources are). With --build
it then runs Gradle (assembleDebug).

The output folder holds game data: keep it outside the repository, and never commit or share it (AGENTS.md).
"""

import argparse
import io
import json
import re
import subprocess
import sys
import zipfile
from pathlib import Path

from pm2a.common import appshell, gptk, gptk2
from pm2a.common.portinfo import read_port
from pm2a.common.standin import StandinError
from pm2a.engines.love.packer import prepare as prep

SHELL_DIR = Path(__file__).resolve().parent.parent / "android"
# The LÖVE the app shell is built from (love-android's tag), and the versions whose games it runs. LÖVE keeps
# compatibility within a major version: an 11.0 .. 11.5 game runs on 11.5.
SHELL_LOVE = "11.5"
LOVE_ANDROID_TAG = "11.5a"
SUPPORTED_MAJOR = "11"

_CONF_VERSION = re.compile(r"""\.version\s*=\s*["']([0-9][0-9.]*)["']""")
_RUNTIME = re.compile(r"love_([0-9][0-9.]*[0-9])")
_LIBLOVE = re.compile(r"^liblove-([0-9][0-9.]*[0-9])\.so$")


class PackError(Exception):
    pass


def major(version):
    """LÖVE's major version: "11" for 11.x, "0.10" for 0.10.x (before 11, the minor number was the major one)."""
    parts = version.split(".")
    return ".".join(parts[:2]) if parts[0] == "0" else parts[0]


class Plan:
    def __init__(self):
        self.game = None        # bytes of game.love
        self.assets = {}        # path under assets/ -> bytes
        self.notes = []
        self.love_version = None
        self.version_source = None


def find_game(port):
    """Without running the script: the game folder's only .love, else the only folder holding main.lua."""
    loves = sorted(p for p in port.folder.rglob("*.love") if p.is_file() and "licen" not in str(p).lower())
    if len(loves) == 1:
        return loves[0]
    if len(loves) > 1:
        named = [p for p in loves if f'{p.name}"' in port.script_text() or p.name in port.script_text()]
        if len(named) == 1:
            return named[0]
        raise PackError(f"{port.folder}: several .love files ({', '.join(p.name for p in loves)}); "
                        "run with the launch script (without --no-prepare) to learn which one it starts")
    mains = sorted(p.parent for p in port.folder.rglob("main.lua"))
    if len(mains) == 1:
        return mains[0]
    raise PackError(f"{port.folder}: no .love file and no single folder with main.lua: copy the game's files in "
                    "first (see the port's README)")


def find_controls(port):
    """Without running the script: the file the script hands gptokeyb with -c, else the only .ini or .gptk."""
    text = port.script_text()
    m = re.search(r'\$\{?GPTOKEYB2?\}?\b[^\n]*?-c\s+"?([^"\s]+)"?', text)
    candidates = []
    if m:
        name = re.sub(r"^\$\{?GAMEDIR\}?/", "", m.group(1)).lstrip("./")
        candidates = [p for p in port.folder.rglob(Path(name).name) if p.is_file()]
    if not candidates:
        candidates = sorted(p for ext in ("*.ini", "*.gptk") for p in port.folder.rglob(ext)
                            if p.is_file() and "/conf/" not in p.as_posix())
    return candidates[0] if len(candidates) == 1 else None


def zip_folder(folder):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as z:
        for f in sorted(p for p in Path(folder).rglob("*") if p.is_file()):
            z.write(f, f.relative_to(folder).as_posix())
    return buf.getvalue()


def read_game(path):
    """game.love bytes from a .love (any name: LÖVE takes any zip) or from a folder holding main.lua."""
    path = Path(path)
    if path.is_dir():
        if not (path / "main.lua").is_file():
            raise PackError(f"{path}: LÖVE was started on this folder, but it has no main.lua")
        return zip_folder(path)
    if not path.is_file():
        raise PackError(f"{path}: LÖVE was started on this, but it is not there: copy the game's files in first "
                        "(see the port's README)")
    data = path.read_bytes()
    try:
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            names = set(z.namelist())
    except zipfile.BadZipFile:
        raise PackError(f"{path}: not a zip, so not a .love game")
    if "main.lua" not in names:
        # A fused game (the LÖVE program with the zip appended) also reads as a zip; main.lua is what matters.
        raise PackError(f"{path}: no main.lua at the top of the archive")
    return data


def conf_version(game):
    """t.version from the game's conf.lua, or None."""
    with zipfile.ZipFile(io.BytesIO(game)) as z:
        if "conf.lua" not in z.namelist():
            return None
        text = z.read("conf.lua").decode("utf-8", errors="replace")
    text = re.sub(r"--\[(=*)\[.*?\]\1\]", "", text, flags=re.S)  # block comments
    text = re.sub(r"--[^\n]*", "", text)
    m = _CONF_VERSION.search(text)
    return m.group(1) if m else None


def port_love_version(port, runtime=None):
    """The LÖVE the port runs on: PortMaster's love runtime it sources, or the liblove-<v>.so it ships."""
    m = _RUNTIME.search(runtime or "") or _RUNTIME.search(port.script_text())
    if m:
        return m.group(1), f"runtime love_{m.group(1)}"
    for f in sorted(port.folder.rglob("liblove-*.so")):
        m = _LIBLOVE.match(f.name)
        if m:
            return m.group(1), f"bundled {f.name}"
    return None, None


def plan_port(port, game_path, controls_path=None, runtime=None, game_args=(), any_version=False, env=None):
    plan = Plan()
    plan.game = read_game(game_path)

    wanted = conf_version(plan.game)
    runs_on, runs_on_source = port_love_version(port, runtime)
    if wanted:
        plan.love_version, plan.version_source = wanted, "conf.lua t.version"
    elif runs_on:
        plan.love_version, plan.version_source = runs_on, runs_on_source
    if plan.love_version is None:
        plan.notes.append(f"neither conf.lua nor the port names a LÖVE version; assuming {SHELL_LOVE}")
    elif major(plan.love_version) != SUPPORTED_MAJOR:
        msg = (f"the game is for LÖVE {plan.love_version} ({plan.version_source}); the app shell is LÖVE {SHELL_LOVE}, "
               f"which runs {SUPPORTED_MAJOR}.x games only")
        if not any_version:
            raise PackError(msg + " (--any-version packs it anyway)")
        plan.notes.append(msg)
    if runs_on and wanted and major(runs_on) != major(wanted):
        plan.notes.append(f"conf.lua asks for LÖVE {wanted} but the port runs it on {runs_on} ({runs_on_source})")

    if game_args:
        plan.notes.append(f"the script passes {list(game_args)} to the game; the app shell passes no arguments")

    if controls_path and Path(controls_path).is_file():
        controls_path = Path(controls_path)
        text = controls_path.read_text(errors="replace")
        mapping = gptk2.parse(text) if gptk2.looks_like_gptokeyb2(text) else gptk.parse(text)
        plan.assets["pm2a/controls.json"] = (json.dumps(mapping.as_json(), indent=2) + "\n").encode()
        for n, line, why in mapping.skipped:
            plan.notes.append(f"{controls_path.name}:{n}: {line!r} not carried over: {why}")
    else:
        plan.notes.append("no gptokeyb controls file: the device's buttons reach LÖVE as a gamepad only")

    plan.assets["pm2a/port.json"] = (json.dumps({
        "title": port.title, "slug": port.slug, "love_version": plan.love_version, "shell_love": SHELL_LOVE,
        "env": env or {},
    }, indent=2) + "\n").encode()
    return plan


def application_id(slug):
    part = re.sub(r"[^a-z0-9_]", "_", slug.lower())
    if not part or not part[0].isalpha():
        part = "p" + part
    return f"dev.pm2a.love.{part}"


def write_project(port, plan, out, love_android=None):
    out = Path(out)
    if out.exists() and any(out.iterdir()):
        raise PackError(f"{out} is not empty; give a new folder (or delete it first)")
    appshell.copy_shell(SHELL_DIR, out, ignore=("pm2a.properties", "pm2a-love.properties", "test", "love-android"))
    assets = out / "app/src/main/assets"
    assets.mkdir(parents=True, exist_ok=True)
    (assets / "game.love").write_bytes(plan.game)
    for rel, data in sorted(plan.assets.items()):
        dest = assets / rel
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(data)
    props = {
        "applicationId": application_id(port.slug),
        "appLabel": port.title,
        "versionCode": "1",
        "versionName": "1.0",
    }
    _write_properties(out / "app/pm2a.properties", props)
    if love_android:
        _write_properties(out / "pm2a-love.properties", {"loveAndroidDir": str(Path(love_android).resolve())})
    return props


def _write_properties(path, values):
    with open(path, "w", encoding="utf-8") as f:
        f.write("# Written by pm2a/engines/love/packer/pack.py\n")
        for k, v in values.items():
            # .properties files are read as ISO-8859-1: escape the rest (a title with Ö, a path with spaces is fine).
            v = v.replace("\\", "\\\\")
            v = "".join(c if ord(c) < 128 else f"\\u{ord(c):04x}" for c in v)
            f.write(f"{k}={v}\n")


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
    ap.add_argument("--love-android", help=f"love-android's sources at tag {LOVE_ANDROID_TAG}, with submodules "
                                           "(else PM2A_LOVE_ANDROID, else <out>/love-android at build time)")
    ap.add_argument("--no-prepare", action="store_true",
                    help="do not run the launch script; look for the game and the controls file instead")
    ap.add_argument("--display", default="1920x1080", help="the screen size the launch script is told")
    ap.add_argument("--any-version", action="store_true", help="pack a game made for a LÖVE other than 11.x")
    ap.add_argument("--build", action="store_true", help="also build a debug APK with Gradle")
    ap.add_argument("--gradle", default="gradle", help="the Gradle command (default: gradle)")
    args = ap.parse_args(argv)
    try:
        port = read_port(args.port)
        out = Path(args.out)
        if out.exists() and any(out.iterdir()):
            raise PackError(f"{out} is not empty; give a new folder (or delete it first)")
        runtime, game_args, env = None, (), {}
        if args.no_prepare:
            game, controls = find_game(port), find_controls(port)
        else:
            width, height = (int(v) for v in args.display.lower().split("x"))
            done = prep.prepare(port, out.parent / (out.name + ".prepare"), (width, height))
            print(f"launch script run (log: {done.log})")
            game, controls, runtime, game_args, env = done.game, done.controls, done.runtime, done.game_args, done.env
            if game is None:
                raise PackError(f"the launch script started LÖVE with no game; see {done.log}")
        plan = plan_port(port, game, controls, runtime, game_args, args.any_version, env)
        for k, v in env.items():
            plan.notes.append(f"the script sets {k}={v!r} for the game; the app sets it too")
        props = write_project(port, plan, out, args.love_android)
    except (PackError, StandinError, OSError, ValueError, zipfile.BadZipFile) as e:
        print(f"pack: {e}", file=sys.stderr)
        return 1
    print(f"{port.title}: {props['applicationId']}, game.love {len(plan.game)} bytes, "
          f"LÖVE {plan.love_version or '?'} ({plan.version_source or 'assumed'})")
    for note in plan.notes:
        print("note:", note)
    if args.build:
        try:
            build(out, args.gradle)
        except subprocess.CalledProcessError as e:
            print(f"pack: {e}", file=sys.stderr)
            return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
