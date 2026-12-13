// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.gm;

import android.content.Context;
import android.os.Build;
import android.os.CombinedVibration;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.InputDevice;

/**
 * gamepad_set_vibration on Android: as gmloader, the two motor strengths (0..1) are multiplied by rumble_scale,
 * clamped, and held for up to 10 seconds or until the game changes them. A pad with two motors gets left and right
 * apart (Android 12+); otherwise the stronger one. The on-screen controller vibrates the phone itself.
 */
final class Rumble implements Runner.VibrationListener {
    private static final long HOLD_MS = 10_000;  // as gmloader

    private final Context context;
    private final float scale;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile PadInput pads;
    private final float[][] last = new float[16][];  // per pad number, what it is vibrating with now (UI thread)

    Rumble(Context context, double rumbleScale) {
        this.context = context;
        this.scale = rumbleScale > 0 ? (float) rumbleScale : 1f;
    }

    void setPads(PadInput pads) {
        this.pads = pads;
    }

    @Override
    public void onVibration(int pad, float left, float right) {
        float l = clamp(left * scale);
        float r = clamp(right * scale);
        ui.post(() -> apply(pad, l, r));
    }

    /** Stop every motor (pause, quit). */
    void stopAll() {
        ui.post(() -> {
            for (int i = 0; i < last.length; i++) {
                if (last[i] != null) apply(i, 0, 0);
            }
        });
    }

    private static float clamp(float v) {
        return v < 0 ? 0 : v > 1 ? 1 : v;
    }

    private void apply(int pad, float l, float r) {
        if (pad < 0 || pad >= last.length) return;
        float[] was = last[pad];
        if (was != null ? was[0] == l && was[1] == r : l == 0 && r == 0) return;  // games call it every step
        PadInput p = pads;
        int device = p == null ? -1 : p.deviceAt(pad);
        boolean off = l == 0 && r == 0;
        last[pad] = off ? null : new float[] {l, r};
        if (device == PadInput.VIRTUAL_ID || (device == -1 && pad == 0)) {
            vibrate(phoneVibrator(), Math.max(l, r));
            return;
        }
        InputDevice d = InputDevice.getDevice(device);
        if (d == null) return;
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager vm = d.getVibratorManager();
            int[] ids = vm.getVibratorIds();
            if (ids.length >= 2) {
                if (off) {
                    vm.cancel();
                    return;
                }
                CombinedVibration.ParallelCombination both = CombinedVibration.startParallel();
                if (l > 0) both.addVibrator(ids[0], effect(vm.getVibrator(ids[0]), l));
                if (r > 0) both.addVibrator(ids[1], effect(vm.getVibrator(ids[1]), r));
                vm.vibrate(both.combine());
                return;
            }
        }
        vibrate(d.getVibrator(), Math.max(l, r));
    }

    @SuppressWarnings("deprecation")
    private Vibrator phoneVibrator() {
        return (Vibrator) context.getSystemService(Context.VIBRATOR_SERVICE);
    }

    private static VibrationEffect effect(Vibrator v, float strength) {
        int amplitude = v.hasAmplitudeControl() ? Math.max(1, Math.round(strength * 255))
                : VibrationEffect.DEFAULT_AMPLITUDE;
        return VibrationEffect.createOneShot(HOLD_MS, amplitude);
    }

    private static void vibrate(Vibrator v, float strength) {
        if (v == null || !v.hasVibrator()) return;
        if (strength <= 0) {
            v.cancel();
        } else {
            v.vibrate(effect(v, strength));
        }
    }
}
