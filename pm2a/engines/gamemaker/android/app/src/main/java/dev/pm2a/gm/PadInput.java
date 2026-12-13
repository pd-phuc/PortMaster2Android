// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.gm;

import android.view.KeyEvent;
import android.view.MotionEvent;

/** How the device's gamepads reach the runner: pushed (Gamepads, 2.3+ runners) or polled (LegacyGamepads). */
interface PadInput {
    /** Follow connected pads. UI thread, once the runner has started. */
    void start();

    void stop();

    /** A button of a pad this follows: true if it was taken as a gamepad button. UI thread. */
    boolean onKey(KeyEvent event);

    /** Stick, trigger or hat movement of a pad this follows: true if it was taken. UI thread. */
    boolean onMotion(MotionEvent event);

    /** The Android device id of the runner's pad number `pad`, VIRTUAL_ID for the on-screen controller, -1 for none. */
    int deviceAt(int pad);

    /** Android's id for the on-screen controller, which no real device has. */
    int VIRTUAL_ID = 0x7000;

    /** The on-screen controller (VirtualPad) came or went, as one more pad. UI thread. */
    void virtualConnected(boolean connected);

    /** A button of the on-screen controller: an Android key code (KEYCODE_BUTTON_*, KEYCODE_DPAD_*). UI thread. */
    void virtualButton(int keyCode, boolean down);

    /** An on-screen stick (0 left, 1 right), x and y in -1..1. UI thread. */
    void virtualStick(int stick, float x, float y);
}
