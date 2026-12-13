// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.godot;

/** Godot 3.2: the engine's activity is org.godotengine.godot.Godot itself. */
public abstract class GodotBase extends org.godotengine.godot.Godot {
    /** Run on the engine's thread, where GodotLib's input calls go. */
    protected void onRender(Runnable r) {
        runOnRenderThread(r);
    }

    /** The engine has started its main loop (called on its render thread). */
    protected abstract void onEngineStarted();

    @Override
    protected void onGodotMainLoopStarted() {
        super.onGodotMainLoopStarted();
        onEngineStarted();
    }
}
