// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.gm;

import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.SparseArray;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Gamepads as gamepads, for runners that take them natively (GameMaker 2.3 and newer export onGPDeviceAdded,
 * onGPKeyDown/Up, onGPNativeAxis, onGPNativeHat, onGPDeviceRemoved and onGamepadChange). The runner builds an SDL-style
 * GUID from vendor, product, button mask and axis count and maps the pad with its SDL mapping database, so this class
 * reports a device the way SDL's Android backend does: the joystick axes in axis-id order (without the hat), one hat
 * when the device has AXIS_HAT_X, and SDL's button mask. Button events carry the Android key code; the runner converts
 * it (ConvertAndroidKeyCode). Argument order read from the runner's onGPDeviceAdded (6 Feet Under's libyoyo.so).
 */
final class Gamepads implements InputManager.InputDeviceListener, PadInput {
    private static final String TAG = "pm2a-gm";

    private static final class Pad {
        final int id;
        final int[] axes;
        final boolean hasHat;

        Pad(int id, int[] axes, boolean hasHat) {
            this.id = id;
            this.axes = axes;
            this.hasHat = hasHat;
        }
    }

    private final InputManager inputManager;
    private final RenderThread renderThread;
    private final boolean joystickDisabled;
    private final SparseArray<Pad> pads = new SparseArray<>();  // touched on the UI thread only

    // The on-screen controller, reported as an Xbox 360 pad (vendor 045e, product 028e) the way Android and SDL see
    // one: axes X, Y, Z, RZ, LTRIGGER, RTRIGGER, one hat for the d-pad, and its button mask, so the runner's SDL
    // mapping database knows it. GUESS: that the runner finds the mapping from these values, and that a device id
    // no real device has (Android numbers devices from 1 upward) is fine to it.
    private static final int VIRTUAL_AXES = 6;
    private static final int VIRTUAL_MASK = 1 | 1 << 1 | 1 << 2 | 1 << 3 | 1 << 4 | 1 << 6 | 1 << 7 | 1 << 8 | 1 << 9
            | 1 << 10;
    private boolean virtualOn;
    // The runner's pad numbers, as this class guesses it gives them: the lowest free number, in the order pads are
    // announced (GUESS). Android device id per number, -1 when free.
    private final int[] numbers = newNumbers();

    private static int[] newNumbers() {
        int[] n = new int[12];
        java.util.Arrays.fill(n, -1);
        return n;
    }

    private void takeNumber(int deviceId) {
        for (int i = 0; i < numbers.length; i++) {
            if (numbers[i] == -1) {
                numbers[i] = deviceId;
                return;
            }
        }
    }

    private void freeNumber(int deviceId) {
        for (int i = 0; i < numbers.length; i++) if (numbers[i] == deviceId) numbers[i] = -1;
    }

    @Override
    public int deviceAt(int pad) {
        return pad >= 0 && pad < numbers.length ? numbers[pad] : -1;
    }
    private int virtualHat;  // bit 0 up, 1 down, 2 left, 3 right

    Gamepads(InputManager inputManager, RenderThread renderThread, boolean joystickDisabled) {
        this.inputManager = inputManager;
        this.renderThread = renderThread;
        this.joystickDisabled = joystickDisabled;
    }

    /** Announce the pads already connected and follow changes. Call on the UI thread once the runner started. */
    @Override
    public void start() {
        for (int id : InputDevice.getDeviceIds()) onInputDeviceAdded(id);
        inputManager.registerInputDeviceListener(this, new Handler(Looper.getMainLooper()));
    }

    @Override
    public void stop() {
        inputManager.unregisterInputDeviceListener(this);
    }

