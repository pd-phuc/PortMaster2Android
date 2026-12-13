// SPDX-License-Identifier: GPL-3.0-or-later
package org.libsdl.app;

/**
 * SDL's joystick handler with one more pad: this project's on-screen controller (dev.pm2a.love.VirtualPad), which no
 * InputDevice stands behind. SDL asks the handler for the pads when its joystick subsystem starts and every 3 s after
 * (pollInputDevices); the on-screen pad is announced there, after the real ones, the way a real pad would be, so SDL
 * adds it on its own thread with its joystick list ready. In this package because SDL's handler classes are
 * package-private.
 */
public final class Pm2aJoysticks extends SDLJoystickHandler_API19 {
    /** What the handler announces after each poll. */
    public interface Extra {
        /** Called on SDL's thread after the real pads are announced; `realAdded` if one was added just now. */
        void afterPoll(boolean realAdded);
    }

    private final Extra extra;
    private int realCount = 0;

    private Pm2aJoysticks(Extra extra) { this.extra = extra; }

    /** Put this handler in SDL's place. Call after SDLActivity.onCreate (which makes SDL's own). */
    public static void install(Extra extra) {
        SDLControllerManager.mJoystickHandler = new Pm2aJoysticks(extra);
    }

    @Override
    public void pollInputDevices() {
        super.pollInputDevices();
        int now = 0;
        for (int id : android.view.InputDevice.getDeviceIds()) {
            if (getJoystick(id) != null) now++;
        }
        boolean added = now > realCount;
        realCount = now;
        extra.afterPoll(added);
    }
}
