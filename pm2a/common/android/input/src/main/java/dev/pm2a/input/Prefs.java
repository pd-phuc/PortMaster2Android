// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.input;

import android.content.Context;
import android.content.SharedPreferences;

/** The app's settings files, by name ("touch_controls": the on-screen controller's layout and settings). */
public final class Prefs {
    private Prefs() {}

    public static SharedPreferences open(Context c, String name) {
        return c.getSharedPreferences("pm2a_" + name, Context.MODE_PRIVATE);
    }
}
