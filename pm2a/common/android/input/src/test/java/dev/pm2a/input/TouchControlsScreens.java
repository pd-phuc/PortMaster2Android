// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.input;

import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Draws the on-screen controller over a made-up game scene in its main states and saves each as a PNG (to the folder
 * in the pm2a.screens system property, build/touch-controls from Gradle), and checks the events it reports.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "w800dp-h360dp-land-xxhdpi")
public class TouchControlsScreens {
    private static final int W = 2400;  // a phone in landscape
    private static final int H = 1080;

    private final List<String> events = new ArrayList<>();
    private Activity activity;

    private final TouchInput.Listener listener = new TouchInput.Listener() {
        @Override
        public void onPadButton(int keyCode, boolean down) {
            events.add(key(keyCode, down));
        }

        @Override
        public void onPadStick(int stick, float x, float y) {
            events.add(String.format(java.util.Locale.ROOT, "stick%d %.2f %.2f", stick, x, y));
        }

        @Override
        public void onGameTouch(int action, int pointerId, float x, float y) {
            events.add("touch " + action);
        }

        @Override
        public void onPadShown(boolean shown) {
            events.add(shown ? "shown" : "hidden");
        }

        @Override
        public void onPadMenu() {
            events.add("menu");
        }
    };

    // KeyEvent.keyCodeToString gives bare numbers under Robolectric, so events name keys by number.
    private static String key(int keyCode, boolean down) {
        return keyCode + (down ? " down" : " up");
    }

    @Before
    public void setUp() {
        activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.getSharedPreferences("pm2a_touch_controls", 0).edit().clear().commit();
    }

    private TouchControls pad(int w, int h) {
        TouchControls pad = new TouchControls(activity, new TouchInput(listener));
        pad.setGame("0123456789ABCDEF");
        pad.setPicture(true, PictureFit.SIZE_MAX);
        pad.onSwitch = listener::onPadShown;
        pad.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        pad.layout(0, 0, w, h);
        return pad;
    }

