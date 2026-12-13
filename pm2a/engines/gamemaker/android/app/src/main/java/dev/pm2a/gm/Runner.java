// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.gm;

/** The native side of the app shell (libpm2a_gm.so), which loads and drives the port's libyoyo.so. */
public final class Runner {
    static {
        System.loadLibrary("pm2a_gm");
    }

    private Runner() {}

    // Runner event codes. GUESS: taken to match the YoYo Android runner's own Java side (down = 0, up = 1; touch
    // down = 0, up = 1, move = 2); not yet checked on a device.
    public static final int KEY_DOWN = 0;
    public static final int KEY_UP = 1;
    public static final int TOUCH_DOWN = 0;
    public static final int TOUCH_UP = 1;
    public static final int TOUCH_MOVE = 2;

    private static volatile boolean exitRequested;

    /** Called by the runner (game_end, or the back action) through RunnerJNILib.MoveTaskToBack. */
    interface VibrationListener {
        void onVibration(int pad, float left, float right);
    }

    private static volatile VibrationListener vibrationListener;

    static void setVibrationListener(VibrationListener l) {
        vibrationListener = l;
    }

    /** gamepad_set_vibration(pad, left, right), from the runner thread (see nativeHookVibration). */
    static void onVibration(int pad, float left, float right) {
        VibrationListener l = vibrationListener;
        if (l != null) l.onVibration(pad, left, right);
    }

    public static void requestExit() {
        exitRequested = true;
    }

    static boolean exitRequested() {
        return exitRequested;
    }

    /** osType: the os_type value to force (gmloader.json force_platform), or below -1 to keep os_android. */
    static native boolean nativeLoad(ClassLoader loader, Class<?> runnerJniLib, double osType);
    static native void nativeStartup(String apkPath, String saveDir, String packageName, int sleepMargin);
    static native int nativeProcess(int width, int height, float refreshRate);
    static native boolean nativeCanFlip();
    static native void nativeKey(int type, int keyCode, int keyChar, int source);
    static native void nativeTouch(int type, int index, float x, float y);
    /** True when the runner takes gamepads natively (onGPDeviceAdded and friends); valid after nativeLoad. */
    static native boolean nativeHasGamepads();
    static native void nativeGamepadAdded(int deviceId, String name, String descriptor, int vendorId, int productId,
            int axisCount, int hatCount, int buttonMask);
    static native void nativeGamepadRemoved(int deviceId);
    static native void nativeGamepadsChanged();
    static native void nativeGamepadButton(int deviceId, int keyCode, boolean down);
    static native void nativeGamepadAxis(int deviceId, int axis, float value);
    static native void nativeGamepadHat(int deviceId, int hat, float x, float y);
    /** gmloader.json disable_depth and disable_extensions; call after nativeLoad, before nativeStartup. */
    static native void nativeApplyOptions(boolean disableDepth, boolean disableExtensions);
    /** Send gamepad_set_vibration to onVibration; call after nativeLoad. False when the runner could not be changed. */
    static native boolean nativeHookVibration();
    static native void nativePause();
    static native void nativeResume();
    public static native int nativeCreateVersionDSMap(int sdkInt, String release, String model, String device,
            String manufacturer, String cpuAbi, String cpuAbi2, String bootloader, String board, String version,
            String region, String versionName, boolean physicalKeyboard);
}
