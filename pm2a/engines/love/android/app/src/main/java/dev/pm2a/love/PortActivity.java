// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.love;

import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

import java.util.Iterator;

import org.json.JSONObject;
import org.libsdl.app.Pm2aJoysticks;
import org.libsdl.app.SDLActivity;

import dev.pm2a.input.Controls;
import dev.pm2a.input.PadMenu;
import dev.pm2a.input.PictureFit;
import dev.pm2a.input.TouchControls;
import dev.pm2a.input.TouchInput;

/**
 * A PortMaster LÖVE port as an Android app: LÖVE for Android's own activity (org.love2d.android.GameActivity, which
 * runs assets/game.love), with this project's input on top:
 *
 * - the port's gptokeyb map (PadKeys): pad buttons and sticks also press the keys the port's .ini or .gptk names,
 * - the shared on-screen controller (dev.pm2a.input.TouchControls) over the game, reaching LÖVE as one more gamepad
 *   (VirtualPad) and pressing the same keys; touches on no control reach LÖVE as touches (and SDL's mouse),
 * - the environment variables the port's script exported for the game (os.getenv),
 * - no accelerometer joystick: PortMaster games take the first joystick as their pad, and on a handheld running
 *   Linux there is no accelerometer in that list.
 */
public final class PortActivity extends org.love2d.android.GameActivity
        implements TouchInput.Listener, PadMenu.Host, InputManager.InputDeviceListener {
    private static final String TAG = "pm2a";
    /** The touch device id the on-screen layer reports game touches with (the layer takes every touch). */
    private static final int TOUCH_ID = 1;

    private Controls controls;
    private PadKeys keys;
    private final VirtualPad virtualPad = new VirtualPad();
    private TouchInput touchInput;
    private TouchControls touchPad;
    private android.app.AlertDialog menu;
    private boolean menuOpen;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (mBrokenLibraries) return;  // SDL has shown its own error
        // An environment variable outranks the hint LÖVE sets from conf.lua (SDL_SetHintWithPriority).
        SDLActivity.nativeSetenv("SDL_ACCELEROMETER_AS_JOYSTICK", "0");
        setPortEnv();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        controls = Controls.load(getAssets());
        keys = new PadKeys(controls);
        Pm2aJoysticks.install(virtualPad);

        touchInput = new TouchInput(this);
        touchPad = new TouchControls(this, touchInput);
        touchPad.setGame(titleId());
        // LÖVE's window is the whole screen and the game scales itself: the whole view is its touchscreen.
        touchPad.setPicture(true, PictureFit.SIZE_MAX);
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
        mLayout.addView(touchPad, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        ((InputManager) getSystemService(INPUT_SERVICE)).registerInputDeviceListener(this, null);
        if (physicalPadConnected()) touchPad.setGamepad(true);
        Log.i(TAG, "PortActivity started");
    }

    /** What the port's launch script exported for the game (port.json "env", read by the packer), for os.getenv. */
    private void setPortEnv() {
        try {
            JSONObject env = Controls.readJson(getAssets(), "pm2a/port.json").optJSONObject("env");
            if (env == null) return;
            for (Iterator<String> it = env.keys(); it.hasNext(); ) {
                String name = it.next();
                SDLActivity.nativeSetenv(name, env.getString(name));
            }
        } catch (Exception e) {
            Log.w(TAG, "port.json: no env", e);
        }
    }

    @Override
    protected void onDestroy() {
        if (!mBrokenLibraries) {
            ((InputManager) getSystemService(INPUT_SERVICE)).unregisterInputDeviceListener(this);
        }
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        if (keys != null) keys.releaseAll();
        if (touchInput != null) touchInput.releaseAll();
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        View decor = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = decor.getWindowInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    // --- the device's own pads: SDL takes them as gamepads; this adds the port's keys ---

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (keys == null) return super.dispatchKeyEvent(event);
        int code = event.getKeyCode();
        if (touchPad.editing() && (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B)) {
            if (event.getAction() == KeyEvent.ACTION_UP) touchPad.endEditLayout();
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && isGamepad(event.getDevice())) touchPad.setGamepad(true);
        keys.onKey(event);
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (keys != null) {
            if (isGamepad(event.getDevice()) && pushed(event)) touchPad.setGamepad(true);
            keys.onMotion(event);
        }
        return super.dispatchGenericMotionEvent(event);
    }

    static boolean isGamepad(InputDevice device) {
        if (device == null || device.isVirtual()) return false;
        int sources = device.getSources();
        return (sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    private static boolean physicalPadConnected() {
        for (int id : InputDevice.getDeviceIds()) {
            if (isGamepad(InputDevice.getDevice(id))) return true;
        }
        return false;
    }

    private static boolean pushed(MotionEvent e) {
        for (int axis : new int[] {MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
                MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER}) {
            if (Math.abs(e.getAxisValue(axis)) > 0.5f) return true;
        }
        return false;
    }

    @Override
    public void onInputDeviceAdded(int deviceId) {}

    @Override
    public void onInputDeviceChanged(int deviceId) {}

    @Override
    public void onInputDeviceRemoved(int deviceId) {
        // The last pad gone: Auto shows the on-screen controls again.
        if (!physicalPadConnected()) touchPad.setGamepad(false);
    }

    /** A game's own key for its layout and settings: 16 hex digits from the package name. */
    private String titleId() {
        return String.format(java.util.Locale.ROOT, "%016X", (long) getPackageName().hashCode() & 0xffffffffL);
    }

    // --- the on-screen controller ---

    @Override
    public void onPadButton(int keyCode, boolean down) {
        virtualPad.button(keyCode, down);
        keys.button(keyCode, down);
    }

    @Override
    public void onPadStick(int stick, float x, float y) {
        virtualPad.stick(stick, x, y);
        if (stick == 0) keys.touchStick(x, y);
    }

    @Override
    public void onGameTouch(int action, int pointerId, float x, float y) {
        int w = touchPad.getWidth(), h = touchPad.getHeight();
        if (w <= 0 || h <= 0) return;
        // SDL takes touches as MotionEvent actions (TOUCH_DOWN/UP/MOVE are ACTION_DOWN/UP/MOVE), x and y in 0..1.
        int sdlAction = action == TouchInput.TOUCH_DOWN ? MotionEvent.ACTION_DOWN
                : action == TouchInput.TOUCH_UP ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
        float nx = Math.max(0f, Math.min(1f, x / w)), ny = Math.max(0f, Math.min(1f, y / h));
        SDLActivity.onNativeTouch(TOUCH_ID, pointerId, sdlAction, nx, ny, action == TouchInput.TOUCH_UP ? 0f : 1f);
    }

    @Override
    public void onPadShown(boolean shown) {
        virtualPad.setConnected(shown);
    }

    @Override
    public void onPadMenu() {
        if (touchPad.editing() || menuOpen) return;
        menuOpen = true;
        touchInput.releaseAll();
        keys.releaseAll();
        // The dialog takes the window's focus, and SDL pauses LÖVE when its window loses focus.
        menu = PadMenu.show(this, touchPad, this);
    }

    @Override
    public void onMenuClosed() {
        menu = null;
        if (touchPad.editing()) return;  // the layout editor took over from the menu
        menuOpen = false;
        hideSystemBars();
    }

    @Override
    public void onQuit() {
        // As LÖVE's own quit: SDL sends love.quit, LÖVE ends, SDLActivity finishes the activity.
        SDLActivity.nativeSendQuit();
    }
}
