// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.gm;

import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

/**
 * Gamepads for runners older than GameMaker 2.3, which have no onGP* exports and instead poll Java each frame through
 * RunnerJNILib: GamepadsCount()I, GamepadConnected(I)Z, GamepadDescription(I)String, GamepadButtonValues(I)[F,
 * GamepadAxesValues(I)[F and GamepadGMLMapping(II)I (names and signatures read from Super Crate Box's runner, whose
 * GamepadInitM looks them up). SetupGMLMappings asks GamepadGMLMapping(slot, c) for each GML constant c from gp_face1
 * (32769) to gp_axisrv (32788) and keeps the answers. GUESS, not yet seen working: the answer is the index of that
 * control in the button or axis array; here the arrays are in GML order (16 buttons gp_face1..gp_padr, 4 axes
 * gp_axislh..gp_axisrv), so the answer is c - 32769 for buttons and c - 32785 for axes.
 *
 * State is written on the UI thread and read on the runner thread: each slot's arrays are replaced, never changed in
 * place, so a read sees one whole frame of input.
 */
public final class LegacyGamepads implements InputManager.InputDeviceListener, PadInput {
    static final int SLOTS = 4;
    private static final int GP_FACE1 = 32769;
    private static final int GP_AXISLH = 32785;
    private static final int GP_AXISRV = 32788;
    private static final int BUTTONS = 16;
    private static final int AXES = 4;
    private static final float TRIGGER_THRESHOLD = 0.5f;

    // Android key code -> GML button index (gp_face1 = 0 ... gp_padr = 15).
    private static final int[][] KEY_TO_BUTTON = {
        {KeyEvent.KEYCODE_BUTTON_A, 0}, {KeyEvent.KEYCODE_BUTTON_B, 1}, {KeyEvent.KEYCODE_BUTTON_X, 2},
        {KeyEvent.KEYCODE_BUTTON_Y, 3}, {KeyEvent.KEYCODE_BUTTON_L1, 4}, {KeyEvent.KEYCODE_BUTTON_R1, 5},
        {KeyEvent.KEYCODE_BUTTON_L2, 6}, {KeyEvent.KEYCODE_BUTTON_R2, 7}, {KeyEvent.KEYCODE_BUTTON_SELECT, 8},
        {KeyEvent.KEYCODE_BACK, 8}, {KeyEvent.KEYCODE_BUTTON_START, 9}, {KeyEvent.KEYCODE_BUTTON_THUMBL, 10},
        {KeyEvent.KEYCODE_BUTTON_THUMBR, 11}, {KeyEvent.KEYCODE_DPAD_UP, 12}, {KeyEvent.KEYCODE_DPAD_DOWN, 13},
        {KeyEvent.KEYCODE_DPAD_LEFT, 14}, {KeyEvent.KEYCODE_DPAD_RIGHT, 15},
    };

    private static final int[] deviceIds = new int[SLOTS];
    private static final String[] names = new String[SLOTS];
    private static volatile float[][] buttons = new float[SLOTS][];
    private static volatile float[][] axes = new float[SLOTS][];
    // Buttons held by key events and by the hat / triggers, kept apart so one does not release the other.
    private static final boolean[][] keyHeld = new boolean[SLOTS][BUTTONS];
    private static final boolean[][] motionHeld = new boolean[SLOTS][BUTTONS];

    private final InputManager inputManager;
    private final boolean joystickDisabled;

    LegacyGamepads(InputManager inputManager, boolean joystickDisabled) {
        this.inputManager = inputManager;
        this.joystickDisabled = joystickDisabled;
        for (int i = 0; i < SLOTS; i++) deviceIds[i] = -1;
    }

    @Override
    public void start() {
        for (int id : InputDevice.getDeviceIds()) onInputDeviceAdded(id);
        inputManager.registerInputDeviceListener(this, new Handler(Looper.getMainLooper()));
    }

    @Override
    public void stop() {
        inputManager.unregisterInputDeviceListener(this);
    }

    // --- read by the runner, through RunnerJNILib ---

    public static int count() {
        return SLOTS;
    }

    public static boolean connected(int slot) {
        return slot >= 0 && slot < SLOTS && buttons[slot] != null;
    }

    public static String description(int slot) {
        return connected(slot) && names[slot] != null ? names[slot] : "";
    }

    public static float[] buttonValues(int slot) {
        float[] b = connected(slot) ? buttons[slot] : null;
        return b != null ? b : new float[BUTTONS];
    }

    public static float[] axesValues(int slot) {
        float[] a = slot >= 0 && slot < SLOTS ? axes[slot] : null;
        return a != null ? a : new float[AXES];
    }

    public static int gmlMapping(int slot, int constant) {
        if (constant >= GP_FACE1 && constant < GP_AXISLH) return constant - GP_FACE1;
        if (constant >= GP_AXISLH && constant <= GP_AXISRV) return constant - GP_AXISLH;
        return -1;
    }

