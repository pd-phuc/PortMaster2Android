// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.love;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;

import org.libsdl.app.Pm2aJoysticks;
import org.libsdl.app.SDLControllerManager;

/**
 * The on-screen controller as one more SDL joystick, which LÖVE sees as a gamepad (love.joystick, love.gamepadpressed).
 *
 * It is announced to SDL the way SDL's Java side announces a real Android pad (nativeAddJoystick), with a device id no
 * InputDevice has. SDL makes a gamepad mapping for it from the button and axis masks given here
 * (SDL_CreateMappingForAndroidController): A/B/X/Y, Back, Start, L1/R1, the d-pad as buttons, and six axes in SDL's
 * order: left x/y, right x/y, left and right trigger. Buttons go in as Android key codes, which SDL numbers the same way
 * for every Android pad. The first announcement waits for SDL's joystick subsystem (Pm2aJoysticks calls afterPoll from
 * each poll, SDL's first at its start, then every 3 s); it is kept after the real pads, and moved behind a real pad that comes later, so a game that takes
 * the first joystick gets the real one.
 */
final class VirtualPad implements Pm2aJoysticks.Extra {
    private static final String TAG = "pm2a";
    /** No real InputDevice has this id (they count up from small numbers). */
    static final int DEVICE_ID = 0x7000;

    // SDL_GameControllerButton bits: A 0, B 1, X 2, Y 3, BACK 4, START 6, LEFTSHOULDER 9, RIGHTSHOULDER 10,
    // DPAD_UP 11, DPAD_DOWN 12, DPAD_LEFT 13, DPAD_RIGHT 14.
    private static final int BUTTON_MASK = (1 | 2 | 4 | 8 | 16 | 64 | 512 | 1024 | 2048 | 4096 | 8192 | 16384);
    private static final int AXES = 6, AXIS_MASK = 0x3f;
    private static final int AXIS_LT = 4, AXIS_RT = 5;

    // All on the UI thread, so no lock of ours is ever held while SDL takes its joystick lock.
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean wanted;      // the controls are shown
    private boolean sdlReady;    // SDL's joystick subsystem has polled once
    private boolean added;       // SDL has it now

    /** The controls were shown or hidden. UI thread. */
    void setConnected(boolean on) {
        wanted = on;
        if (sdlReady) sync(false);
    }

    /** SDL's thread, from its poll (which holds SDL's joystick lock): hand over to the UI thread. */
    @Override
    public void afterPoll(boolean realAdded) {
        ui.post(() -> {
            sdlReady = true;
            sync(realAdded);
        });
    }

    private void sync(boolean realAdded) {
        if (added && (!wanted || realAdded)) {
            SDLControllerManager.nativeRemoveJoystick(DEVICE_ID);
            added = false;
        }
        if (wanted && !added) {
            SDLControllerManager.nativeAddJoystick(DEVICE_ID, "PM2A on-screen controller", "pm2a-touch", 0, 0, false,
                    BUTTON_MASK, AXES, AXIS_MASK, 0, 0);
            added = true;
            // Axes start at 0, which is a half-pressed trigger: let go of both.
            SDLControllerManager.onNativeJoy(DEVICE_ID, AXIS_LT, -1f);
            SDLControllerManager.onNativeJoy(DEVICE_ID, AXIS_RT, -1f);
            Log.i(TAG, "on-screen controller connected as SDL joystick " + DEVICE_ID);
        }
    }

    /** A button: KEYCODE_BUTTON_* or KEYCODE_DPAD_*. L2 and R2 are the triggers' axes. UI thread. */
    void button(int keyCode, boolean down) {
        if (!added) return;
        if (keyCode == KeyEvent.KEYCODE_BUTTON_L2 || keyCode == KeyEvent.KEYCODE_BUTTON_R2) {
            // A trigger axis runs -1 (let go) .. 1 (pressed); SDL maps that to 0 .. 32767.
            SDLControllerManager.onNativeJoy(DEVICE_ID, keyCode == KeyEvent.KEYCODE_BUTTON_L2 ? AXIS_LT : AXIS_RT,
                    down ? 1f : -1f);
            return;
        }
        if (down) SDLControllerManager.onNativePadDown(DEVICE_ID, keyCode);
        else SDLControllerManager.onNativePadUp(DEVICE_ID, keyCode);
    }

    /** A stick: 0 left, 1 right; x and y in -1..1, y down. UI thread. */
    void stick(int stick, float x, float y) {
        if (!added) return;
        SDLControllerManager.onNativeJoy(DEVICE_ID, stick * 2, x);
        SDLControllerManager.onNativeJoy(DEVICE_ID, stick * 2 + 1, y);
    }
}
