# GameMaker

About 578 PortMaster ports are GameMaker games run by gmloader (gmloader-next). This page says how one shared Android
app shell runs any of them, with only the port's own files swapped in. Code: `pm2a/engines/gamemaker/` (packer, app
shell, tests); shared helpers in `pm2a/common/`.

## What a port ships

A gmloader port folder (`ports/<name>/<gamedir>/`) holds:

| File | What it is | On Android |
|---|---|---|
| `gmloader.json` | gmloader's settings: `apk_path` (the runner archive), `save_dir`, `force_platform`, `disable_*` | Read by the packer |
| `<name>.port` (or `game.port`, `.apk`, `.zip`) | A zip cut from the game's original Android APK: `lib/arm64-v8a/libyoyo.so` (YoYo Games' Android runner), sometimes `libc++_shared.so` and `liboboe.so`, and `assets/` (`game.droid` and the game's other files) once the port's patch step has zipped them in | Libraries go to the APK's `lib/arm64-v8a`, `assets/` to the APK's `assets/` |
| `lib/arm64-v8a/` | `libc++_shared.so`, plus bionic's `libm.so` and `libcompiler_rt.so` for gmloader's ELF loader | `libc++_shared.so` packed when the archive lacks it; the other two are not needed on Android |
| `assets/` | Game files not yet zipped into the archive (`data.win` before the patch step) | Packed; `data.win` becomes `game.droid` |
| `*.gptk` | gptokeyb's controller-to-keyboard map | Turned into `assets/pm2a/controls.json` |
| `gmloadernext.aarch64`, `tools/` | gmloader itself, the splash tool, the patch script | Not used |

The runner is a real Android library: on Linux gmloader needs an ELF loader, libc thunks and a fake JNI to run it; on
Android the system linker loads it as it is.

## How the app shell runs it

- **Loading.** `libpm2a_gm.so` (`android/app/src/main/cpp/host.cpp`) `dlopen`s `libyoyo.so` from the APK, calls its
  `JNI_OnLoad`, and calls its JNI exports (`Java_com_yoyogames_runner_RunnerJNILib_Startup`, `Process`, `canFlip`,
  `KeyEvent`, `TouchEvent`, `Pause`, `Resume`) itself, with the argument lists gmloader-next uses.
- **The Java side.** The runner calls back into `com.yoyogames.runner.RunnerJNILib` and reads its `ms_context`. That class
  came in the game's own `classes.dex`, which ports do not keep, so the app has its own, with the callbacks a port needs
  to start (`OsGetInfo`, `MoveTaskToBack`, `ShowMessage`, `OpenURL`, `GetUDID`).
- **Callbacks it does not have** (ads, achievements, cloud, IAP, and whatever a given runner version adds): on real JNI a
  failed lookup throws and a call through the null id aborts. `jni_shim.cpp` replaces the JNIEnv function table on the
  runner's threads with a copy that hands out a "missing" id instead, answers calls through it with 0 / false / null /
  `""`, and logs each one once (`runner asked for method static <name><sig>`). gmloader's fake JNI answers them the same
  way. `FindClass` falls back to the app's class loader on the runner's own native threads.
- **Frames.** One thread (`RenderThread.java`) owns a GLES 2 EGL context for the whole run, makes it current on the
  activity's surface, delivers queued input, calls `Process`, and swaps when `canFlip` says a frame was drawn. A lost
  surface (app in the background) keeps the context, so the runner keeps its textures.
- **os_type.** `force_platform` from `gmloader.json` (most ports say `os_windows`) is applied the way gmloader does it,
  by rewriting the runner's three platform getters in place (`os_type.cpp`); `os_android` leaves them alone.
- **Input.** The `.gptk` map turns the device's buttons into the keys the port expects; the left stick and the d-pad hat
  press the `left_analog_*` keys (or the d-pad's). A button the map leaves out reaches the runner as itself. Touch goes to
  `TouchEvent`.
- **Gamepads** (`Gamepads.java`), for runners that take them natively (GameMaker 2.3 and newer export
  `onGPDeviceAdded`, `onGPKeyDown`/`Up`, `onGPNativeAxis`, `onGPNativeHat`, `onGPDeviceRemoved`, `onGamepadChange`) and
  ports whose `gmloader.json` does not say `disable_controller`. The runner builds an SDL-style GUID from vendor,
  product, button mask and axis count and looks the pad up in its SDL mapping database, so a pad is reported the way
  SDL's Android backend reports it: joystick axes in axis-id order without the hat, one hat when the device has
  `AXIS_HAT_X`, SDL's button mask; buttons carry the Android key code. Argument lists read from the disassembly of
  6 Feet Under's runner. A button the `.gptk` names a key for also presses that key, as gptokeyb would.
- **Gamepads on older runners** (`LegacyGamepads.java`; before 2.3, Super Crate Box's), which have none of those
  exports and instead poll `RunnerJNILib`: `GamepadsCount`, `GamepadConnected`, `GamepadDescription`,
  `GamepadButtonValues` (16 values in GML order, `gp_face1` .. `gp_padr`), `GamepadAxesValues` (left x/y, right x/y)
  and `GamepadGMLMapping`. Up to 4 pads, in the order they connect. Triggers past half way and the hat press the
  matching buttons. The `.gptk` keys work here too.
- **Touch controls** (`TouchControls.java` draws them and runs the layout editor, `TouchInput.java` decides what each
  touch drives, the layout model in `dev/pm2a/gm/touch/`, the menu in `PadMenu.java`): the same full pad for every game:
  left and right sticks, the d-pad, A/B/X/Y in Xbox order (A bottom, B right, X left, Y top), L1/L2/R1/R2, Select and
  Start; no L3/R3 by default (a button of the player's own can press them). Places are fractions of the view, sizes in
  physical units (1/135 inch); on a tall landscape screen the default keeps to the bottom 380 units. A small button at
  the top centre shows or hides them; holding it opens the menu (Show Auto/On/Off, opacity, size, the tick on press,
  the layout editor, quit; the game is paused while it is open). The editor moves, resizes, hides and recolours each
  control, adds buttons that press one or more pad buttons, sets each stick Fixed/Floating/Hidden/Swipe and the d-pad
  round or cross, with undo and a grid; the layout is kept per screen shape, for all games or for this game only.
  A finger slides from button to button; between two face buttons it holds both; the d-pad has diagonals. Touches on no
  control go to the game as touch (the whole view: the runner letterboxes the game itself). In Auto the controls hide
  when a controller is used and come back when the last one disconnects or at the next touch.
  For a port that takes gamepads they are one more pad, after any real pad: on 2.3+ runners reported as an Xbox 360 pad
  (vendor 045e, product 028e; d-pad as a hat, L2/R2 as trigger axes, right stick on Z/RZ), on older runners a polled
  slot. For a port with `disable_controller` each button presses the key its `.gptk` gives it, and the left stick its
  `left_analog_*` keys.
  `src/test/.../TouchControlsScreens.java` draws them in their main states to PNGs on the JVM (Robolectric), which CI
  keeps as the `pm2a-gamemaker-touch-controls` artifact.
- **Rumble** (`Rumble.java`): the runner's `F_GamepadSetVibration` does nothing for a gamepad on Android, so, as
  gmloader, the shell takes it over (a 16-byte jump written over its start; it reads its arguments with `YYGetReal`)
  and passes pad number, left and right to `Runner.onVibration`. The strengths are multiplied by `rumble_scale`,
  clamped to 0..1 and held up to 10 s or until the game changes them, as gmloader does. A pad with two motors gets
  left and right apart (Android 12+), else the stronger value; the touch controls, or no pad at all, vibrate the phone.
  `disable_rumble` leaves the runner unchanged.
- **gmloader.json options**: `disable_controller`, `disable_joystick` (axes read as 0), `disable_depth` (calls
  `surface_depth_disable(true)` before the game starts) and `disable_extensions` (`Extension_Load` returns at once)
  behave as in gmloader. `show_cursor` and `disable_texhack` concern gmloader on Linux only.
- **Files.** Saves go to the app's own files folder (`files/saves/`). The game's files are stored uncompressed in the APK
  (the packer lists their extensions in `pm2a.properties`), since the runner reads them straight out of the APK.

## Packing a port

```
python3 -m pm2a.engines.gamemaker.packer.pack ports/<name> <work dir>/<name> [--prepare --gmtoolkit <gmtoolkit>] [--build]
```

The port's game files must be in place first: a Ready-to-Run port has them; for the others, copy your own game files in
as the port's README says. With `--build` the packer runs `gradle assembleDebug` (Android SDK with NDK 27 and Gradle 8.9
or newer, `ANDROID_HOME` set, or a `local.properties` with `sdk.dir`). The output folder holds the game's data: it stays
outside the repository and is never committed or shared.

### The port's patch step (`--prepare`)

About 110 GameMaker ports do not ship a ready game: on first launch their script runs a patch step (`tools/patchscript`)
that applies an xdelta patch to `data.win`, runs UndertaleModTool scripts (screen size, fixes), re-encodes audio with
gmKtool, renames `data.win` to `game.droid` and zips `assets/` into the runner archive. Each port's step is its own bash
script, so `--prepare` (`packer/prepare.py`) does not re-implement them: it runs the port's launch script itself in a
stand-in PortMaster on the build machine, in a copy of the port (the port folder given is never written to):

- `$XDG_DATA_HOME/PortMaster` holds a `control.txt` (the variables and `pm_*` functions launch scripts use, a 1920x1080
  screen unless `--display` says otherwise), `device_info.txt`, a `utils/patcher.txt` that just runs the patch script,
  and `xdelta3` / `7zzs` pointing at the build machine's.
- The GMToolkit runtime (`--gmtoolkit`: PortMaster's `gmtoolkit.aarch64.squashfs`, or it unpacked) is unpacked where the
  scripts mount it, with its aarch64 `oggenc`, `oggdec` and `UndertaleModCli` launcher replaced by the build machine's;
  the build machine's `dotnet` stands where ports mount the dotnet runtime. `mount`, `umount` and `sudo` do nothing.
- Texture externalizing (`UndertaleModCli dump ... -e textures`), which moves textures out of `game.droid` into ASTC
  files that only gmloader's texture loader reads, is answered with the game unchanged: the Android runner keeps its own
  textures.
- gmloader is replaced by a recorder: when the script launches the game, it notes the folder and the `gmloader.json` it
  was given (some ports pick one of several), and the packer packs exactly that.

A patch step that fails (it leaves `patcherr.txt`) stops the packer, with the launch script's log in
`<out>.prepare/launch.log`. Build machine: Linux with bash, python3, zip, xdelta3, unsquashfs; dotnet 8 for the ports
that run UndertaleModTool; vorbis-tools for those that re-encode audio.

Run so far (2026-12-13, cloud build machine, Ubuntu 24.04, dotnet 8.0.34): 10 of the 11 Ready-to-Run ports with a patch step
(6 Feet Under, Choky Suppression!, Dark Spasm, Fool's End, Frantic Dimension, Lasagna Boy Classic, Operius DX, Pentasma,
Rolling Bird, Words With Freds; Dokimon was not tried, its files are not in the repository) and Super Crate Box, OpenDefender, Spelunky, Crabjuice all pack. Packed only:
none of them has run on a device yet.

## Guesses not yet checked on a device

These are marked in the code too. Each needs a device run before anything is called working.

- The event codes the runner takes: key down = 0, up = 1; touch down = 0, up = 1, move = 2 (`Runner.java`).
- `KeyEvent` taking Android key codes, which the runner maps to its own `vk_*` keys.
- The runner reading `assets/game.droid` from the APK path it is given, with the files stored uncompressed.
- Rewriting the platform getters: `mprotect` on the runner's code pages may be refused by SELinux on some Android
  versions; the shell then logs `os_type: could not make ... writable` and keeps `os_android`.
- The gamepad argument lists and the button mask: read from one runner's disassembly, not yet seen working.
- Old runners: `GamepadGMLMapping(slot, constant)` returning the button index for `gp_face1`.. and the axis index for
  `gp_axislh`..; the button and axis order in the polled arrays. `registerGamepadConnected` is not called: the
  runner seems to poll `GamepadsCount` / `GamepadConnected` instead.
- Pad numbers for rumble on 2.3+ runners: that the runner numbers pads by the lowest free number, in the order they
  are announced.
- Touch controls on 2.3+ runners: that the runner finds an SDL mapping for the made-up Xbox 360 pad, and accepts its
  device id (0x7000, which no real device has).
- Replacing the JNIEnv function table: ART may restore its own table (CheckJNI toggles); the shim then stops answering
  missing callbacks on that thread.

## Not done yet

- gmloader's other runner patches (extensions, FMOD, video, Lua, Steam/GameFrame stubs).
- Ports whose launch script starts gmloader with `-a` (an archive override), and ports whose script does its patching
  outside the patch script in a way the stand-in PortMaster does not provide (the log says which command failed).
- Signing with a release key; the debug key is used.
- Ports with only a 32-bit runner (`armeabi-v7a`).
