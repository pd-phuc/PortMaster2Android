// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.godot;

import android.app.AlertDialog;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;

import org.godotengine.godot.GodotLib;
import org.godotengine.godot.input.GodotInputHandler;

import dev.pm2a.input.Controls;
import dev.pm2a.input.PadMenu;
import dev.pm2a.input.PictureFit;
import dev.pm2a.input.TouchControls;
import dev.pm2a.input.TouchInput;

/**
 * The game: Godot's own activity for the port's engine version (GodotBase, one per family of Godot's Android library),
 * reading the game from the APK's assets as a Godot Android export does, with the shared on-screen controller over it
 * and the port's .gptk applied to the device's buttons.
 *
 * Input reaches Godot three ways: the device's controllers and keyboard as they are (Godot's own input handler takes
 * them), the keys the .gptk names for a controller button (sent as keyboard key events, as gptokeyb would), and the
 * on-screen controller as one more joypad (GodotLib's joypad calls, on the engine's thread) whose buttons also press
 * their .gptk keys. Touches on no control go to Godot's view as touches.
 */
public final class GameActivity extends GodotBase implements TouchInput.Listener, PadMenu.Host,
        InputManager.InputDeviceListener {
    private static final String TAG = "pm2a-godot";
    /** Godot's joypad number for the on-screen controller: the last one (Godot has 16), which real pads reach last. */
    private static final int TOUCH_PAD = 15;
    private static final String TOUCH_PAD_NAME = "PM2A touch controls";
    private static final float STICK_THRESHOLD = 0.5f;
    // The axes and hat of Godot's "Default Android Gamepad" mapping (core/input/godotcontrollerdb.txt).
    private static final int AXIS_LEFT_TRIGGER = 4, AXIS_RIGHT_TRIGGER = 5;

    private Controls controls;
    private TouchInput touchInput;
    private TouchControls touchPad;
    private boolean engineStarted;
    private boolean touchPadConnected;
    private boolean menuOpen;
    private AlertDialog menu;
    private int hat;  // the on-screen d-pad: bits LEFT 1, UP 2, RIGHT 4, DOWN 8
    private final StickKeys physicalStick = new StickKeys();
    private final StickKeys touchStick = new StickKeys();
    private final GameTouches gameTouches = new GameTouches();

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        controls = Controls.load(getAssets());
        touchInput = new TouchInput(this);
        touchPad = new TouchControls(this, touchInput);
        touchPad.setGame(titleId());
        touchPad.setPicture(true, PictureFit.SIZE_MAX);  // Godot scales the game itself: the whole view is its touchscreen
        touchPad.openSettings = this::onPadMenu;
        touchPad.onHome = this::onPadMenu;
        touchPad.onSwitch = this::onPadShown;
        touchPad.onEditStart = () -> {
            if (menu != null) {
                menu.setOnDismissListener(null);
                menu.dismiss();
            }
            menu = null;
        };
        touchPad.onEditEnd = this::onMenuClosed;
        touchPad.setMode(TouchControls.mode(this, titleId()));
        ((InputManager) getSystemService(INPUT_SERVICE)).registerInputDeviceListener(this, null);
    }

    /** Called on Godot's render thread once its main loop runs: the overlay goes on, the virtual pad can connect. */
    @Override
    protected void onEngineStarted() {
        runOnUiThread(() -> {
            engineStarted = true;
            // Godot sets its own content view while it starts; the controller goes over it after that.
            if (touchPad.getParent() == null) {
                addContentView(touchPad, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
            }
            if (touchPad.padShown()) onPadShown(true);
        });
    }

    @Override
    public void onPause() {
        if (touchInput != null) touchInput.releaseAll();
        super.onPause();
    }

    @Override
    public void onDestroy() {
        ((InputManager) getSystemService(INPUT_SERVICE)).unregisterInputDeviceListener(this);
        super.onDestroy();
        if (isFinishing()) {
            // Godot keeps global state in its native library and cannot start twice in one process.
            System.exit(0);
        }
    }

    // --- the device's buttons and sticks ---

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        int action = event.getAction();
        if (touchPad != null && touchPad.editing() && (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B)) {
            if (action == KeyEvent.ACTION_UP) touchPad.endEditLayout();  // Back closes the layout editor, keeping it
            return true;
        }
        if (fromController(event) && (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP)) {
            if (action == KeyEvent.ACTION_DOWN && touchPad != null) touchPad.setGamepad(true);
            // The game gets the button as a joypad button, and the key the .gptk names for it, as gptokeyb would.
            if (event.getRepeatCount() == 0) {
                int key = controls.mapped(code);
                if (key != KeyEvent.KEYCODE_UNKNOWN) sendKey(key, action == KeyEvent.ACTION_DOWN);
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if ((event.getSource() & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                && event.getAction() == MotionEvent.ACTION_MOVE) {
            if (touchPad != null && isGamepad(event.getDevice()) && pushed(event)) touchPad.setGamepad(true);
            if (usesStickKeys()) {
                // The left stick (or the hat) presses the .gptk's left_analog_* keys, or its d-pad keys.
                int x = direction(event.getAxisValue(MotionEvent.AXIS_X));
                int y = direction(event.getAxisValue(MotionEvent.AXIS_Y));
                int hatX = direction(event.getAxisValue(MotionEvent.AXIS_HAT_X));
                int hatY = direction(event.getAxisValue(MotionEvent.AXIS_HAT_Y));
                if (x == 0 && hatX != 0) x = hatX;
                if (y == 0 && hatY != 0) y = hatY;
                physicalStick.set(x, y);
            }
        }
        return super.dispatchGenericMotionEvent(event);
    }

    private static boolean fromController(KeyEvent event) {
        int source = event.getSource();
        return (source & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (source & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
                || (KeyEvent.isGamepadButton(event.getKeyCode()) && event.getDeviceId() != KeyCharacterMap.VIRTUAL_KEYBOARD);
    }

    private static boolean isGamepad(InputDevice device) {
        if (device == null || device.isVirtual()) return false;
        int s = device.getSources();
        return (s & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (s & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    /** A stick or trigger pushed past half: a controller is in use (Auto hides the on-screen controls). */
    private static boolean pushed(MotionEvent e) {
        for (int axis : new int[] {MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
                MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER}) {
            if (Math.abs(e.getAxisValue(axis)) > 0.5f) return true;
        }
        return false;
    }

    /** The port's .gptk maps the left stick or the d-pad to keys (it uses gptokeyb for movement). */
    private boolean usesStickKeys() {
        return controls.hasAnalogKeys() || controls.mapped(KeyEvent.KEYCODE_DPAD_UP) != KeyEvent.KEYCODE_UNKNOWN;
    }

    private static int direction(float value) {
        return value <= -STICK_THRESHOLD ? -1 : value >= STICK_THRESHOLD ? 1 : 0;
    }

    /** A keyboard key, as a key event from the built-in virtual keyboard: Godot's input handler takes it as a key. */
    private void sendKey(int keyCode, boolean down) {
        long now = SystemClock.uptimeMillis();
        KeyEvent key = new KeyEvent(now, now, down ? KeyEvent.ACTION_DOWN : KeyEvent.ACTION_UP, keyCode, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
        super.dispatchKeyEvent(key);
    }

    /** The left_analog_* keys (or the d-pad keys) one stick holds, pressed and let go as its direction changes. */
    private final class StickKeys {
        private int x;  // -1, 0 or 1
        private int y;

        void set(int nx, int ny) {
            if (nx != x) {
                press(x, Controls.LEFT_ANALOG_LEFT, Controls.LEFT_ANALOG_RIGHT, false);
                press(nx, Controls.LEFT_ANALOG_LEFT, Controls.LEFT_ANALOG_RIGHT, true);
                x = nx;
            }
            if (ny != y) {
                press(y, Controls.LEFT_ANALOG_UP, Controls.LEFT_ANALOG_DOWN, false);
                press(ny, Controls.LEFT_ANALOG_UP, Controls.LEFT_ANALOG_DOWN, true);
                y = ny;
            }
        }

        private void press(int dir, String negative, String positive, boolean down) {
            if (dir == 0) return;
            int code = controls.analog(dir < 0 ? negative : positive);
            if (code != KeyEvent.KEYCODE_UNKNOWN && !KeyEvent.isGamepadButton(code)) sendKey(code, down);
        }
    }

    // --- controllers coming and going ---

    @Override
    public void onInputDeviceAdded(int deviceId) {}

    @Override
    public void onInputDeviceChanged(int deviceId) {}

    @Override
    public void onInputDeviceRemoved(int deviceId) {
        for (int id : InputDevice.getDeviceIds()) {
            if (isGamepad(InputDevice.getDevice(id))) return;
        }
        touchPad.setGamepad(false);  // the last one gone: Auto shows the on-screen controls again
    }

    /** A game's own key for its layout and settings: 16 hex digits from the package name. */
    private String titleId() {
        return String.format(java.util.Locale.ROOT, "%016X", (long) getPackageName().hashCode() & 0xffffffffL);
    }

    // --- the on-screen controller ---

    @Override
    public void onPadShown(boolean shown) {
        if (!engineStarted || shown == touchPadConnected) return;
        touchPadConnected = shown;
        onRender(() -> GodotLib.joyconnectionchanged(TOUCH_PAD, shown, shown ? TOUCH_PAD_NAME : ""));
    }

    @Override
    public void onPadButton(int keyCode, boolean down) {
        if (!engineStarted) return;
        if (touchPadConnected) {
            switch (keyCode) {
                case KeyEvent.KEYCODE_DPAD_LEFT: setHat(1, down); break;
                case KeyEvent.KEYCODE_DPAD_UP: setHat(2, down); break;
                case KeyEvent.KEYCODE_DPAD_RIGHT: setHat(4, down); break;
                case KeyEvent.KEYCODE_DPAD_DOWN: setHat(8, down); break;
                case KeyEvent.KEYCODE_BUTTON_L2: axis(AXIS_LEFT_TRIGGER, down ? 1f : 0f); break;
                case KeyEvent.KEYCODE_BUTTON_R2: axis(AXIS_RIGHT_TRIGGER, down ? 1f : 0f); break;
                default:
                    int button = GodotInputHandler.getGodotButton(keyCode);
                    onRender(() -> GodotLib.joybutton(TOUCH_PAD, button, down));
            }
        }
        // As a physical pad: a key the .gptk names for the button is pressed too.
        int key = controls.mapped(keyCode);
        if (key != KeyEvent.KEYCODE_UNKNOWN) sendKey(key, down);
    }

    private void setHat(int bit, boolean down) {
        hat = down ? hat | bit : hat & ~bit;
        int x = (hat & 4) != 0 ? 1 : (hat & 1) != 0 ? -1 : 0;
        int y = (hat & 8) != 0 ? 1 : (hat & 2) != 0 ? -1 : 0;
        onRender(() -> GodotLib.joyhat(TOUCH_PAD, x, y));
    }

    private void axis(int axis, float value) {
        onRender(() -> GodotLib.joyaxis(TOUCH_PAD, axis, value));
    }

    @Override
    public void onPadStick(int stick, float x, float y) {
        if (!engineStarted) return;
        if (touchPadConnected) {
            axis(stick * 2, x);
            axis(stick * 2 + 1, y);
        }
        if (stick == 0 && usesStickKeys()) touchStick.set(direction(x), direction(y));
    }

    @Override
    public void onGameTouch(int action, int pointerId, float x, float y) {
        View view = gameView();
        if (view != null) gameTouches.on(view, action, pointerId, x, y);
    }

    /** Godot's view: the SurfaceView it draws to, found under the content view whatever its version calls it. */
    private View gameView() {
        return findSurface(findViewById(android.R.id.content));
    }

    private static View findSurface(View v) {
        if (v instanceof SurfaceView) return v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View found = findSurface(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    @Override
    public void onPadMenu() {
        if (touchPad.editing() || menuOpen) return;
        menuOpen = true;
        touchInput.releaseAll();
        menu = PadMenu.show(this, touchPad, this);
    }

    @Override
    public void onMenuClosed() {
        menu = null;
        if (touchPad.editing()) return;  // the layout editor took over from the menu
        menuOpen = false;
    }

    @Override
    public void onQuit() {
        Log.i(TAG, "quit from the menu");
        finish();
    }
}
