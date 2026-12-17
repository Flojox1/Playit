package com.flojox.ykstakip;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.VpnService;
import android.os.ParcelFileDescriptor;

import java.io.FileInputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/**
 * Seçilen uygulamaların internetini keser. Yalnızca o uygulamaların trafiği bu yerel VPN'e girer,
 * gelen paketler okunup atılır. Diğer uygulamalar etkilenmez.
 */
public class NetService extends VpnService {
    private static volatile Set<String> applied;
    private ParcelFileDescriptor tun;

    /** Kilit sürerken ve internet kesilecek uygulama varsa VPN'i açar, aksi halde kapatır. */
    static void sync(Context c, boolean locked) {
        Set<String> want = Lock.netBlocked(c);
        boolean up = locked && !want.isEmpty() && VpnService.prepare(c) == null;
        if (up) {
            if (applied == null || !applied.equals(want)) {
                try { c.startService(new Intent(c, NetService.class)); } catch (RuntimeException ignored) { }
            }
        } else if (applied != null) {
            c.stopService(new Intent(c, NetService.class));
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        close();
        Set<String> pkgs = Lock.netBlocked(this);
        Builder b = new Builder().setSession("YKS Takip").addAddress("10.77.0.2", 32).addRoute("0.0.0.0", 0)
                .addAddress("fd77::2", 128).addRoute("::", 0).setBlocking(true);
        int count = 0;
        for (String p : pkgs) {
            try { b.addAllowedApplication(p); count++; } catch (PackageManager.NameNotFoundException ignored) { }
        }
        if (count == 0) { stopSelf(); return START_NOT_STICKY; }
        try { tun = b.establish(); } catch (RuntimeException e) { tun = null; }
        if (tun == null) { stopSelf(); return START_NOT_STICKY; }
        applied = new HashSet<>(pkgs);
        final ParcelFileDescriptor fd = tun;
        Thread t = new Thread(() -> {
            byte[] buf = new byte[32767];
            try (FileInputStream in = new FileInputStream(fd.getFileDescriptor())) {
                while (in.read(buf) >= 0) { /* paketler atılır */ }
            } catch (IOException ignored) { }
        }, "net-drain");
        t.setDaemon(true);
        t.start();
        return START_NOT_STICKY;
    }

    private void close() {
        applied = null;
        if (tun != null) { try { tun.close(); } catch (IOException ignored) { } tun = null; }
    }

    @Override public void onRevoke() { close(); stopSelf(); }
    @Override public void onDestroy() { close(); super.onDestroy(); }
}
