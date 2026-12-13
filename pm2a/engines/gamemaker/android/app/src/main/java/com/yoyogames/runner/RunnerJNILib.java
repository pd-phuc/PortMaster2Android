// SPDX-License-Identifier: GPL-3.0-or-later
package com.yoyogames.runner;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

import dev.pm2a.gm.Runner;
import dev.pm2a.gm.LegacyGamepads;

import java.util.Locale;

/**
 * The Java side a GameMaker Android runner (libyoyo.so) calls back into. The runner finds this class by name, reads
 * {@link #ms_context}, and looks up static methods by name and signature. Only the callbacks a port needs to run are
 * here; the runner also looks up ads, achievements, cloud, IAP and the like, which the JNI shim (jni_shim.cpp) answers
 * with default values. This is not YoYo Games' class: it is written for this app, after the names and signatures the
 * runner asks for.
 */
public final class RunnerJNILib {
    private static final String TAG = "pm2a-gm";

    /** Read by the runner through GetStaticFieldID("ms_context", "Landroid/content/Context;"). */
    public static Context ms_context;

    private RunnerJNILib() {}

    public static int OsGetInfo() {
        String abi = Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "arm64-v8a";
        return Runner.nativeCreateVersionDSMap(Build.VERSION.SDK_INT, Build.VERSION.RELEASE, Build.MODEL, Build.DEVICE,
                Build.MANUFACTURER, abi, "", Build.BOOTLOADER, Build.BOARD, Build.VERSION.RELEASE,
                Locale.getDefault().getCountry(), "1.0", false);
    }

    public static void MoveTaskToBack() {
        Runner.requestExit();
    }

    public static void ShowMessage(String message) {
        Log.i(TAG, "show_message: " + message);
    }

    public static void OpenURL(String url) {
        Context context = ms_context;
        if (context == null) return;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
        } catch (RuntimeException e) {
            Log.w(TAG, "url_open failed: " + url, e);
        }
    }

    public static String GetUDID() {
        return "";
    }

    // Gamepads for runners older than GameMaker 2.3, which poll them (dev.pm2a.gm.LegacyGamepads).

    public static int GamepadsCount() {
        return LegacyGamepads.count();
    }

    public static boolean GamepadConnected(int slot) {
        return LegacyGamepads.connected(slot);
    }

    public static String GamepadDescription(int slot) {
        return LegacyGamepads.description(slot);
    }

    public static float[] GamepadButtonValues(int slot) {
        return LegacyGamepads.buttonValues(slot);
    }

    public static float[] GamepadAxesValues(int slot) {
        return LegacyGamepads.axesValues(slot);
    }

    public static int GamepadGMLMapping(int slot, int constant) {
        return LegacyGamepads.gmlMapping(slot, constant);
    }
}
