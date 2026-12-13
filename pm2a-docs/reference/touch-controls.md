# Touch controls and the .gptk map (shared input library)

Every engine's app shell uses the same Android library for the on-screen controller and for the port's gptokeyb map:
`pm2a/common/android/input/`, Gradle project `:pm2a-input`, Java package `dev.pm2a.input`.

## Using it from an app shell

- `settings.gradle` includes it the way the GameMaker shell does: `include ":pm2a-input"`, with its `projectDir` set to a
  `pm2a-input` folder beside `settings.gradle` when there is one (a packed project), else to the repository's copy.
  The app depends on it with `implementation project(":pm2a-input")`.
- The packer copies the shell with `pm2a.common.appshell.copy_shell(shell_dir, out, ignore)`, which also puts the
  library in `out/pm2a-input`.
- `Controls.load(assets)` reads `assets/pm2a/controls.json`, which the packer writes from the port's `.gptk` with
  `pm2a.common.gptk`. `map(keyCode)` gives the key a button presses (the button itself when the map names none),
  `mapped(keyCode)` only the key the map names, `analog(LEFT_ANALOG_*)` the key a left-stick direction presses.
- The activity builds `new TouchInput(listener)` and `new TouchControls(activity, touchInput)`, adds the
  `TouchControls` view over the game's view, and gets from `TouchInput.Listener`:
  - `onPadButton(keyCode, down)`: an Android pad key (`KEYCODE_BUTTON_*`, `KEYCODE_DPAD_*`),
  - `onPadStick(stick, x, y)`: 0 left, 1 right, each axis -1..1, y down,
  - `onGameTouch(action, pointerId, x, y)`: a touch on no control (`TOUCH_DOWN`, `TOUCH_UP`, `TOUCH_MOVE`, view
    pixels), for the game's own touchscreen,
  - `onPadShown(shown)`: the controller appeared or went (as a pad, it connects and disconnects with it),
  - `onPadMenu()`: open the game menu (`PadMenu.show(activity, touchControls, host)`).
  The engine decides what each becomes: a pad of its own, keys through `Controls`, or both.
- `TouchControls.setGamepad(true)` when a physical controller is used (Auto mode hides the on-screen one),
  `setGame(titleId)` for per-game layouts, `setPicture(stretch, sizePct)` for where the game's picture is.
- The library's assets (`THIRD_PARTY_LICENSES.txt`) are merged into the app; an app shell does not ship an asset of
  the same name.

## Checks

`TouchControlsScreens` (the library's `src/test`) draws the controls in their main states to PNGs with Robolectric
and checks the events they report; CI runs it with `gradle -p pm2a/engines/gamemaker/android :pm2a-input:testDebugUnitTest`.

## Entries

None yet (Symptom, Cause, Fix, Found on).
