// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.gm;

import android.app.Activity;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Bundle;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

import com.yoyogames.runner.RunnerJNILib;

/** One activity: a full-screen surface the runner draws to, and the device's buttons, sticks and touch. */
public final class GameActivity extends Activity implements SurfaceHolder.Callback {
    private static final float STICK_THRESHOLD = 0.5f;

    private RenderThread renderThread;
    private Controls controls;
    private PadInput gamepads;  // null until the runner started, and when the port takes no pads
    // Stick direction currently held, per axis: -1, 0 or 1.
    private int stickX;
    private int stickY;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 28) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        RunnerJNILib.ms_context = this;
        controls = Controls.load(getAssets());

        SurfaceView view = new SurfaceView(this);
        view.getHolder().addCallback(this);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        setContentView(view);
        view.requestFocus();

        String saveDir = getFilesDir().getAbsolutePath() + "/saves/";
        new java.io.File(saveDir).mkdirs();
        renderThread = new RenderThread(this, getApplicationInfo().sourceDir, saveDir, getPackageName(),
                PortConfig.osType(getAssets()), PortConfig.gmloaderFlag(getAssets(), "disable_depth", false),
                PortConfig.gmloaderFlag(getAssets(), "disable_extensions", false));
        // As gmloader: disable_controller keeps pads away from the game (the .gptk keys still work).
        if (!PortConfig.gmloaderFlag(getAssets(), "disable_controller", false)) {
            InputManager im = (InputManager) getSystemService(INPUT_SERVICE);
            boolean noJoystick = PortConfig.gmloaderFlag(getAssets(), "disable_joystick", false);
            renderThread.setOnStarted(() -> {
                // A 2.3+ runner takes pads pushed to it; an older one polls RunnerJNILib for them.
                PadInput pads = Runner.nativeHasGamepads() ? new Gamepads(im, renderThread, noJoystick)
                        : new LegacyGamepads(im, noJoystick);
                runOnUiThread(() -> {
                    gamepads = pads;
                    pads.start();
                });
            });
        }
        renderThread.start();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        View decor = getWindow().getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = decor.getWindowInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        renderThread.setPaused(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderThread.setPaused(false);
    }

    @Override
    protected void onDestroy() {
        if (gamepads != null) gamepads.stop();
        renderThread.quit();
        super.onDestroy();
        if (isFinishing()) {
            // The runner keeps global state and cannot start twice in one process.
            System.exit(0);
        }
    }

    // --- surface ---

    @Override
    public void surfaceCreated(SurfaceHolder holder) {}

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        renderThread.setSurface(holder.getSurface(), width, height);
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        renderThread.setSurface(null, 0, 0);
    }

    // --- input ---

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE) {
            return super.dispatchKeyEvent(event);
        }
        int action = event.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return true;
        if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() > 0) return true;
        if (gamepads != null && gamepads.onKey(event)) {
            // The pad gets the button; a key the .gptk names for it is pressed too, as gptokeyb would.
            int key = controls.mapped(code);
            if (key != KeyEvent.KEYCODE_UNKNOWN) {
                renderThread.postKey(action == KeyEvent.ACTION_DOWN ? Runner.KEY_DOWN : Runner.KEY_UP, key,
                        unicodeFor(key), InputDevice.SOURCE_KEYBOARD);
            }
            return true;
        }
        int mapped = controls.map(code);
        if (mapped == KeyEvent.KEYCODE_UNKNOWN) return true;
        int type = action == KeyEvent.ACTION_DOWN ? Runner.KEY_DOWN : Runner.KEY_UP;
        renderThread.postKey(type, mapped, unicodeFor(mapped), InputDevice.SOURCE_KEYBOARD);
        return true;
    }

    private static int unicodeFor(int keyCode) {
        return new KeyEvent(KeyEvent.ACTION_DOWN, keyCode).getUnicodeChar();
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        if ((event.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK
                || event.getAction() != MotionEvent.ACTION_MOVE) {
            return super.onGenericMotionEvent(event);
        }
        if (gamepads != null && gamepads.onMotion(event) && !controls.hasAnalogKeys()) return true;
        // The left stick drives the port's left_analog_* keys; the hat (a d-pad reported as axes) its d-pad keys.
        int x = direction(event.getAxisValue(MotionEvent.AXIS_X));
        int y = direction(event.getAxisValue(MotionEvent.AXIS_Y));
        int hatX = direction(event.getAxisValue(MotionEvent.AXIS_HAT_X));
        int hatY = direction(event.getAxisValue(MotionEvent.AXIS_HAT_Y));
        if (x == 0 && hatX != 0) x = hatX;
        if (y == 0 && hatY != 0) y = hatY;
        if (x != stickX) {
            press(stickX, Controls.LEFT_ANALOG_LEFT, Controls.LEFT_ANALOG_RIGHT, false);
            press(x, Controls.LEFT_ANALOG_LEFT, Controls.LEFT_ANALOG_RIGHT, true);
            stickX = x;
        }
        if (y != stickY) {
            press(stickY, Controls.LEFT_ANALOG_UP, Controls.LEFT_ANALOG_DOWN, false);
            press(y, Controls.LEFT_ANALOG_UP, Controls.LEFT_ANALOG_DOWN, true);
            stickY = y;
        }
        return true;
    }

    private static int direction(float value) {
        return value <= -STICK_THRESHOLD ? -1 : value >= STICK_THRESHOLD ? 1 : 0;
    }

    private void press(int dir, String negative, String positive, boolean down) {
        if (dir == 0) return;
        int code = controls.analog(dir < 0 ? negative : positive);
        if (code == KeyEvent.KEYCODE_UNKNOWN) return;
        renderThread.postKey(down ? Runner.KEY_DOWN : Runner.KEY_UP, code, unicodeFor(code),
                InputDevice.SOURCE_KEYBOARD);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        int index = event.getActionIndex();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                renderThread.postTouch(Runner.TOUCH_DOWN, event.getPointerId(index), event.getX(index),
                        event.getY(index));
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL:
                renderThread.postTouch(Runner.TOUCH_UP, event.getPointerId(index), event.getX(index),
                        event.getY(index));
                return true;
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < event.getPointerCount(); i++) {
                    renderThread.postTouch(Runner.TOUCH_MOVE, event.getPointerId(i), event.getX(i), event.getY(i));
                }
                return true;
            default:
                return super.onTouchEvent(event);
        }
    }
}
