// SPDX-License-Identifier: GPL-3.0-or-later
package dev.pm2a.gm;

import android.content.res.AssetManager;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** What the packer wrote about the port into assets/pm2a/port.json. */
final class PortConfig {
    private static final String TAG = "pm2a-gm";
    /** Below -1: keep the runner's own os_type (os_android). */
    static final double KEEP_OS_TYPE = -2;

    private PortConfig() {}

    static JSONObject read(AssetManager assets, String path) throws IOException, JSONException {
        try (InputStream in = assets.open(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    /** A boolean from gmloader.json as the port ships it (assets/pm2a/port.json, "gmloader"). */
    static boolean gmloaderFlag(AssetManager assets, String name, boolean fallback) {
        try {
            JSONObject gmloader = read(assets, "pm2a/port.json").optJSONObject("gmloader");
            return gmloader == null ? fallback : gmloader.optBoolean(name, fallback);
        } catch (IOException | JSONException e) {
            return fallback;
        }
    }

    /** A number from gmloader.json as the port ships it. */
    static double gmloaderNumber(AssetManager assets, String name, double fallback) {
        try {
            JSONObject gmloader = read(assets, "pm2a/port.json").optJSONObject("gmloader");
            return gmloader == null ? fallback : gmloader.optDouble(name, fallback);
        } catch (IOException | JSONException e) {
            return fallback;
        }
    }

    static double osType(AssetManager assets) {
        try {
            JSONObject port = read(assets, "pm2a/port.json");
            return port.isNull("os_type") ? KEEP_OS_TYPE : port.optDouble("os_type", KEEP_OS_TYPE);
        } catch (IOException | JSONException e) {
            Log.w(TAG, "pm2a/port.json unreadable: keeping os_android", e);
            return KEEP_OS_TYPE;
        }
    }
}
