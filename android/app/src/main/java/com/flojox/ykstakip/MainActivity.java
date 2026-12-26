package com.flojox.ykstakip;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.widget.EditText;
import android.app.NotificationManager;
import android.content.SharedPreferences;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Toast;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.ValueCallback;
import android.content.ClipData;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

public class MainActivity extends Activity {
    static boolean visible;
    private static boolean askedOverlay;
    private static MainActivity instance;
    private WebView web;
    private ValueCallback<Uri[]> uploadCallback;
    private static final int VIDEO_PICK_REQUEST = 2026;

    /** Bildirimdeki düğmelerin sonucunu sayfaya işletir. */
    static void deliver() {
        final MainActivity a = instance;
        if (a != null && a.web != null) a.web.post(() -> a.web.evaluateJavascript("window.applyNative&&applyNative()", null));
    }

    @Override
    protected void onDestroy() { if (instance == this) instance = null; super.onDestroy(); }

    /** Sistem çubukları sayfanın temasıyla aynı görünsün. */
    private void bars(boolean light) {
        ((View) web.getParent()).setBackgroundColor(light ? Color.rgb(241, 241, 243) : Color.BLACK);
        if (Build.VERSION.SDK_INT >= 30) {
            int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            getWindow().getInsetsController().setSystemBarsAppearance(light ? mask : 0, mask);
        }
    }

    private boolean canPromote() {
        return Build.VERSION.SDK_INT >= 36 && getSystemService(NotificationManager.class).canPostPromotedNotifications();
    }

    @Override
    protected void onStart() { super.onStart(); visible = true; TimerService.refresh(); deliver();
        if (Lock.wanted(this)) LockService.start(this);
        if (web != null) web.post(() -> web.evaluateJavascript("window.nativeResume&&nativeResume()", null));
    }

    @Override
    protected void onStop() { visible = false; TimerService.refresh(); super.onStop(); }

