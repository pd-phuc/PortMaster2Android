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
}
