package com.flojox.ykstakip;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Process;
import android.provider.Settings;
import android.telecom.TelecomManager;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Odak kilidinin kayıtlı ayarları. */
final class Lock {
    private static final long MAX = 12 * 60 * 60 * 1000L + 60000;

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("kilit", Context.MODE_PRIVATE); }
    static long until(Context c) { return prefs(c).getLong("until", 0); }
    static Set<String> blocked(Context c) { return new HashSet<>(prefs(c).getStringSet("apps", new HashSet<>())); }
    static void clear(Context c) { prefs(c).edit().remove("until").apply(); }

    static boolean set(Context c, long until) {
        long left = until - System.currentTimeMillis();
        if (left <= 0 || left > MAX) return false;
        prefs(c).edit().putLong("until", until).apply();
        return true;
    }

    static void setBlocked(Context c, String json) {
        if (until(c) > System.currentTimeMillis()) return; // kilit açıkken liste değişmez
        try {
            JSONArray a = new JSONArray(json);
            Set<String> s = new HashSet<>();
            for (int i = 0; i < a.length(); i++) s.add(a.getString(i));
            prefs(c).edit().putStringSet("apps", s).apply();
        } catch (JSONException ignored) { }
    }

    static boolean usageAllowed(Context c) {
        AppOpsManager ops = c.getSystemService(AppOpsManager.class);
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.getPackageName())
                == AppOpsManager.MODE_ALLOWED;
    }

    /** Ana ekran, ayarlar, telefon ve bu uygulama hiçbir zaman engellenmez. */
    private static Set<String> safe(Context c) {
        Set<String> s = new HashSet<>();
        s.add(c.getPackageName());
        s.add("com.android.settings");
        for (Intent i : new Intent[]{new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), new Intent(Intent.ACTION_DIAL)})
            for (ResolveInfo r : c.getPackageManager().queryIntentActivities(i, PackageManager.MATCH_DEFAULT_ONLY))
                s.add(r.activityInfo.packageName);
        TelecomManager t = c.getSystemService(TelecomManager.class);
        if (t != null && t.getDefaultDialerPackage() != null) s.add(t.getDefaultDialerPackage());
        return s;
    }

    static String info(Context c) {
        try {
            PackageManager pm = c.getPackageManager();
            Set<String> chosen = blocked(c), safe = safe(c);
            Map<String, JSONObject> byName = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            for (ResolveInfo r : pm.queryIntentActivities(launcher, 0)) {
                String p = r.activityInfo.packageName;
                if (safe.contains(p)) continue;
                String n = r.loadLabel(pm).toString();
                byName.put(n + " " + p, new JSONObject().put("p", p).put("n", n).put("on", chosen.contains(p)));
            }
            return new JSONObject().put("usage", usageAllowed(c)).put("draw", Settings.canDrawOverlays(c))
                    .put("until", until(c)).put("apps", new JSONArray(byName.values())).toString();
        } catch (JSONException e) {
            return "null";
        }
    }
}
