# LÖVE

About 103 PortMaster ports are LÖVE (Love2D) games. This page says how one shared Android app shell runs any of them,
with only the port's own game swapped in. Code: `pm2a/engines/love/` (packer, app shell, tests); shared helpers in
`pm2a/common/` (`standin.py`, `gptk.py`, `gptk2.py`) and the shared input library `pm2a/common/android/input`.

## What a port ships

| What | Where | On Android |
|---|---|---|
| The game | A `.love` file (a zip with `main.lua` at its top; any name, sometimes no extension), or a folder holding `main.lua`, in the port's folder or `gamedata/` | Packed as `assets/game.love` (a folder is zipped) |
| LÖVE itself | PortMaster's `love_11.5` runtime (`$LOVE_RUN`, about 70 ports), or the port's own `love` / `bin/love` with `libs/liblove-11.5.so` (or 11.4) | Replaced by LÖVE for Android 11.5 (love-android `11.5a`) |
| Controls | A gptokeyb file: `.ini` (gptokeyb2, sections) or `.gptk`, handed to `$GPTOKEYB` / `$GPTOKEYB2` with `-c` | Turned into `assets/pm2a/controls.json` |
| First-run patching | Some scripts change the game before starting it: unzip a Lua file, `sed` it, zip it back (Absolute Reflex), swap `main.lua` (Snowman Stack) | Run by the packer on the build machine (below) |
| Settings for the game | Variables the script exports (Balatro's `BALATRO_PM_*`) | Set by the app before LÖVE starts (`os.getenv` sees them) |

LÖVE versions, from `conf.lua` (`t.version`) and what the ports run on: nearly all are 11.x (11.0 to 11.5). A few older
ports bundle a pre-11 LÖVE (Hawkthorne: 0.9.1, `libs/liblove.so.0`); 11.x changed the API (colours 0..1, removed
functions), so those games do not run on 11.5 unchanged.

A few PortMaster ports use LÖVE as a launcher or menu for something else (Braid, OpenMOHAA, Moonlight, Doom engines,
Spotify Connect): those are not LÖVE games and are not packed by this engine.

## Packing a port

```
sh pm2a/engines/love/android/fetch-love-android.sh <work dir>/love-android     # once: love-android 11.5a, ~300 MB
python3 -m pm2a.engines.love.packer.pack ports/<name> <work dir>/<name> --love-android <work dir>/love-android [--build]
```

The port's game files must be in place first: a Ready-to-Run port has them; for the others, copy your own game files in
as the port's README says. With `--build` the packer runs `gradle assembleDebug` (Android SDK with NDK 25.2.9519653,
Gradle 8.9 or newer, `ANDROID_HOME` set). The output folder holds the game: it stays outside the repository and is never
committed or shared.

What the packer does:

- **Runs the launch script** (`packer/prepare.py`) in a stand-in PortMaster on the build machine
  (`pm2a/common/standin.py`, shared with the GameMaker packer), in a copy of the port. Every `runtimes/<name>/love.txt`
  the script sources is written there with `$LOVE_RUN` and `$LOVE_BINARY` pointing at a recorder; LÖVE programs the
  port ships (`love`, `love.aarch64`, `bin/love`, ...) are replaced by the same recorder; `$GPTOKEYB` / `$GPTOKEYB2`
  by a recorder of the `-c` file; `bin/7za` by the build machine's 7-Zip. When the script starts LÖVE, the recorder
  notes the folder, the arguments and the environment. The last LÖVE start counts (a script that runs a setup tool of
  its own first starts the game after it). `--no-prepare` skips this and looks for the only `.love` (or the only folder
  with `main.lua`) and the only `.ini` / `.gptk`.
- **Checks the game**: a zip with `main.lua` at its top; the LÖVE version from `conf.lua`, else from the runtime or the
  bundled `liblove-<v>.so`. A game for a LÖVE other than 11.x stops the packer (`--any-version` packs it anyway).
- **Controls**: a gptokeyb2 file's `[controls]` section (or a plain `.gptk`) becomes `controls.json` (`pm2a/common/gptk2.py`
  on top of `gptk.py`): `dpad` / `left_analog` set to `arrow_keys` or `wasd` are expanded to their four directions.
  Mouse emulation (`mouse_movement`, `mouse_left`), hotkey layers (`[controls:hotkey]`) and settings are listed as notes
  and not carried over.
