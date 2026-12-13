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
import android.widget.FrameLayout;

import com.yoyogames.runner.RunnerJNILib;

import java.util.HashSet;
import java.util.Set;

/** One activity: a full-screen surface the runner draws to, and the device's buttons, sticks and touch. */
public final class GameActivity extends Activity implements SurfaceHolder.Callback, VirtualPad.Listener, PadMenu.Host {
    private static final float STICK_THRESHOLD = 0.5f;

    private RenderThread renderThread;
    private Controls controls;
    private PadInput gamepads;  // null until the runner started, and when the port takes no pads
    private boolean padsWanted;  // the port takes gamepads (no disable_controller)
    private VirtualPad touchPad;
    private boolean menuOpen;
    private Rumble rumble;  // null with gmloader.json disable_rumble
    // The left_analog_* keys held by the physical sticks and by the on-screen stick.
    private final StickKeys physicalStick = new StickKeys();
    private final StickKeys touchStick = new StickKeys();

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

        padsWanted = !PortConfig.gmloaderFlag(getAssets(), "disable_controller", false);
        SurfaceView view = new SurfaceView(this);
        view.getHolder().addCallback(this);
        view.setFocusable(true);
        view.setFocusableInTouchMode(true);
        touchPad = new VirtualPad(this, this, padsWanted ? null : usefulButtons());
        FrameLayout root = new FrameLayout(this);
        root.addView(view);
        root.addView(touchPad);
        setContentView(root);
        view.requestFocus();
        if (physicalPadConnected()) touchPad.setPadShown(false);

