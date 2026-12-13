// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.input;

import android.app.Activity;
import android.app.AlertDialog;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** The game menu: the on-screen controller's rows (Show, opacity, size, the layout editor), the tick on press, and quitting the game. */
public final class PadMenu {
    private PadMenu() {}

    public interface Host {
        void onMenuClosed();

        void onQuit();
    }

    /** Opens the menu; the dialog is returned so the layout editor can close it when it opens. */
    public static AlertDialog show(Activity activity, TouchControls controls, Host host) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Sheet.dp(activity, 20);
        box.setPadding(pad, Sheet.dp(activity, 8), pad, 0);
        controls.controlRows(activity, box);
        CheckBox tick = new CheckBox(activity);
        tick.setText("Vibrate on press");
        tick.setChecked(controls.haptics);
        tick.setOnCheckedChangeListener((b, on) -> {
            Prefs.open(activity, "touch_controls").edit().putBoolean("haptics", on).apply();
            controls.haptics = on;
        });
        box.addView(tick);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(box);
        AlertDialog d = new Sheet(activity).setTitle("Menu").setView(scroll)
                .setNegativeButton("Quit game", (x, w) -> host.onQuit())
                .setPositiveButton("Resume", null)
                .setOnDismissListener(x -> host.onMenuClosed())
                .create();
        d.show();
        return d;
    }
}
