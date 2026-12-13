# Godot

About 200 PortMaster ports are Godot games, run on a Godot runtime (`frt_<version>` for Godot 2, 3 and up to 4.1,
`godot_<version>` from 4.2). Godot publishes an official Android build of its engine with every stable release, so this
engine needs no loader: the app shell is Godot's own Android activity, on the official library of the port's Godot
version, with the game's files where Godot's Android export puts them. Code: `pm2a/engines/godot/` (packer, app shell,
tests); shared helpers in `pm2a/common/` (port reading, `.gptk`, the stand-in PortMaster, the input library).

## What a port ships

| File | What it is | On Android |
|---|---|---|
| The launch script | Mounts the runtime and runs `"$runtime" $GODOT_OPTS --main-pack <pack>`; often first patches or renames the player's pack | Run by the packer with `--prepare` (the stand-in PortMaster), else read for `runtime=` and `--main-pack` |
| `gamedata/<game>.pck` (or `.zip`, or the game's `.exe` / `.x86_64` with the pack inside) | The game: every `res://` file | Unpacked into the APK's `assets/` |
| `*.gptk` | gptokeyb's controller-to-keyboard map | Turned into `assets/pm2a/controls.json` |
| `lib/*.so` (`sdl_cursor.so`, `hacksdl`, ...) | `LD_PRELOAD` helpers for Linux | Not used |

Counted from the launch scripts (first `runtime=`), 2026-12-13:

| Godot | Ports | Shell family |
|---|---|---|
| 3.2.3 | 27 | g32 |
| 3.3.4, 3.4.5, 3.5.2, 3.6 | 20, 13, 78, 5 | g33 |
| 4.0.4 | 4 | g33 |
| 4.2.2, 4.3, 4.4, 4.4.1, 4.5, 4.6.3, 4.7.1 | 10, 19, 3, 4, 6, 3, 6 | g42 |
| 2.1.6, 3.1.2, 3.7 (dev) | 3, 1, 1 | none: Godot has no Android library for these |
| 4.4.1 Mono | 1 | none: C# needs a .NET runtime |

So 198 of 203 have an engine library to run on.

## How it is packed

`python3 -m pm2a.engines.godot.packer.pack <port> <work dir>/<port> [--prepare] [--build]`:

1. **The version.** From the runtime the launch script ran (`--prepare`) or names (`runtime="frt_3.5.2"`); `--godot`
   overrides. `versions.py` maps it to the library's name and the shell family.
2. **The library.** `godot-lib.<version>.stable.release.aar` (3.x) or `.template_release.aar` (4.x) from Godot's GitHub
   release, kept in a cache (`~/.cache/pm2a/godot`, `--cache`; `--aar` gives one), copied to `app/libs/godot-lib.aar`.
3. **The game.** `pck.py` reads the pack (formats 0 to 4: Godot 2 to 4.5+; a zip pack; a pack at the end of an
   executable, found from its trailer or by scanning for its header) and writes every file to `app/src/main/assets/<path>`,
   which is where Godot's Android export puts `res://<path>` and where the engine reads it through the AssetManager.
   Unpacked, the pack's own engine-version check does not apply, so a pack from a newer minor version than the runtime
   is only noted. Encrypted, sparse and patch (delta) packs stop the packer.
4. **The command line.** `assets/_cl_` (the file Godot's Android library reads its arguments from, in every version):
   `--use_immersive` (hide the system bars, as Godot's export does), plus the renderer options the launch script gives
   (`--video-driver GLES2/GLES3`; `--rendering-driver opengl3_es` becomes `opengl3` with `--rendering-method
   gl_compatibility`). The rest (`$GODOT_OPTS`, `--audio-driver ALSA`, window size) is Linux-only and left out.
5. **The shell.** `pm2a/engines/godot/android` and the shared input library are copied; `app/pm2a.properties` names the
   application id (`dev.pm2a.godot.<port>`), label, version and family.

Notes it prints: GDNative/GDExtension files (their Linux libraries cannot load on Android), C# files, Godot 4 textures
imported only for desktop GPUs (S3TC/BPTC without ETC2/ASTC), a pack from another Godot version, `.gptk` lines with no
Android equivalent.

## How the app shell runs it

- **Activity.** `GameActivity` extends `GodotBase`, one small class per family of Godot's Android library, picked by
  `godotFamily` (`app/src/g32|g33|g42`): 3.2's `Godot` activity; 3.3 to 4.1's `FullScreenGodotApp` with the engine as
  a fragment; 4.2's `GodotActivity` (`getGodot()`). Each gives `onRender` (run on the engine's thread) and
  `onEngineStarted` (its main loop is running). Everything else is the same source for every version.
- **Dependencies.** `androidx.fragment` 1.8.6, `androidx.documentfile` 1.1.0, `kotlin-stdlib` 2.1.21 for all; the
  legacy support library for 3.2. Only `arm64-v8a` is kept from the library.
- **Assets.** Stored, not deflated (Godot seeks in its files), and dot files kept (`.godot/`, `.import`), which aapt
  drops by default.
- **Controllers and keyboard.** Godot's own input handler takes them as they come (gamepads through its "Default
  Android Gamepad" mapping). A button the `.gptk` names a key for also sends that key, as a key event from the virtual
  keyboard, as gptokeyb would; the left stick and hat send the `left_analog_*` keys (or the d-pad keys) when the
  `.gptk` maps movement to keys.
- **Touch controls.** The shared on-screen controller ([reference](../reference/touch-controls.md)) goes over Godot's
  view once the engine runs. While shown it is one more Godot joypad (number 15, "PM2A touch controls"): buttons by
  Godot's own Android button numbers (`GodotInputHandler.getGodotButton`), the d-pad as the hat, L2/R2 as trigger axes 4
  and 5, the sticks as axes 0 to 3; each button also presses its `.gptk` key. Touches on no control are rebuilt into
  multi-finger touch events for Godot's view (`GameTouches`).
- **Menu.** Holding the show / hide button opens the shared menu; the game is not paused while it is open (Godot only
  gets a focus-out). Quit finishes the activity and ends the process (Godot cannot start twice in one process).

## Checks (CI, `.github/workflows/pm2a-godot.yml`)

- Packer unit tests: made-up packs in every format, an executable with a pack, a zip pack, an encrypted file, unsafe
  paths; a made-up port whose launch script renames the pack on first run, packed with and without `--prepare`.
- The shell built against the libraries of 3.2.3, 3.5.2, 4.1.3, 4.3 and 4.7.1.
- End to end, for 3.5.2 and 4.3: a stand-in game (`tests/standin/godot3`, `godot4`) exported to a `.pck` by Godot's
  own headless editor, unpacked by `pck.py` and run headless from the unpacked files (the way the Android library reads
  them from assets), then put in a PortMaster-shaped port, packed with `--prepare` and built into an APK.

## Guesses not yet checked (no device run yet)

- That every family's activity starts the game from `assets/` with `_cl_` on a device (the shell only compiles and
  packs in CI).
- That the touch joypad's numbers line up with the "Default Android Gamepad" mapping in 3.x as they do in 4.3
  (`core/input/godotcontrollerdb.txt`), and that GodotLib's joypad calls are safe on the render thread in every family
  (3.2 makes them there; 3.5 makes them on the UI thread).
- That `--rendering-driver opengl3` works on 4.0.4's Android library (Godot's compatibility renderer on Android came in
  a later 4.x).
- That synthesized key events reach Godot's view through `dispatchKeyEvent` in every family.
- Ports that ship GDNative add-ons or desktop-only VRAM textures: flagged by the packer, not tried.
