package com.flojox.ykstakip;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Kilit sürerken internet açma yollarını kapatır: bildirim paneli (hızlı ayarlar) ve Ayarlar uygulaması.
 * Yalnızca bu iki uygulamanın penceresine bakar, başka bir şey okumaz ya da kaydetmez.
 */
public class BlockService extends AccessibilityService {
    private static final String[] TILES = {"Wi-Fi", "Wi‑Fi", "Mobil veri", "Uçak modu", "İnternet", "Internet", "Mobile data", "Airplane"};
    private long last;

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        CharSequence cs = e.getPackageName();
        if (cs == null) return;
        String pkg = cs.toString();
        boolean settings = pkg.equals("com.android.settings") || pkg.startsWith("com.samsung.android.settings");
        boolean ui = pkg.equals("com.android.systemui");
        if (!settings && !ui) return;
        if (!Lock.noNet(this) || !Lock.locked(this)) return;
        long now = System.currentTimeMillis();
        if (now - last < 600) return;
        if (ui && !tilesVisible()) return;
        last = now;
        performGlobalAction(GLOBAL_ACTION_HOME);
    }

    private boolean tilesVisible() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        for (String k : TILES) if (!root.findAccessibilityNodeInfosByText(k).isEmpty()) return true;
        return false;
    }

    @Override public void onInterrupt() { }
}
