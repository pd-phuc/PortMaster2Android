// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.godot;

/** Godot 3.3 to 4.1: a FullScreenGodotApp activity, with the engine as a fragment (org.godotengine.godot.Godot). */
public abstract class GodotBase extends org.godotengine.godot.FullScreenGodotApp {
    /** Run on the engine's thread, where GodotLib's input calls go. */
    protected void onRender(Runnable r) {
        org.godotengine.godot.Godot godot = getGodotFragment();
        if (godot != null) godot.runOnRenderThread(r);
    }

    /** The engine has started its main loop (called on its render thread). */
    protected abstract void onEngineStarted();

    @Override
    public void onGodotMainLoopStarted() {
        onEngineStarted();
    }
}