- **Writes the project**: the app shell (`pm2a/engines/love/android`) with the shared input library beside it,
  `assets/game.love` (stored, not deflated: LÖVE copies it out of the APK at every start), `assets/pm2a/controls.json`,
  `assets/pm2a/port.json` (title, LÖVE version, the script's variables), `app/pm2a.properties` (application id
  `dev.pm2a.love.<port>`, label) and `pm2a-love.properties` (where love-android's sources are).

## How the app shell runs it

- **LÖVE for Android, unchanged.** `love/build.gradle` builds love-android's own sources (tag `11.5a` with its LÖVE
  submodule): the native libraries with ndk-build (`liblove.so` with SDL 2.28.5 and LuaJIT in it, `libopenal.so`,
  `libmpg123.so`), SDL's Java side, and LÖVE's `GameActivity` with the "embed" flavour's resource, which makes it run
  `assets/game.love`. Only arm64-v8a is built. love-android's own Gradle files are not used, so this project's Gradle
  and Android plugin versions apply; the sources are not modified.
- **The activity** (`PortActivity`) is LÖVE's `GameActivity` with this project's input on top. Before LÖVE starts it
  sets the port's variables (`port.json` `env`) and `SDL_ACCELEROMETER_AS_JOYSTICK=0`: LÖVE on Android otherwise lists
  the accelerometer as the first joystick, and PortMaster games, written for handhelds where there is none, take the
  first joystick as their pad. An environment variable outranks the hint LÖVE sets from `conf.lua`.
- **Pads.** SDL takes the device's own pads as gamepads, with its Android mapping (LÖVE's `love.gamepadpressed`
  etc.). On top, as gptokeyb does beside LÖVE on PortMaster, a button the port's map names a key for also presses that
  key; the left stick presses the `left_analog_*` keys when the map names them, the hat the d-pad's keys
  (`PadKeys.java`). Keys reach SDL as Android key codes (`SDLActivity.onNativeKeyDown`). A key held by two sources is let
  go when the last one lets go.
- **Touch controls** (the shared library, see `pm2a-docs/reference/touch-controls.md`): the on-screen controller is
  drawn over the game. Its buttons and sticks reach LÖVE as one more SDL joystick (`VirtualPad.java`), announced the way
  SDL's Java side announces a real Android pad (`nativeAddJoystick`), with a device id no InputDevice has. SDL makes a
  gamepad mapping for it from the masks given (A/B/X/Y, Back, Start, L1/R1, the d-pad; left and right sticks; L2/R2 as
  trigger axes). It is announced from SDL's own joystick poll (`org.libsdl.app.Pm2aJoysticks`, SDL's handler with one
  more pad), so SDL's joystick list is ready; it stays after the real pads and is moved behind a real pad that comes
  later. The same buttons press the port's keys. Touches on no control reach LÖVE as touches (and SDL's mouse); the
  whole view is the game's screen. The menu (long press on the show/hide button) pauses LÖVE by taking the window's
  focus, as SDL does for any dialog; Quit sends LÖVE's quit event.
- **Saves** go where LÖVE for Android puts them (the app's internal storage, `save/<identity>`).

## Guesses not yet checked on a device

These are marked in the code too. Each needs a device run before anything is called working.

- `love/build.gradle` building love-android's sources with Android Gradle plugin 8.7 and its library manifest merged
  (its `GameActivity` entry removed, its icon dropped).
- The on-screen pad's mapping: that SDL's mapping from the masks (`SDL_CreateMappingForAndroidController`) gives LÖVE
  a gamepad with the buttons in Xbox order, and the triggers resting at 0 after the -1 sent at connection.
- `nativeAddJoystick` from the UI thread after SDL's first poll; the 3-second poll delaying the pad's first
  announcement and its moves behind a real pad.
- Game touches with touch device id 1 and the pointer ids of the shared library; SDL's touch-to-mouse for games that
  read the mouse.
- Pausing under the menu through the lost window focus.

## Not done yet

- LÖVE before 11 (0.9, 0.10): would need a second app shell built from an older love-android (`0.10.2`), which
  targets old Android versions.
- gptokeyb's mouse emulation (a stick or the d-pad moving the mouse, buttons as mouse clicks), which some point-and-click
  ports rely on; touch works as the mouse instead.
- Arguments after the game on LÖVE's command line (none of the library's ports pass any; the packer notes them).
- Lua C modules that a port ships as Linux `.so` files (`require` of a native library): they need an Android build.
- Signing with a release key; the debug key is used.
