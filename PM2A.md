# PortMaster2Android

PortMaster2Android turns PortMaster ports into native Android apps, one engine at a time. Each engine gets a packer that reads
a port folder as PortMaster ships it and writes an Android project, and an app shell that runs the port's engine on Android
directly, not through a Linux layer. This file is the code map and the day-by-day status log; the rules are in
[AGENTS.md](AGENTS.md) and [CONTRIBUTING.md](CONTRIBUTING.md).

## Where the code lives

| Path | What | Owner |
|---|---|---|
| `ports/`, `runtimes/`, `tools/` | PortMaster's port library (1,544 ports, unzipped), its runtimes index and its release tools, as PortMaster ships them | PortMaster upstream, read-only here |
| `pm2a/common/` | Shared Python: `port.json` and launch-script reading, `gptokeyb` to Android input, APK signing and checks | this project |
| `pm2a/common/android/input/` | Shared Android library (Gradle `:pm2a-input`): the on-screen controller and the `.gptk` key map, used by every engine's app shell | this project |
| `pm2a/engines/<engine>/` | One engine's packer, app shell and tests | this project |
| `pm2a/ports/<port>/` | One port's profile and note | this project |
| `pm2a/scripts/` | `check-publish.sh`, `install-hooks.sh`; later `pr_ready.py` and the device smoke run | this project |
| `pm2a-docs/` | Agent guides, engine pages, subsystem references, the symptom index | this project |

## Engines

Counted from the ports' launch scripts (first match per port), 2026-12-13:

| Engine | Ports | Plan |
|---|---|---|
| GameMaker (gmloader) | ~578 | First. gmloader already loads GameMaker's Android runner (`libyoyo.so`) on Linux, so an Android app shell can load it directly |
| Other native binaries | ~490 | Last: needs a glibc-to-bionic loader, or a rebuild from source where the port ships it (~400 mention source or GPL) |
| Godot | ~202 | After GameMaker |
| LÖVE | ~103 | After GameMaker |
| FNA / .NET | ~45 | Later |
| Python / Pyxel, Java, Ren'Py, AGS, libretro and others | ~100 | Later |

## Phases

1. Rules, hooks and checks (this commit series).
2. GameMaker: packer, app shell, a first set of ports playable on a device.
3. Godot and LÖVE, with what they share moved into `pm2a/common/`.
4. Opening to contributors: protected `dev` and `main`, a port lane for profile-only pull requests, issue templates.

## Status

| Date | Entry |
|---|---|
| 2026-12-13 | LÖVE, first version: one app shell for every LÖVE 11.x port (`pm2a/engines/love/android`), LÖVE for Android 11.5 built from love-android's own sources (tag `11.5a`), and a packer (`pm2a/engines/love/packer`) that runs the port's launch script in a stand-in PortMaster (now shared, `pm2a/common/standin.py`) to learn which game it starts after its first-run patching. Pads reach LÖVE as SDL gamepads plus the port's gptokeyb keys (gptokeyb2 `.ini` read by `pm2a/common/gptk2.py`); the shared on-screen controller reaches it as one more SDL gamepad. Packed 100 Lil Jumps, Mr. Rescue, Snowman Stack, Not Enough Time; Hawkthorne (LÖVE 0.9.1) refused. Not yet run on a device: see `pm2a-docs/engines/love.md`, "Guesses not yet checked". |
| 2026-12-13 | GameMaker, first version: one app shell for every gmloader port (`pm2a/engines/gamemaker/android`) and a packer that fills it from a port folder (`pm2a/engines/gamemaker/packer`). The shell loads the port's own Android runner (`libyoyo.so`) with the system linker, gives it a `RunnerJNILib` Java class and a JNI shim for the callbacks it lacks, forces `os_type` as gmloader does, and maps the `.gptk` to the device's buttons. Packer unit tests pass; packed Super Crate Box, OpenDefender and Spelunky. Not yet built into an APK nor run on a device: see `pm2a-docs/engines/gamemaker.md`, "Guesses not yet checked". |
| 2026-12-13 | License: this project's own code is GPL-3.0-or-later (`pm2a/LICENSE`), compatible with gmloader (droidports, GPLv3) which the GameMaker app shell will build on. PortMaster's files keep its MIT license. |
| 2026-12-13 | Rules added: AGENTS.md, CONTRIBUTING.md, the publishing checks and hooks, the PR template, the protected files. Work happens on `dev`; `main` stays at the PortMaster import until the first release. |
| 2026-12-13 | Forked from PortMaster-New. Surveyed the library by engine (table above). |

## Open

- PortMaster's own workflows (`.github/workflows/pull_request.yaml`, `release.yaml`, `safety-net.yml`) and issue forms are
  still in the tree; decide whether this fork keeps, disables or replaces them before Actions are turned on.
- No `upstream` remote and no sync routine yet for taking newer ports from PortMaster-New.
- CI for this project's own code (tests, `check-publish.sh`) comes with the first code under `pm2a/`.
