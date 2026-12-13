// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.gm;

import android.app.Activity;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.util.Log;
import android.view.Surface;

import com.yoyogames.runner.RunnerJNILib;

import java.util.ArrayDeque;

/**
 * The thread the runner lives on. It owns one GLES 2 context for the whole run (the runner keeps its textures and
 * shaders in it), makes it current on whatever window surface the activity has, and calls the runner once per frame:
 * input first, then Process, then a buffer swap when the runner says it drew a frame (canFlip).
 */
final class RenderThread extends Thread {
    private static final String TAG = "pm2a-gm";
    // As gmloader: the runner sleeps until this many ms before the next frame and spins the rest.
    private static final int SLEEP_MARGIN_MS = 4;

    private final Activity activity;
    private final String apkPath;
    private final String saveDir;
    private final String packageName;
    private final double osType;
    private final boolean disableDepth;
    private final boolean disableExtensions;
    private volatile boolean takeVibration;

    private final Object lock = new Object();
    // Input for the runner, delivered on this thread before the next frame.
    private final ArrayDeque<Runnable> input = new ArrayDeque<>();
    // Pause and resume, delivered even while there is no surface to draw on.
    private final ArrayDeque<Runnable> lifecycle = new ArrayDeque<>();
    private Runnable onStarted;
    private Surface pendingSurface;
    private boolean surfaceChanged;
    private int width;
    private int height;
    private boolean paused;
    private boolean quit;

    private EGLDisplay display = EGL14.EGL_NO_DISPLAY;
    private EGLConfig config;
    private EGLContext context = EGL14.EGL_NO_CONTEXT;
    private EGLSurface surface = EGL14.EGL_NO_SURFACE;

    RenderThread(Activity activity, String apkPath, String saveDir, String packageName, double osType,
            boolean disableDepth, boolean disableExtensions) {
        super("pm2a-runner");
        this.activity = activity;
        this.apkPath = apkPath;
        this.saveDir = saveDir;
        this.packageName = packageName;
        this.osType = osType;
        this.disableDepth = disableDepth;
        this.disableExtensions = disableExtensions;
    }

    void setSurface(Surface s, int w, int h) {
        synchronized (lock) {
            pendingSurface = s;
            width = w;
            height = h;
            surfaceChanged = true;
            lock.notifyAll();
        }
    }

    void setPaused(boolean p) {
        synchronized (lock) {
            paused = p;
            lifecycle.add(p ? Runner::nativePause : Runner::nativeResume);
            if (p) input.clear();
            lock.notifyAll();
        }
    }

    /** Run once, on this thread, right after the runner has started (e.g. to announce the connected gamepads). */
    /** Take over gamepad_set_vibration (Runner.onVibration) when the runner starts. Call before start(). */
    void setTakeVibration(boolean take) {
        takeVibration = take;
    }

    void setOnStarted(Runnable r) {
        onStarted = r;
    }

    void quit() {
        synchronized (lock) {
            quit = true;
            lock.notifyAll();
        }
    }

    /** Queue a call into the runner for the next frame. Dropped while paused. */
    void post(Runnable r) {
        synchronized (lock) {
            if (!paused) input.add(r);
        }
    }

    void postKey(int type, int keyCode, int keyChar, int source) {
        post(() -> Runner.nativeKey(type, keyCode, keyChar, source));
    }

    void postTouch(int type, int index, float x, float y) {
        post(() -> Runner.nativeTouch(type, index, x, y));
    }

    @Override
    public void run() {
        try {
            initEgl();
            boolean started = false;
            while (true) {
                int w;
                int h;
                synchronized (lock) {
                    while (!quit && (paused || (surface == EGL14.EGL_NO_SURFACE && !surfaceChanged))) {
                        if (started) drain(lifecycle);
                        lock.wait();
                    }
                    if (quit) break;
                    if (surfaceChanged) {
                        swapSurface(pendingSurface);
                        surfaceChanged = false;
                        if (surface == EGL14.EGL_NO_SURFACE) continue;
                    }
                    w = width;
                    h = height;
                }
                if (!started) {
                    if (!Runner.nativeLoad(getClass().getClassLoader(), RunnerJNILib.class, osType)) {
                        Log.e(TAG, "could not load the runner (libyoyo.so); see the lines above");
                        break;
                    }
                    Runner.nativeApplyOptions(disableDepth, disableExtensions);
                    if (takeVibration) Runner.nativeHookVibration();
                    Runner.nativeStartup(apkPath, saveDir, packageName, SLEEP_MARGIN_MS);
                    started = true;
                    if (onStarted != null) onStarted.run();
                }
                synchronized (lock) {
                    drain(lifecycle);
                }
                deliverInput();
                float refresh = activity.getWindowManager().getDefaultDisplay().getRefreshRate();
                int result = Runner.nativeProcess(w, h, refresh);
                if (Runner.nativeCanFlip()) EGL14.eglSwapBuffers(display, surface);
                // As gmloader: 0 and 2 mean the game ended.
                if (result == 0 || result == 2 || Runner.exitRequested()) break;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            Log.e(TAG, "render thread failed", e);
        }
        activity.runOnUiThread(activity::finish);
    }

    // Called with the lock held.
    private static void drain(ArrayDeque<Runnable> queue) {
        for (Runnable r; (r = queue.poll()) != null; ) r.run();
    }

    private void deliverInput() {
        Runnable[] batch;
        synchronized (lock) {
            batch = input.toArray(new Runnable[0]);
            input.clear();
        }
        for (Runnable r : batch) r.run();
    }

    private void initEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw new RuntimeException("eglInitialize failed");
        config = chooseConfig(24);
        if (config == null) config = chooseConfig(16);
        if (config == null) throw new RuntimeException("no EGL config for GLES 2");
        int[] attrs = {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE};
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, attrs, 0);
        if (context == EGL14.EGL_NO_CONTEXT) throw new RuntimeException("eglCreateContext failed");
    }

    private EGLConfig chooseConfig(int depth) {
        int[] attrs = {
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_DEPTH_SIZE, depth, EGL14.EGL_STENCIL_SIZE, 8,
            EGL14.EGL_NONE
        };
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        if (!EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0) || count[0] == 0) return null;
        return configs[0];
    }

    private void swapSurface(Surface s) {
        if (surface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(display, surface);
            surface = EGL14.EGL_NO_SURFACE;
        }
        if (s == null) return;
        surface = EGL14.eglCreateWindowSurface(display, config, s, new int[] {EGL14.EGL_NONE}, 0);
        if (surface == EGL14.EGL_NO_SURFACE) throw new RuntimeException("eglCreateWindowSurface failed");
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) throw new RuntimeException("eglMakeCurrent failed");
        EGL14.eglSwapInterval(display, 1);
    }
}
