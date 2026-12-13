package com.flojox.ykstakip;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.view.WindowInsets;

public class MainActivity extends Activity {
    private WebView web;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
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
        web.setWebChromeClient(new WebChromeClient());
        // Yalnızca uygulamanın içindeki sayfa yüklenir.
        web.addJavascriptInterface(new Bridge(), "Android");
        web.loadUrl("file:///android_asset/index.html");
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1);
    }

    private class Bridge {
        @JavascriptInterface public void run(double elapsed) { send((long) elapsed, true); }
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