        String saveDir = getFilesDir().getAbsolutePath() + "/saves/";
        new java.io.File(saveDir).mkdirs();
        renderThread = new RenderThread(this, getApplicationInfo().sourceDir, saveDir, getPackageName(),
                PortConfig.osType(getAssets()), PortConfig.gmloaderFlag(getAssets(), "disable_depth", false),
                PortConfig.gmloaderFlag(getAssets(), "disable_extensions", false));
        // As gmloader: disable_controller keeps pads away from the game (the .gptk keys still work).
        if (!PortConfig.gmloaderFlag(getAssets(), "disable_rumble", false)) {
            rumble = new Rumble(this, PortConfig.gmloaderNumber(getAssets(), "rumble_scale", 1.0));
            Runner.setVibrationListener(rumble);
            renderThread.setTakeVibration(true);
        }
        if (padsWanted) {
            InputManager im = (InputManager) getSystemService(INPUT_SERVICE);
            boolean noJoystick = PortConfig.gmloaderFlag(getAssets(), "disable_joystick", false);
            renderThread.setOnStarted(() -> {
                // A 2.3+ runner takes pads pushed to it; an older one polls RunnerJNILib for them.
                PadInput pads = Runner.nativeHasGamepads() ? new Gamepads(im, renderThread, noJoystick)
                        : new LegacyGamepads(im, noJoystick);
                runOnUiThread(() -> {
                    gamepads = pads;
                    if (rumble != null) rumble.setPads(pads);
                    pads.start();
                    if (touchPad.isPadShown()) pads.virtualConnected(true);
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
        touchPad.releaseAll();
        if (rumble != null) rumble.stopAll();
        renderThread.setPaused(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!menuOpen) renderThread.setPaused(false);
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
        if (Gamepads.isGamepad(event.getDevice())) touchPad.onPhysicalInput();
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
        if (Gamepads.isGamepad(event.getDevice())) touchPad.onPhysicalInput();
        if (gamepads != null && gamepads.onMotion(event) && !controls.hasAnalogKeys()) return true;
        // The left stick drives the port's left_analog_* keys; the hat (a d-pad reported as axes) its d-pad keys.
        int x = direction(event.getAxisValue(MotionEvent.AXIS_X));
        int y = direction(event.getAxisValue(MotionEvent.AXIS_Y));
        int hatX = direction(event.getAxisValue(MotionEvent.AXIS_HAT_X));
        int hatY = direction(event.getAxisValue(MotionEvent.AXIS_HAT_Y));
        if (x == 0 && hatX != 0) x = hatX;
        if (y == 0 && hatY != 0) y = hatY;
        physicalStick.set(x, y);
        return true;
    }

    private static int direction(float value) {
        return value <= -STICK_THRESHOLD ? -1 : value >= STICK_THRESHOLD ? 1 : 0;
    }

    /** The left_analog_* keys (or the d-pad keys) one stick holds, pressed and let go as its direction changes. */
    private final class StickKeys {
        private int x;  // -1, 0 or 1
        private int y;

        void set(int nx, int ny) {
            if (nx != x) {
                press(x, Controls.LEFT_ANALOG_LEFT, Controls.LEFT_ANALOG_RIGHT, false);
                press(nx, Controls.LEFT_ANALOG_LEFT, Controls.LEFT_ANALOG_RIGHT, true);
                x = nx;
            }
            if (ny != y) {
                press(y, Controls.LEFT_ANALOG_UP, Controls.LEFT_ANALOG_DOWN, false);
                press(ny, Controls.LEFT_ANALOG_UP, Controls.LEFT_ANALOG_DOWN, true);
                y = ny;
            }
        }
    }

    private void press(int dir, String negative, String positive, boolean down) {
        if (dir == 0) return;
        int code = controls.analog(dir < 0 ? negative : positive);
        if (code == KeyEvent.KEYCODE_UNKNOWN) return;
        renderThread.postKey(down ? Runner.KEY_DOWN : Runner.KEY_UP, code, unicodeFor(code),
                InputDevice.SOURCE_KEYBOARD);
    }

    // --- on-screen controller ---

    private static final int[] PAD_KEYS = {
        KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y,
        KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2,
        KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START,
    };

    /** For a port that takes no gamepads: the buttons its .gptk gives a key, plus the d-pad (arrow keys). */
    private Set<Integer> usefulButtons() {
        Set<Integer> useful = new HashSet<>();
        for (int code : PAD_KEYS) {
            if (controls.mapped(code) != KeyEvent.KEYCODE_UNKNOWN) useful.add(code);
        }
        if (useful.isEmpty()) {
            // No .gptk: every button goes to the game as it is, so show them all.
            for (int code : PAD_KEYS) useful.add(code);
        }
        useful.add(KeyEvent.KEYCODE_DPAD_UP);
        useful.add(KeyEvent.KEYCODE_DPAD_DOWN);
        useful.add(KeyEvent.KEYCODE_DPAD_LEFT);
        useful.add(KeyEvent.KEYCODE_DPAD_RIGHT);
        return useful;
    }

    private static boolean physicalPadConnected() {
        for (int id : InputDevice.getDeviceIds()) {
            if (Gamepads.isGamepad(InputDevice.getDevice(id))) return true;
        }
        return false;
    }

    @Override
    public void onPadButton(int keyCode, boolean down) {
        int key;
        if (gamepads != null) {
            // As a physical pad: the pad gets the button, and a key the .gptk names for it is pressed too.
            gamepads.virtualButton(keyCode, down);
            key = controls.mapped(keyCode);
        } else if (padsWanted) {
            return;  // the runner has not started yet
        } else {
            key = controls.map(keyCode);
        }
        if (key == KeyEvent.KEYCODE_UNKNOWN) return;
        renderThread.postKey(down ? Runner.KEY_DOWN : Runner.KEY_UP, key, unicodeFor(key),
                InputDevice.SOURCE_KEYBOARD);
    }

    @Override
    public void onPadStick(float x, float y) {
        if (gamepads != null) gamepads.virtualStick(x, y);
        if (gamepads == null || controls.hasAnalogKeys()) touchStick.set(direction(x), direction(y));
    }

    @Override
    public void onGameTouch(int action, int pointerId, float x, float y) {
        renderThread.postTouch(action, pointerId, x, y);
    }

    @Override
    public void onPadShown(boolean shown) {
        if (gamepads != null) gamepads.virtualConnected(shown);
    }

    @Override
    public void onPadMenu() {
        if (touchPad.isEditing()) {
            touchPad.setEditing(false);
            return;
        }
        if (menuOpen) return;
        menuOpen = true;
        touchPad.releaseAll();
        renderThread.setPaused(true);
        PadMenu.show(this, touchPad, this);
    }

    @Override
    public void onMenuClosed() {
        menuOpen = false;
        renderThread.setPaused(false);
        hideSystemBars();
    }

    @Override
    public void onQuit() {
        finish();
    }
}
