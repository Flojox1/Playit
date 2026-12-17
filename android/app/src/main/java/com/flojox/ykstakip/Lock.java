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

import java.text.SimpleDateFormat;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import android.util.Base64;
import java.util.Calendar;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Odak kilidinin kayıtlı ayarları. */
final class Lock {
    private static final long MAX = 12 * 60 * 60 * 1000L + 60000;

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("kilit", Context.MODE_PRIVATE); }
    private static final int PASSWORD_ITERATIONS = 120000;
    static boolean hasPassword(Context c) { return !prefs(c).getString("passwordHash", "").isEmpty() && !prefs(c).getString("passwordSalt", "").isEmpty(); }
    private static byte[] derive(String password, byte[] salt) throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, PASSWORD_ITERATIONS, 256);
        try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
        finally { spec.clearPassword(); }
    }
    static boolean setPassword(Context c, String password) {
        if (password == null || password.length() < 4 || password.length() > 64) return false;
        try {
            byte[] salt = new byte[16]; new SecureRandom().nextBytes(salt);
            byte[] hash = derive(password, salt);
            prefs(c).edit().putString("passwordSalt", Base64.encodeToString(salt, Base64.NO_WRAP))
                .putString("passwordHash", Base64.encodeToString(hash, Base64.NO_WRAP)).apply();
            return true;
        } catch (Exception e) { return false; }
    }
    static boolean verifyPassword(Context c, String password) {
        if (password == null || !hasPassword(c)) return false;
        try {
            byte[] salt = Base64.decode(prefs(c).getString("passwordSalt", ""), Base64.NO_WRAP);
            byte[] expected = Base64.decode(prefs(c).getString("passwordHash", ""), Base64.NO_WRAP);
            return MessageDigest.isEqual(expected, derive(password, salt));
        } catch (Exception e) { return false; }
    }
    static boolean changePassword(Context c, String current, String next) {
        return verifyPassword(c, current) && setPassword(c, next);
    }

    /** Günlük engel: her gün 00:00 ile seçilen dakika arası. Yalnızca şifreyle kapatılır. */
    static boolean dailyOn(Context c) { return prefs(c).getBoolean("dailyOn", false); }
    static int dailyMin(Context c) { return prefs(c).getInt("dailyMin", 0); }
    static void setDaily(Context c, boolean on, int min) { prefs(c).edit().putBoolean("dailyOn", on).putInt("dailyMin", Math.max(0, Math.min(1439, min))).apply(); }
    static boolean dailyOpen(Context c) {
        if (!dailyOn(c)) return false;
        Calendar n = Calendar.getInstance();
        return n.get(Calendar.HOUR_OF_DAY) * 60 + n.get(Calendar.MINUTE) < dailyMin(c);
    }
    static String dailyText(Context c) { return String.format(Locale.US, "%02d:%02d", dailyMin(c) / 60, dailyMin(c) % 60); }
    static boolean anyOn(Context c) { return timeOpen(c) || goal(c) > 0 || dailyOn(c); }
    static void unlockAll(Context c) { clear(c); setGoal(c, 0); setDaily(c, false, 0); }

    static Set<String> netBlocked(Context c) { return new HashSet<>(prefs(c).getStringSet("netApps", new HashSet<>())); }
    static boolean locked(Context c) { return timeOpen(c) || goalOpen(c) || dailyOpen(c); }
    static void setNetBlocked(Context c, String json) {
        try {
            JSONArray a = new JSONArray(json);
            // Kilit açıkken uygulama eklenebilir ama çıkarılamaz.
            Set<String> s = timeOpen(c) || goalOpen(c) || dailyOn(c) ? netBlocked(c) : new HashSet<>();
            for (int i = 0; i < a.length(); i++) s.add(a.getString(i));
            prefs(c).edit().putStringSet("netApps", s).apply();
        } catch (JSONException ignored) { }
    }

    static boolean noNet(Context c) { return prefs(c).getBoolean("noNet", false); }
    static void setNoNet(Context c, boolean on) { prefs(c).edit().putBoolean("noNet", on).apply(); }
    static boolean a11yOn(Context c) {
        String s = android.provider.Settings.Secure.getString(c.getContentResolver(), android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        return s != null && s.contains(c.getPackageName() + "/" + BlockService.class.getName());
    }

    static long until(Context c) { return prefs(c).getLong("until", 0); }
    static Set<String> blocked(Context c) { return new HashSet<>(prefs(c).getStringSet("apps", new HashSet<>())); }
    static void clear(Context c) { prefs(c).edit().remove("until").apply(); }
    static int goal(Context c) { return prefs(c).getInt("goal", 0); }
    static void setGoal(Context c, int minutes) { prefs(c).edit().putInt("goal", Math.max(0, Math.min(720, minutes))).apply(); }

    private static String today() { return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date()); }

    /** Bugün kaydedilen süre ile çalışan sayacın durumu. from = 0 ise sayaç duruyor. */
    static void progress(Context c, long saved, long from, long acc) {
        SharedPreferences p = prefs(c);
        // Yeni günde önceki günün birikmiş kronometre süresini taşıma.
        long dailyAcc = today().equals(p.getString("day", "")) ? acc : 0;
        p.edit().putString("day", today()).putLong("saved", saved).putLong("from", from).putLong("acc", dailyAcc).apply();
    }

    private static long savedToday(Context c) { return today().equals(prefs(c).getString("day", "")) ? prefs(c).getLong("saved", 0) : 0; }

    /** Bildirimdeki düğmeler, uygulama kapalıyken de süreyi güncel tutar. */
    static void timer(Context c, String state, long elapsed) {
        long now = System.currentTimeMillis();
        if (state.equals("finish")) progress(c, savedToday(c) + elapsed, 0, 0);
        else progress(c, savedToday(c), state.equals("run") ? now : 0, elapsed);
    }

    static long studied(Context c) {
        SharedPreferences p = prefs(c);
        // Gün değiştiğinde bir önceki günün birikmiş süresini sıfırla.
        // Sayaç gece boyunca çalışıyorsa from korunur; böylece yalnızca gece yarısından sonrası sayılır.
        if (!today().equals(p.getString("day", ""))) {
            p.edit().putString("day", today()).putLong("saved", 0).putLong("acc", 0).apply();
        }
        long from = p.getLong("from", 0), acc = p.getLong("acc", 0);
        long running = acc + (from > 0 ? System.currentTimeMillis() - from : 0);
        Calendar midnight = Calendar.getInstance();
        midnight.set(Calendar.HOUR_OF_DAY, 0);
        midnight.set(Calendar.MINUTE, 0);
        midnight.set(Calendar.SECOND, 0);
        if (from > 0) running = acc + Math.max(0, System.currentTimeMillis() - Math.max(from, midnight.getTimeInMillis()));
        return savedToday(c) + Math.max(0, running);
    }

    static boolean goalOpen(Context c) { return goal(c) > 0 && studied(c) < goal(c) * 60000L; }
    static boolean timeOpen(Context c) { return until(c) > System.currentTimeMillis(); }
    static boolean wanted(Context c) { return timeOpen(c) || goalOpen(c) || dailyOn(c); }

    static boolean set(Context c, long until) {
        long left = until - System.currentTimeMillis();
        if (left <= 0 || left > MAX) return false;
        prefs(c).edit().putLong("until", until).apply();
        return true;
    }

    static void setBlocked(Context c, String json) {
        try {
            JSONArray a = new JSONArray(json);
            // Kilit açıkken uygulama eklenebilir ama çıkarılamaz.
            Set<String> s = timeOpen(c) || goalOpen(c) || dailyOn(c) ? blocked(c) : new HashSet<>();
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
        s.add("com.flojox.ykstakip");
        s.add("com.flojox.ykstakip.deneme");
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
            Set<String> chosen = blocked(c), net = netBlocked(c), safe = safe(c);
            Map<String, JSONObject> byName = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            for (ResolveInfo r : pm.queryIntentActivities(launcher, 0)) {
                String p = r.activityInfo.packageName;
                if (safe.contains(p)) continue;
                String n = r.loadLabel(pm).toString();
                byName.put(n + " " + p, new JSONObject().put("p", p).put("n", n).put("on", chosen.contains(p)).put("net", net.contains(p)));
            }
            return new JSONObject().put("usage", usageAllowed(c)).put("draw", Settings.canDrawOverlays(c))
                    .put("noNet", noNet(c)).put("a11y", a11yOn(c)).put("vpn", android.net.VpnService.prepare(c) == null).put("pw", hasPassword(c)).put("daily", new JSONObject().put("on", dailyOn(c)).put("min", dailyMin(c)).put("open", dailyOpen(c))).put("until", until(c)).put("goal", goal(c)).put("done", studied(c) / 60000).put("apps", new JSONArray(byName.values())).toString();
        } catch (JSONException e) {
            return "null";
        }
    }
}
