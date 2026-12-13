// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.gm;

import android.content.Context;
import android.content.SharedPreferences;

/** The app's settings files, by name ("touch_controls": the on-screen controller's layout and settings). */
final class Prefs {
    private Prefs() {}

    static SharedPreferences open(Context c, String name) {
        return c.getSharedPreferences("pm2a_" + name, Context.MODE_PRIVATE);
    }
}