    /** Sayacın diğer uygulamaların üstünde görünmesi için izin ister (açılış başına bir kez). */
    private void askOverlay() {
        if (askedOverlay || Settings.canDrawOverlays(this)) return;
        askedOverlay = true;
        Toast.makeText(this, "Sayacı ekranın üstünde görmek için YKS Takip'e izin ver", Toast.LENGTH_LONG).show();
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
        } catch (RuntimeException ignored) { }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        instance = this;
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(10, 10, 13));
        web = new WebView(this);
        root.addView(web);
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime() | WindowInsets.Type.displayCutout());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (uploadCallback != null) uploadCallback.onReceiveValue(null);
                uploadCallback = callback;
                Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
                pick.addCategory(Intent.CATEGORY_OPENABLE);
                pick.setType("video/*");
                pick.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                try { startActivityForResult(Intent.createChooser(pick, "Video seç"), VIDEO_PICK_REQUEST); return true; }
                catch (RuntimeException ex) { uploadCallback = null; callback.onReceiveValue(null); return false; }
            }
        });
        // Yalnızca uygulamanın içindeki sayfa yüklenir.
        web.addJavascriptInterface(new Bridge(), "Android");
        web.loadUrl("file:///android_asset/index.html");
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
    }

    private void showUnlockDialog() {
        if (isFinishing() || !Lock.hasPassword(this)) {
            Toast.makeText(this, "Önce engelleme şifresi belirle.", Toast.LENGTH_SHORT).show();
            return;
        }
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint("Engelleme şifresi");
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        input.setPadding(pad, pad / 2, pad, pad / 2);
        new AlertDialog.Builder(this)
            .setTitle("Kilidi kapat")
            .setMessage("Erken kapatmak için şifreni gir.")
            .setView(input)
            .setNegativeButton("Vazgeç", (d, w) -> {})
            .setPositiveButton("Kilidi kapat", (d, w) -> {
                if (Lock.verifyPassword(this, input.getText().toString())) {
                    Lock.unlockAll(this);
                    stopService(new Intent(this, LockService.class));
                    deliver();
                    Toast.makeText(this, "Engelleme kapatıldı.", Toast.LENGTH_SHORT).show();
                } else {
                    Toast.makeText(this, "Şifre yanlış. Engelleme devam ediyor.", Toast.LENGTH_LONG).show();
                }
            }).show();
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == VIDEO_PICK_REQUEST) {
            if (uploadCallback != null) {
                Uri[] chosen = null;
                if (result == RESULT_OK && data != null) {
                    if (data.getClipData() != null) {
                        ClipData clip = data.getClipData(); chosen = new Uri[clip.getItemCount()];
                        for (int i = 0; i < clip.getItemCount(); i++) chosen[i] = clip.getItemAt(i).getUri();
                    } else if (data.getData() != null) chosen = new Uri[]{data.getData()};
                }
                uploadCallback.onReceiveValue(chosen); uploadCallback = null;
            }
            return;
        }
        if (code == 3) { if (Lock.wanted(this)) LockService.start(this); deliver(); }
    }

    private class Bridge {
        @JavascriptInterface public void run(double elapsed) {
            send((long) elapsed, true);
            // Yalnızca yeni başlatırken sor, uygulama açılırken değil.
            if (elapsed < 1000 && TimerService.bubbleWanted(MainActivity.this)) runOnUiThread(MainActivity.this::askOverlay);
        }
        @JavascriptInterface public String lockInfo() { return Lock.info(MainActivity.this); }
        @JavascriptInterface public void setNoNet(boolean on) {
            if (!on && Lock.hasPassword(MainActivity.this) && Lock.locked(MainActivity.this)) return; // kilit sürerken şifresiz kapatılamaz
            Lock.setNoNet(MainActivity.this, on);
        }
        @JavascriptInterface public void askA11y() { open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
        @JavascriptInterface public void setNetBlocked(String json) { Lock.setNetBlocked(MainActivity.this, json); }
        @JavascriptInterface public void askVpn() {
            runOnUiThread(() -> {
                Intent i = android.net.VpnService.prepare(MainActivity.this);
                if (i != null) startActivityForResult(i, 3);
            });
        }
        @JavascriptInterface public boolean dailyStart(int minutes) {
            if (!Lock.hasPassword(MainActivity.this) || Lock.dailyOn(MainActivity.this) || minutes < 1 || minutes > 1439) return false;
            Lock.setDaily(MainActivity.this, true, minutes);
            LockService.start(MainActivity.this);
            return true;
        }
        @JavascriptInterface public boolean hasPassword() { return Lock.hasPassword(MainActivity.this); }
        @JavascriptInterface public boolean setPassword(String password) { return Lock.setPassword(MainActivity.this, password); }
        @JavascriptInterface public boolean changePassword(String current, String next) { return Lock.changePassword(MainActivity.this, current, next); }
        @JavascriptInterface public void requestUnlock() { runOnUiThread(MainActivity.this::showUnlockDialog); }

        @JavascriptInterface public void setBlocked(String json) { Lock.setBlocked(MainActivity.this, json); }
        @JavascriptInterface public boolean lock(double until) {
            boolean ok = Lock.set(MainActivity.this, (long) until);
            if (ok) LockService.start(MainActivity.this);
            return ok;
        }
        @JavascriptInterface public void unlock() {
            if (Lock.hasPassword(MainActivity.this) && Lock.anyOn(MainActivity.this)) return; // şifresiz kaldırılamaz
            Lock.clear(MainActivity.this);
            if (!Lock.wanted(MainActivity.this)) stopService(new Intent(MainActivity.this, LockService.class));
        }
        @JavascriptInterface public void setGoal(int minutes) {
            if (minutes == 0 && Lock.hasPassword(MainActivity.this) && Lock.goal(MainActivity.this) > 0) return;
            Lock.setGoal(MainActivity.this, minutes);
            if (Lock.wanted(MainActivity.this)) LockService.start(MainActivity.this);
            else stopService(new Intent(MainActivity.this, LockService.class));
        }
        @JavascriptInterface public void progress(double saved, double from, double acc) {
            Lock.progress(MainActivity.this, (long) saved, (long) from, (long) acc);
        }
        @JavascriptInterface public void askUsage() { open(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)); }
        @JavascriptInterface public void askDraw() {
            open(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
        }
        @JavascriptInterface public void appInfo() {
            open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
        }
        private void open(Intent i) { try { startActivity(i); } catch (RuntimeException ignored) { } }
        @JavascriptInterface public void theme(boolean light) { runOnUiThread(() -> bars(light)); }
        @JavascriptInterface public String pending() {
            SharedPreferences p = getSharedPreferences("sayac", MODE_PRIVATE);
            String r = p.getString("pending", "");
            p.edit().remove("pending").apply();
            return r;
        }
        @JavascriptInterface public String status() {
            String t = "Android " + Build.VERSION.RELEASE;
            if (Build.VERSION.SDK_INT < 36) return t + " · canlı bildirim için Android 16 gerekiyor";
            return t + " · canlı bildirim izni " + (canPromote() ? "açık" : "kapalı");
        }
        @JavascriptInterface public boolean bubble() { return TimerService.bubbleWanted(MainActivity.this); }
        @JavascriptInterface public void toggleBubble() {
            boolean on = !TimerService.bubbleWanted(MainActivity.this);
            getSharedPreferences("sayac", MODE_PRIVATE).edit().putBoolean("bubble", on).apply();
            if (on) runOnUiThread(() -> { askedOverlay = false; askOverlay(); });
        }
        @JavascriptInterface public void liveSettings() {
            Intent i = new Intent(Build.VERSION.SDK_INT >= 36 && !canPromote()
                    ? Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS : Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            try { startActivity(i); } catch (RuntimeException ignored) { }
        }
        @JavascriptInterface public void pause(double elapsed) { send((long) elapsed, false); }
        @JavascriptInterface public void stop() { stopService(new Intent(MainActivity.this, TimerService.class)); }

        private void send(long elapsed, boolean running) {
            Intent i = new Intent(MainActivity.this, TimerService.class)
                    .putExtra("start", System.currentTimeMillis() - elapsed)
                    .putExtra("elapsed", elapsed)
                    .putExtra("running", running);
            try { startForegroundService(i); } catch (RuntimeException ignored) { }
        }
    }
}