    private static void scene(Canvas c, int w, int h) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h, 0xFF4A6FA5, 0xFF9BC4E2, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
        p.setColor(0xFF5B8C3A);
        c.drawRect(0, h * 0.78f, w, h, p);
        p.setColor(0xFF8B5A2B);
        for (int i = 0; i < 6; i++) c.drawRect(w * (0.3f + i * 0.07f), h * 0.6f, w * (0.36f + i * 0.07f), h * 0.66f, p);
        p.setColor(0xFFE8C547);
        c.drawCircle(w * 0.5f, h * 0.7f, h * 0.05f, p);
        p.setColor(Color.WHITE);
        p.setTextSize(h * 0.05f);
        c.drawText("SCORE 004200", w * 0.3f, h * 0.08f, p);
    }

    private static File save(Bitmap b, String name) throws IOException {
        File dir = new File(System.getProperty("pm2a.screens", "build/touch-controls"));
        dir.mkdirs();
        File f = new File(dir, name + ".png");
        try (FileOutputStream out = new FileOutputStream(f)) {
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        return f;
    }

    private static File shot(TouchControls pad, String name) throws IOException {
        Bitmap b = Bitmap.createBitmap(pad.getWidth(), pad.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        scene(c, pad.getWidth(), pad.getHeight());
        pad.draw(c);
        return save(b, name);
    }

    private static void touch(TouchControls pad, int action, int index, float[][] points) {
        int n = points.length;
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[n];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[n];
        for (int i = 0; i < n; i++) {
            props[i] = new MotionEvent.PointerProperties();
            props[i].id = i;
            props[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = points[i][0];
            coords[i].y = points[i][1];
            coords[i].pressure = 1;
            coords[i].size = 1;
        }
        long now = SystemClock.uptimeMillis();
        int a = action | (index << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
        MotionEvent e = MotionEvent.obtain(now, now, a, n, props, coords, 0, 0, 1, 1, 0, 0, 0, 0);
        pad.onTouchEvent(e);
        e.recycle();
    }

    @Test
    public void idle() throws IOException {
        TouchControls pad = pad(W, H);
        assertTrue(shot(pad, "1-idle").length() > 0);
    }

    @Test
    public void pressed() throws IOException {
        TouchControls pad = pad(W, H);
        float[] dpad = pad.centreOf("dpad");
        float[] a = pad.centreOf("a");
        float[] b = pad.centreOf("b");
        // One finger on the d-pad's up-right diagonal, one between A and B.
        float[] f0 = {dpad[0] + dpad[2] * 0.6f, dpad[1] - dpad[2] * 0.6f};
        float[] f1 = {(a[0] + b[0]) / 2, (a[1] + b[1]) / 2};
        touch(pad, MotionEvent.ACTION_DOWN, 0, new float[][] {f0});
        touch(pad, MotionEvent.ACTION_POINTER_DOWN, 1, new float[][] {f0, f1});
        shot(pad, "2-pressed-diagonal-and-a-b");
        assertTrue(events.toString(), events.contains(key(KeyEvent.KEYCODE_DPAD_UP, true)));
        assertTrue(events.toString(), events.contains(key(KeyEvent.KEYCODE_DPAD_RIGHT, true)));
        assertTrue(events.toString(), events.contains(key(KeyEvent.KEYCODE_BUTTON_A, true)));
        assertTrue(events.toString(), events.contains(key(KeyEvent.KEYCODE_BUTTON_B, true)));
        // Slide the button finger onto Y: A and B go, Y comes.
        float[] y = pad.centreOf("y");
        events.clear();
        touch(pad, MotionEvent.ACTION_MOVE, 0, new float[][] {f0, {y[0], y[1]}});
        assertTrue(events.toString(), events.contains(key(KeyEvent.KEYCODE_BUTTON_A, false)));
        assertTrue(events.toString(), events.contains(key(KeyEvent.KEYCODE_BUTTON_Y, true)));
    }

    @Test
    public void sticks() throws IOException {
        TouchControls pad = pad(W, H);
        float[] l = pad.centreOf("stick_l");
        float[] r = pad.centreOf("stick_r");
        // Full tilt is at 0.8 radii: these are half and 0.3 of it, then 0.4 each way.
        float[] f0 = {l[0] + l[2] * 0.4f, l[1] - l[2] * 0.24f};
        float[] f1 = {r[0] - r[2] * 0.32f, r[1] + r[2] * 0.32f};
        touch(pad, MotionEvent.ACTION_DOWN, 0, new float[][] {{l[0], l[1]}});
        touch(pad, MotionEvent.ACTION_MOVE, 0, new float[][] {f0});
        touch(pad, MotionEvent.ACTION_POINTER_DOWN, 1, new float[][] {f0, {r[0], r[1]}});
        touch(pad, MotionEvent.ACTION_MOVE, 0, new float[][] {f0, f1});
        shot(pad, "3-both-sticks");
        assertTrue(events.toString(), events.contains("stick0 0.50 -0.30"));
        assertTrue(events.toString(), events.contains("stick1 -0.40 0.40"));
    }

    @Test
    public void gameTouchAndHiding() throws IOException {
        TouchControls pad = pad(W, H);
        touch(pad, MotionEvent.ACTION_DOWN, 0, new float[][] {{W / 2f, H * 0.3f}});
        assertTrue(events.toString(), events.contains("touch " + TouchInput.TOUCH_DOWN));
        pad.setGamepad(true);
        shot(pad, "4-hidden-after-controller-use");
        assertTrue(events.toString(), events.contains("hidden"));
    }

    @Test
    public void tablet() throws IOException {
        // A tall landscape screen: the controls keep to the bottom band, in thumb reach.
        shot(pad(2560, 1600), "5-tablet-bottom-band");
    }

    @Test
    public void editing() throws IOException {
        TouchControls pad = pad(W, H);
        pad.startEditLayout();
        float[] a = pad.centreOf("a");
        touch(pad, MotionEvent.ACTION_DOWN, 0, new float[][] {{a[0], a[1]}});
        touch(pad, MotionEvent.ACTION_MOVE, 0, new float[][] {{a[0] - 300, a[1] - 150}});
        touch(pad, MotionEvent.ACTION_UP, 0, new float[][] {{a[0] - 300, a[1] - 150}});
        shot(pad, "6-edit-layout");
    }

    @Test
    public void handheld() throws IOException {
        // 16:9 at 1920x1080, as on a handheld such as the AYN Thor's main screen, controls made smaller and fainter.
        activity.getSharedPreferences("pm2a_touch_controls", 0).edit().putFloat("scale", 0.8f)
                .putFloat("opacity", 0.4f).commit();
        shot(pad(1920, 1080), "7-handheld-small-faint");
    }

    @Test
    public void menu() throws IOException {
        TouchControls pad = pad(W, H);
        PadMenu.show(activity, pad, new PadMenu.Host() {
            @Override
            public void onMenuClosed() {}

            @Override
            public void onQuit() {}
        });
        ShadowLooper.idleMainLooper();
        Dialog dialog = ShadowDialog.getLatestDialog();
        View decor = dialog.getWindow().getDecorView();
        int dw = Math.round(W * 0.62f);
        decor.measure(View.MeasureSpec.makeMeasureSpec(dw, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.AT_MOST));
        decor.layout(0, 0, decor.getMeasuredWidth(), decor.getMeasuredHeight());
        Bitmap b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        scene(c, W, H);
        pad.draw(c);
        c.drawColor(0x99000000);
        c.save();
        c.translate((W - decor.getMeasuredWidth()) / 2f, Math.max(0, (H - decor.getMeasuredHeight()) / 2f));
        decor.draw(c);
        c.restore();
        save(b, "8-menu");
    }
}