    static boolean isGamepad(InputDevice device) {
        if (device == null || device.isVirtual()) return false;
        int sources = device.getSources();
        return (sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                || (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
    }

    @Override
    public void onInputDeviceAdded(int deviceId) {
        InputDevice device = InputDevice.getDevice(deviceId);
        if (!isGamepad(device) || pads.get(deviceId) != null) return;
        List<InputDevice.MotionRange> ranges = new ArrayList<>();
        boolean hasHat = false;
        for (InputDevice.MotionRange r : device.getMotionRanges()) {
            if ((r.getSource() & InputDevice.SOURCE_CLASS_JOYSTICK) == 0) continue;
            if (r.getAxis() == MotionEvent.AXIS_HAT_X || r.getAxis() == MotionEvent.AXIS_HAT_Y) {
                hasHat = true;
            } else {
                ranges.add(r);
            }
        }
        // As SDL: axis-id order, with AXIS_GAS and AXIS_BRAKE swapped so the left trigger comes first.
        Collections.sort(ranges, (a, b) -> Integer.compare(sortKey(a.getAxis()), sortKey(b.getAxis())));
        int[] axes = new int[ranges.size()];
        for (int i = 0; i < axes.length; i++) axes[i] = ranges.get(i).getAxis();
        // A real pad goes before the on-screen one, so pad 0 is the real pad once there is one.
        boolean virtual = virtualOn;
        if (virtual) virtualConnected(false);
        Pad pad = new Pad(deviceId, axes, hasHat);
        pads.put(deviceId, pad);
        takeNumber(deviceId);
        String name = device.getName();
        String descriptor = device.getDescriptor();
        int vendor = device.getVendorId();
        int product = device.getProductId();
        int buttonMask = buttonMask(device);
        int nhats = hasHat ? 1 : 0;
        Log.i(TAG, "gamepad " + deviceId + " \"" + name + "\": " + axes.length + " axes, " + nhats + " hats, buttons 0x"
                + Integer.toHexString(buttonMask));
        renderThread.post(() -> {
            Runner.nativeGamepadAdded(deviceId, name, descriptor, vendor, product, axes.length, nhats, buttonMask);
            Runner.nativeGamepadsChanged();
        });
        if (virtual) virtualConnected(true);
    }

    @Override
    public void onInputDeviceRemoved(int deviceId) {
        if (pads.get(deviceId) == null) return;
        pads.remove(deviceId);
        freeNumber(deviceId);
        renderThread.post(() -> {
            Runner.nativeGamepadRemoved(deviceId);
            Runner.nativeGamepadsChanged();
        });
    }

    @Override
    public void onInputDeviceChanged(int deviceId) {
        onInputDeviceRemoved(deviceId);
        onInputDeviceAdded(deviceId);
    }

    /** A button of a known pad: true if it was sent to the runner as a gamepad button. */
    @Override
    public boolean onKey(KeyEvent event) {
        Pad pad = pads.get(event.getDeviceId());
        if (pad == null) return false;
        int code = event.getKeyCode();
        if (!KeyEvent.isGamepadButton(code) && !isDpad(code)) return false;
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        renderThread.post(() -> Runner.nativeGamepadButton(pad.id, code, down));
        return true;
    }

    /** Stick, trigger and hat movement of a known pad: true if it was sent to the runner. */
    @Override
    public boolean onMotion(MotionEvent event) {
        Pad pad = pads.get(event.getDeviceId());
        if (pad == null) return false;
        float[] values = new float[pad.axes.length];
        for (int i = 0; i < values.length; i++) {
            values[i] = joystickDisabled ? 0f : event.getAxisValue(pad.axes[i]);
        }
        float hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X);
        float hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
        renderThread.post(() -> {
            for (int i = 0; i < values.length; i++) Runner.nativeGamepadAxis(pad.id, i, values[i]);
            if (pad.hasHat) Runner.nativeGamepadHat(pad.id, 0, hatX, hatY);
        });
        return true;
    }

    @Override
    public void virtualConnected(boolean connected) {
        if (connected == virtualOn) return;
        virtualOn = connected;
        if (connected) takeNumber(VIRTUAL_ID);
        else freeNumber(VIRTUAL_ID);
        virtualHat = 0;
        renderThread.post(() -> {
            if (connected) {
                Runner.nativeGamepadAdded(VIRTUAL_ID, "Xbox 360 Controller", "pm2a-touch-controls", 0x045e, 0x028e,
                        VIRTUAL_AXES, 1, VIRTUAL_MASK);
            } else {
                Runner.nativeGamepadRemoved(VIRTUAL_ID);
            }
            Runner.nativeGamepadsChanged();
        });
    }

    @Override
    public void virtualButton(int keyCode, boolean down) {
        if (!virtualOn) return;
        int bit = dpadBit(keyCode);
        if (bit != 0) {
            virtualHat = down ? virtualHat | bit : virtualHat & ~bit;
            float hx = (virtualHat & 8) != 0 ? 1f : (virtualHat & 4) != 0 ? -1f : 0f;
            float hy = (virtualHat & 2) != 0 ? 1f : (virtualHat & 1) != 0 ? -1f : 0f;
            renderThread.post(() -> Runner.nativeGamepadHat(VIRTUAL_ID, 0, hx, hy));
            return;
        }
        if (keyCode == KeyEvent.KEYCODE_BUTTON_L2 || keyCode == KeyEvent.KEYCODE_BUTTON_R2) {
            // Triggers are axes on this pad.
            int axis = keyCode == KeyEvent.KEYCODE_BUTTON_L2 ? 4 : 5;
            float value = down ? 1f : 0f;
            renderThread.post(() -> Runner.nativeGamepadAxis(VIRTUAL_ID, axis, value));
            return;
        }
        renderThread.post(() -> Runner.nativeGamepadButton(VIRTUAL_ID, keyCode, down));
    }

    @Override
    public void virtualStick(int stick, float x, float y) {
        if (!virtualOn) return;
        float vx = joystickDisabled ? 0f : x;
        float vy = joystickDisabled ? 0f : y;
        int axis = stick == 0 ? 0 : 2;  // X, Y for the left stick; Z, RZ for the right
        renderThread.post(() -> {
            Runner.nativeGamepadAxis(VIRTUAL_ID, axis, vx);
            Runner.nativeGamepadAxis(VIRTUAL_ID, axis + 1, vy);
        });
    }

    private static int dpadBit(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP: return 1;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 2;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 4;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 8;
            default: return 0;
        }
    }

    private static boolean isDpad(int code) {
        return code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                || code == KeyEvent.KEYCODE_DPAD_CENTER;
    }

    private static int sortKey(int axis) {
        if (axis == MotionEvent.AXIS_GAS) return MotionEvent.AXIS_BRAKE;
        if (axis == MotionEvent.AXIS_BRAKE) return MotionEvent.AXIS_GAS;
        return axis;
    }

    // SDL's button mask (SDLControllerManager.getButtonMask): which buttons the pad has, for the GUID.
    private static final int[] KEYS = {
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_BUTTON_START,
        KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR, KeyEvent.KEYCODE_BUTTON_L1,
        KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_C, KeyEvent.KEYCODE_BUTTON_Z,
    };
    private static final int[] MASKS = {
        1, 1 << 1, 1 << 2, 1 << 3, 1 << 4, 1 << 4, 1 << 5, 1 << 6, 1 << 7, 1 << 8, 1 << 9, 1 << 10, 1 << 11, 1 << 12,
        1 << 13, 1 << 14, 1 << 4, 1, 1 << 15, 1 << 16, 1 << 17, 1 << 18,
    };

    private static int buttonMask(InputDevice device) {
        boolean[] has = device.hasKeys(KEYS);
        int mask = 0;
        for (int i = 0; i < KEYS.length; i++) if (has[i]) mask |= MASKS[i];
        return mask;
    }
}
