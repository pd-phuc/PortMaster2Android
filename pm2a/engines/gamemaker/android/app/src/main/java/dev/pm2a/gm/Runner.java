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
    static native void nativePause();
    static native void nativeResume();
    public static native int nativeCreateVersionDSMap(int sdkInt, String release, String model, String device,
            String manufacturer, String cpuAbi, String cpuAbi2, String bootloader, String board, String version,
            String region, String versionName, boolean physicalKeyboard);
}
