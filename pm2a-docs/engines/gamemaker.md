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
  6 Feet Under's runner. A button the `.gptk` names a key for also presses that key, as gptokeyb would. Older runners
  (Super Crate Box's) have none of these exports: their pads work through the `.gptk` keys only.
- **gmloader.json options**: `disable_controller`, `disable_joystick` (axes read as 0), `disable_depth` (calls
  `surface_depth_disable(true)` before the game starts) and `disable_extensions` (`Extension_Load` returns at once)
  behave as in gmloader. `show_cursor` and `disable_texhack` concern gmloader on Linux only.
- **Files.** Saves go to the app's own files folder (`files/saves/`). The game's files are stored uncompressed in the APK
  (the packer lists their extensions in `pm2a.properties`), since the runner reads them straight out of the APK.

## Packing a port

```
python3 -m pm2a.engines.gamemaker.packer.pack ports/<name> <work dir>/<name> [--build]
```

The port's game files must be in place first. A Ready-to-Run port has them. For the others, copy your own game files
in as the port's README says. Where the port's patch step changes the game (resolution, audio conversion, a
`.xdelta` patch), run the port once in PortMaster first, then pack the patched folder: the packer does not run patch
steps yet. With `--build` the packer runs `gradle assembleDebug` (Android SDK with NDK 27 and Gradle 8.9 or newer,
`ANDROID_HOME` set, or a `local.properties` with `sdk.dir`).

The output folder holds the game's data: it stays outside the repository and is never committed or shared.

## Guesses not yet checked on a device

These are marked in the code too. Each needs a device run before anything is called working.

- The event codes the runner takes: key down = 0, up = 1; touch down = 0, up = 1, move = 2 (`Runner.java`).
- `KeyEvent` taking Android key codes, which the runner maps to its own `vk_*` keys.
- The runner reading `assets/game.droid` from the APK path it is given, with the files stored uncompressed.
- Rewriting the platform getters: `mprotect` on the runner's code pages may be refused by SELinux on some Android
  versions; the shell then logs `os_type: could not make ... writable` and keeps `os_android`.
- The gamepad argument lists and the button mask: read from one runner's disassembly, not yet seen working.
- Replacing the JNIEnv function table: ART may restore its own table (CheckJNI toggles); the shim then stops answering
  missing callbacks on that thread.

## Not done yet

- Gamepads on older runners (before 2.3), which pull axes through `RunnerJNILib.GamepadAxesValues` and take
  `registerGamepadConnected`.
- Rumble (`disable_rumble`, `rumble_scale`).
- gmloader's other runner patches (extensions, FMOD, video, Lua, Steam/GameFrame stubs).
- Running a port's patch step (UndertaleModTool scripts, audio conversion, xdelta) inside the packer.
- Signing with a release key; the debug key is used.
- Ports with only a 32-bit runner (`armeabi-v7a`).
