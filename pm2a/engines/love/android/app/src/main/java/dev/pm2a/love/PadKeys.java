// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.love;

import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import org.libsdl.app.SDLActivity;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import dev.pm2a.input.Controls;

/**
 * The port's gptokeyb map (dev.pm2a.input.Controls, from assets/pm2a/controls.json): a pad button, a d-pad direction
 * or a left-stick direction also presses a keyboard key, as gptokeyb does beside LÖVE on PortMaster. The pad itself
 * still reaches LÖVE as a gamepad: gptokeyb does not hide it either. Keys go to SDL as Android key codes, which SDL
 * turns into its scancodes. A key held by more than one source (a stick and the d-pad naming the same key) is let go
 * when the last of them lets go.
 */
final class PadKeys {
    /** Stick past half way presses, back under a third lets go (no flicker on the diagonals). */
    private static final float PRESS = 0.5f, RELEASE = 0.35f;

    private final Controls controls;
    private final boolean stickKeys;
    private final Map<Integer, Integer> held = new HashMap<>();  // key code -> sources holding it
    /** Directions held, [up, down, left, right]: the physical left stick, the hat, the on-screen left stick. */
    private final boolean[] stick = new boolean[4], hat = new boolean[4], touchStick = new boolean[4];

    PadKeys(Controls controls) {
        this.controls = controls;
        // As on PortMaster: a stick presses keys only where the map names left_analog_* keys.
        this.stickKeys = controls.hasAnalogKeys();
    }

    static boolean fromPad(KeyEvent e) {
        int s = e.getSource();
        return (s & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (s & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    /** A button of a pad (a real one or the on-screen one). UI thread. */
    void button(int keyCode, boolean down) {
        int key = controls.mapped(keyCode);
        if (key != KeyEvent.KEYCODE_UNKNOWN) press(key, down);
    }

    /** A real pad's key event. UI thread. */
    void onKey(KeyEvent e) {
        if (!fromPad(e) || e.getRepeatCount() > 0) return;
        if (e.getAction() == KeyEvent.ACTION_DOWN) button(e.getKeyCode(), true);
        else if (e.getAction() == KeyEvent.ACTION_UP) button(e.getKeyCode(), false);
    }

    /** A real pad's left stick and hat. UI thread. */
    void onMotion(MotionEvent e) {
        if ((e.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK
                || e.getActionMasked() != MotionEvent.ACTION_MOVE) return;
        if (stickKeys) directions(stick, e.getAxisValue(MotionEvent.AXIS_X), e.getAxisValue(MotionEvent.AXIS_Y), true);
        directions(hat, e.getAxisValue(MotionEvent.AXIS_HAT_X), e.getAxisValue(MotionEvent.AXIS_HAT_Y), false);
    }

    /** The on-screen left stick, x and y in -1..1. UI thread. */
    void touchStick(float x, float y) {
        if (stickKeys) directions(touchStick, x, y, true);
    }

    private void directions(boolean[] s, float x, float y, boolean analog) {
        set(s, 0, y < -(s[0] ? RELEASE : PRESS), analog ? Controls.LEFT_ANALOG_UP : null, KeyEvent.KEYCODE_DPAD_UP);
        set(s, 1, y > (s[1] ? RELEASE : PRESS), analog ? Controls.LEFT_ANALOG_DOWN : null, KeyEvent.KEYCODE_DPAD_DOWN);
        set(s, 2, x < -(s[2] ? RELEASE : PRESS), analog ? Controls.LEFT_ANALOG_LEFT : null, KeyEvent.KEYCODE_DPAD_LEFT);
        set(s, 3, x > (s[3] ? RELEASE : PRESS), analog ? Controls.LEFT_ANALOG_RIGHT : null, KeyEvent.KEYCODE_DPAD_RIGHT);
    }

    private void set(boolean[] s, int i, boolean on, String analog, int dpad) {
        if (s[i] == on) return;
        s[i] = on;
        int key = analog != null ? controls.analog(analog) : controls.mapped(dpad);
        if (key != KeyEvent.KEYCODE_UNKNOWN) press(key, on);
    }

    /** Let go of every key (the game is left, or paused under the menu). UI thread. */
    void releaseAll() {
        for (Map.Entry<Integer, Integer> h : held.entrySet()) {
            if (h.getValue() > 0) SDLActivity.onNativeKeyUp(h.getKey());
        }
        held.clear();
        Arrays.fill(stick, false);
        Arrays.fill(hat, false);
        Arrays.fill(touchStick, false);
    }

    private void press(int key, boolean down) {
        int n = held.getOrDefault(key, 0);
        if (down) {
            held.put(key, n + 1);
            if (n == 0) SDLActivity.onNativeKeyDown(key);
        } else if (n > 0) {
            held.put(key, n - 1);
            if (n == 1) SDLActivity.onNativeKeyUp(key);
        }
    }
}
