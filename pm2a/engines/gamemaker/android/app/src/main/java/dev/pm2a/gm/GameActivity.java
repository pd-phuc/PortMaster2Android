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

import dev.pm2a.input.Controls;
import dev.pm2a.input.PadMenu;
import dev.pm2a.input.PictureFit;
import dev.pm2a.input.TouchControls;
import dev.pm2a.input.TouchInput;


/** One activity: a full-screen surface the runner draws to, and the device's buttons, sticks and touch. */
public final class GameActivity extends Activity implements SurfaceHolder.Callback, TouchInput.Listener, PadMenu.Host,
        InputManager.InputDeviceListener {
    private static final float STICK_THRESHOLD = 0.5f;

    private RenderThread renderThread;
    private Controls controls;
    private PadInput gamepads;  // null until the runner started, and when the port takes no pads
    private boolean padsWanted;  // the port takes gamepads (no disable_controller)
    private TouchInput touchInput;
    private TouchControls touchPad;
    private boolean menuOpen;
    private android.app.AlertDialog menu;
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
        touchInput = new TouchInput(this);
        touchPad = new TouchControls(this, touchInput);
        touchPad.setGame(titleId());
        touchPad.setPicture(true, PictureFit.SIZE_MAX);  // the runner letterboxes the game itself: the whole view is its touchscreen
        touchPad.openSettings = this::onPadMenu;
        touchPad.onHome = this::onPadMenu;
        touchPad.onSwitch = this::onPadShown;
        touchPad.onEditStart = () -> { if (menu != null) menu.setOnDismissListener(null); if (menu != null) menu.dismiss(); menu = null; };
        touchPad.onEditEnd = this::onMenuClosed;
        touchPad.setMode(TouchControls.mode(this, titleId()));
        FrameLayout root = new FrameLayout(this);
        root.addView(view);
        root.addView(touchPad);
        setContentView(root);
        view.requestFocus();
        ((InputManager) getSystemService(INPUT_SERVICE)).registerInputDeviceListener(this, null);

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
                    if (touchPad.padShown()) pads.virtualConnected(true);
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
        touchInput.releaseAll();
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
        ((InputManager) getSystemService(INPUT_SERVICE)).unregisterInputDeviceListener(this);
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
        if (touchPad.editing() && (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_BUTTON_B)) {
            if (action == KeyEvent.ACTION_UP) touchPad.endEditLayout();  // Back closes the layout editor, keeping the layout
            return true;
        }
        if (action == KeyEvent.ACTION_DOWN && Gamepads.isGamepad(event.getDevice())) touchPad.setGamepad(true);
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
        if (Gamepads.isGamepad(event.getDevice()) && pushed(event)) touchPad.setGamepad(true);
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

    /** A stick or trigger pushed past half: a controller is in use (Auto hides the on-screen controls). */
    private static boolean pushed(MotionEvent e) {
        for (int axis : new int[] {MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
                MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER}) {
            if (Math.abs(e.getAxisValue(axis)) > 0.5f) return true;
        }
        return false;
    }

    /** A game's own key for its layout and settings: 16 hex digits from the package name. */
    private String titleId() {
        return String.format(java.util.Locale.ROOT, "%016X", (long) getPackageName().hashCode() & 0xffffffffL);
    }

    // --- controllers coming and going ---

    @Override
    public void onInputDeviceAdded(int deviceId) {}

    @Override
    public void onInputDeviceChanged(int deviceId) {}

    @Override
    public void onInputDeviceRemoved(int deviceId) {
        if (!physicalPadConnected()) touchPad.setGamepad(false);  // the last one gone: Auto shows the on-screen controls again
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
    public void onPadStick(int stick, float x, float y) {
        if (gamepads != null) gamepads.virtualStick(stick, x, y);
        // The left stick also drives the .gptk's left_analog_* keys (or the d-pad keys), as a physical stick does.
        if (stick == 0 && (gamepads == null || controls.hasAnalogKeys())) touchStick.set(direction(x), direction(y));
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
        if (touchPad.editing() || menuOpen) return;
        menuOpen = true;
        touchInput.releaseAll();
        renderThread.setPaused(true);
        menu = PadMenu.show(this, touchPad, this);
    }

    @Override
    public void onMenuClosed() {
        menu = null;
        if (touchPad.editing()) return;  // the layout editor took over from the menu: the game stays paused
        menuOpen = false;
        renderThread.setPaused(false);
        hideSystemBars();
    }

    @Override
    public void onQuit() {
        finish();
    }
}
