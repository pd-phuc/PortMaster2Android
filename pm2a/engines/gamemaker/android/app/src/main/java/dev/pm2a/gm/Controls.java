// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.gm;

import android.content.res.AssetManager;
import android.util.Log;
import android.view.KeyEvent;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * The port's controller-to-keyboard map, as the packer wrote it from the port's gptokeyb file (.gptk) into
 * assets/pm2a/controls.json: { "BUTTON_A": "Z", "DPAD_UP": "DPAD_UP", "LEFT_ANALOG_UP": "W", ... }. Names are
 * Android KeyEvent names without "KEYCODE_". A button the map leaves out reaches the runner as itself.
 */
final class Controls {
    private static final String TAG = "pm2a-gm";
    static final String LEFT_ANALOG_UP = "LEFT_ANALOG_UP";
    static final String LEFT_ANALOG_DOWN = "LEFT_ANALOG_DOWN";
    static final String LEFT_ANALOG_LEFT = "LEFT_ANALOG_LEFT";
    static final String LEFT_ANALOG_RIGHT = "LEFT_ANALOG_RIGHT";

    private final Map<Integer, Integer> keys = new HashMap<>();
    private final Map<String, Integer> analog = new HashMap<>();

    static Controls load(AssetManager assets) {
        Controls c = new Controls();
        try {
            JSONObject map = PortConfig.read(assets, "pm2a/controls.json");
            for (Iterator<String> it = map.keys(); it.hasNext(); ) {
                String from = it.next();
                String toName = map.getString(from);
                int to = toName.isEmpty() ? KeyEvent.KEYCODE_UNKNOWN : KeyEvent.keyCodeFromString("KEYCODE_" + toName);
                if (from.startsWith("LEFT_ANALOG_")) {
                    c.analog.put(from, to);
                    continue;
                }
                int fromCode = KeyEvent.keyCodeFromString("KEYCODE_" + from);
                if (fromCode == KeyEvent.KEYCODE_UNKNOWN) {
                    Log.w(TAG, "controls.json: unknown button " + from);
                    continue;
                }
                c.keys.put(fromCode, to);
            }
        } catch (IOException e) {
            Log.i(TAG, "no controls.json: buttons go to the runner as they are");
        } catch (JSONException e) {
            Log.w(TAG, "controls.json unreadable", e);
        }
        return c;
    }

    /** The key code the runner gets for this device key code; KEYCODE_UNKNOWN to drop it. */
    int map(int keyCode) {
        Integer to = keys.get(keyCode);
        return to == null ? keyCode : to;
    }

    /** The key the map names for this button, or KEYCODE_UNKNOWN when it names none. */
    int mapped(int keyCode) {
        Integer to = keys.get(keyCode);
        return to == null ? KeyEvent.KEYCODE_UNKNOWN : to;
    }

    /** True when the map names keys for the left stick (left_analog_*). */
    boolean hasAnalogKeys() {
        for (int code : analog.values()) if (code != KeyEvent.KEYCODE_UNKNOWN) return true;
        return false;
    }

    /** The key code a stick direction presses, or the matching d-pad key when the map does not name one. */
    int analog(String direction) {
        Integer to = analog.get(direction);
        if (to != null) return to;
        switch (direction) {
            case LEFT_ANALOG_UP: return map(KeyEvent.KEYCODE_DPAD_UP);
            case LEFT_ANALOG_DOWN: return map(KeyEvent.KEYCODE_DPAD_DOWN);
            case LEFT_ANALOG_LEFT: return map(KeyEvent.KEYCODE_DPAD_LEFT);
            default: return map(KeyEvent.KEYCODE_DPAD_RIGHT);
        }
    }
}
