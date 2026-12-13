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

    private final Object lock = new Object();
    private final ArrayDeque<float[]> events = new ArrayDeque<>();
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

    RenderThread(Activity activity, String apkPath, String saveDir, String packageName, double osType) {
        super("pm2a-runner");
        this.activity = activity;
        this.apkPath = apkPath;
        this.saveDir = saveDir;
        this.packageName = packageName;
        this.osType = osType;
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
            events.add(new float[] {p ? 2 : 3});
            lock.notifyAll();
        }
    }

    void quit() {
        synchronized (lock) {
            quit = true;
            lock.notifyAll();
        }
    }

    void postKey(int type, int keyCode, int keyChar, int source) {
        synchronized (lock) {
            events.add(new float[] {0, type, keyCode, keyChar, source});
        }
    }

    void postTouch(int type, int index, float x, float y) {
        synchronized (lock) {
            events.add(new float[] {1, type, index, x, y});
        }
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
                        drainLifecycleOnly();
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
                    Runner.nativeStartup(apkPath, saveDir, packageName, SLEEP_MARGIN_MS);
                    started = true;
                }
                deliverEvents();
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

    // Called with the lock held while waiting: pause/resume still reach the runner.
    private void drainLifecycleOnly() {
        for (float[] e : events) {
            if (e[0] == 2) Runner.nativePause();
            else if (e[0] == 3) Runner.nativeResume();
        }
        events.removeIf(e -> e[0] >= 2);
    }

    private void deliverEvents() {
        float[][] batch;
        synchronized (lock) {
            batch = events.toArray(new float[0][]);
            events.clear();
        }
        for (float[] e : batch) {
            switch ((int) e[0]) {
                case 0: Runner.nativeKey((int) e[1], (int) e[2], (int) e[3], (int) e[4]); break;
                case 1: Runner.nativeTouch((int) e[1], (int) e[2], e[3], e[4]); break;
                case 2: Runner.nativePause(); break;
                default: Runner.nativeResume(); break;
            }
        }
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
