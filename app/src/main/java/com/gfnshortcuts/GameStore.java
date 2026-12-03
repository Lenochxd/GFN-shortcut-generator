package com.gfnshortcuts;

import android.content.Context;
import android.content.SharedPreferences;

/** Tiny SharedPreferences wrapper for tokens, the uuid cache, and the auto-play flag. */
public class GameStore {
    private static final String P = "gfn_shortcuts";

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(P, Context.MODE_PRIVATE);
    }

    public static String idToken(Context c) { return prefs(c).getString("id_token", null); }
    public static void setIdToken(Context c, String t) { prefs(c).edit().putString("id_token", t).apply(); }

    public static String uuid(Context c, long cmsId) { return prefs(c).getString("u:" + cmsId, null); }
    public static void setUuid(Context c, long cmsId, String uuid) {
        prefs(c).edit().putString("u:" + cmsId, uuid).apply();
    }

    public static boolean autoPlay(Context c) { return prefs(c).getBoolean("auto_play", false); }
    public static void setAutoPlay(Context c, boolean v) { prefs(c).edit().putBoolean("auto_play", v).apply(); }

    /** Arms the accessibility auto-click for a game launched via a shortcut. */
    public static void arm(Context c, String uuid) {
        prefs(c).edit().putString("armed_uuid", uuid)
                .putLong("armed_at", System.currentTimeMillis()).apply();
    }

    public static String armedUuid(Context c) {
        long t = prefs(c).getLong("armed_at", 0);
        if (System.currentTimeMillis() - t > 60000) return null; // expires after 60s
        return prefs(c).getString("armed_uuid", null);
    }

    public static void disarm(Context c) {
        prefs(c).edit().remove("armed_uuid").remove("armed_at").apply();
    }

    /** Appends a line to a debug log file in the app's private storage. */
    public static void log(Context c, String msg) {
        try {
            java.io.File f = new java.io.File(c.getFilesDir(), "debug.log");
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.append(new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date()))
                    .append(' ').append(msg).append('\n');
            w.close();
        } catch (Exception ignored) {
        }
    }
}