    // --- written on the UI thread ---

    private static int slotOf(int deviceId) {
        for (int i = 0; i < SLOTS; i++) if (deviceIds[i] == deviceId) return i;
        return -1;
    }

    @Override
    public void onInputDeviceAdded(int deviceId) {
        InputDevice device = InputDevice.getDevice(deviceId);
        if (!Gamepads.isGamepad(device) || slotOf(deviceId) >= 0) return;
        // A real pad goes before the on-screen one, so pad 0 is the real pad once there is one.
        int virtual = slotOf(VIRTUAL_ID);
        if (virtual >= 0) virtualConnected(false);
        int slot = slotOf(-1);
        if (slot < 0) return;
        deviceIds[slot] = deviceId;
        names[slot] = device.getName();
        axes[slot] = new float[AXES];
        buttons[slot] = new float[BUTTONS];
        if (virtual >= 0) virtualConnected(true);
    }

    @Override
    public void onInputDeviceRemoved(int deviceId) {
        int slot = slotOf(deviceId);
        if (slot >= 0) freeSlot(slot);
    }

    private static void freeSlot(int slot) {
        deviceIds[slot] = -1;
        buttons[slot] = null;
        axes[slot] = null;
        java.util.Arrays.fill(keyHeld[slot], false);
        java.util.Arrays.fill(motionHeld[slot], false);
    }

    @Override
    public void onInputDeviceChanged(int deviceId) {}

    /** A button of a known pad: true if it was taken. */
    @Override
    public boolean onKey(KeyEvent event) {
        int slot = slotOf(event.getDeviceId());
        if (slot < 0) return false;
        int button = buttonOf(event.getKeyCode());
        if (button < 0) return false;
        keyHeld[slot][button] = event.getAction() == KeyEvent.ACTION_DOWN;
        publishButtons(slot);
        return true;
    }

    /** Sticks, triggers and hat of a known pad: true if it was taken. */
    @Override
    public boolean onMotion(MotionEvent event) {
        int slot = slotOf(event.getDeviceId());
        if (slot < 0) return false;
        float[] a = new float[AXES];
        if (!joystickDisabled) {
            a[0] = event.getAxisValue(MotionEvent.AXIS_X);
            a[1] = event.getAxisValue(MotionEvent.AXIS_Y);
            a[2] = event.getAxisValue(MotionEvent.AXIS_Z);
            a[3] = event.getAxisValue(MotionEvent.AXIS_RZ);
        }
        axes[slot] = a;
        float hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X);
        float hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
        float lt = Math.max(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE));
        float rt = Math.max(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS));
        boolean[] m = motionHeld[slot];
        m[6] = lt > TRIGGER_THRESHOLD;
        m[7] = rt > TRIGGER_THRESHOLD;
        m[12] = hatY < -0.5f;
        m[13] = hatY > 0.5f;
        m[14] = hatX < -0.5f;
        m[15] = hatX > 0.5f;
        publishButtons(slot);
        return true;
    }

    // --- the on-screen controller, as one more pad ---

    @Override
    public int deviceAt(int pad) {
        return pad >= 0 && pad < SLOTS ? deviceIds[pad] : -1;
    }

    @Override
    public void virtualConnected(boolean connected) {
        int slot = slotOf(VIRTUAL_ID);
        if (connected == (slot >= 0)) return;
        if (!connected) {
            freeSlot(slot);
            return;
        }
        slot = slotOf(-1);
        if (slot < 0) return;
        deviceIds[slot] = VIRTUAL_ID;
        names[slot] = "Touch controls";
        axes[slot] = new float[AXES];
        buttons[slot] = new float[BUTTONS];
    }

    @Override
    public void virtualButton(int keyCode, boolean down) {
        int slot = slotOf(VIRTUAL_ID);
        int button = buttonOf(keyCode);
        if (slot < 0 || button < 0) return;
        keyHeld[slot][button] = down;
        publishButtons(slot);
    }

    @Override
    public void virtualStick(int stick, float x, float y) {
        int slot = slotOf(VIRTUAL_ID);
        if (slot < 0 || axes[slot] == null) return;
        float[] a = axes[slot].clone();
        a[2 * stick] = joystickDisabled ? 0f : x;
        a[2 * stick + 1] = joystickDisabled ? 0f : y;
        axes[slot] = a;
    }

    private static int buttonOf(int keyCode) {
        for (int[] pair : KEY_TO_BUTTON) if (pair[0] == keyCode) return pair[1];
        return -1;
    }

    private static void publishButtons(int slot) {
        float[] b = new float[BUTTONS];
        for (int i = 0; i < BUTTONS; i++) b[i] = keyHeld[slot][i] || motionHeld[slot][i] ? 1f : 0f;
        buttons[slot] = b;
    }
}
