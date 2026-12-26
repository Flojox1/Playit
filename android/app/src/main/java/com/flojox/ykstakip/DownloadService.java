package com.flojox.ykstakip;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/** İndirme sürerken ekran kapansa da işlemin ve ağın açık kalmasını sağlar. */
public class DownloadService extends Service {
    private static final Handler main = new Handler(Looper.getMainLooper());
    // Yalnızca ana iş parçacığından okunup yazılır.
    private static DownloadService instance;
    private static boolean active;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    static void begin(Context c) {
        Context app = c.getApplicationContext();
        main.post(() -> {
            active = true;
            try { app.startForegroundService(new Intent(app, DownloadService.class)); }
            catch (RuntimeException ignored) { }
        });
    }

    static void end() {
        main.post(() -> {
            active = false;
            if (instance != null) instance.stopSelf();
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        instance = this;
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel("indirme", "İndirmeler", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(ch);
        Notification n = new Notification.Builder(this, "indirme")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Video indiriliyor")
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
                .setOngoing(true)
                .build();
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(2, n);
        } catch (RuntimeException e) {
            stopSelf();
            return START_NOT_STICKY;
        }
        // İndirme, servis başlamadan bittiyse hemen kapan.
        if (!active) { stopSelf(); return START_NOT_STICKY; }
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager.class)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ykstakip:indirme");
            wakeLock.acquire(6 * 60 * 60 * 1000L);
            wifiLock = getApplicationContext().getSystemService(WifiManager.class)
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ykstakip:indirme");
            wifiLock.acquire();
        }
        return START_NOT_STICKY;
    }

    // Android 15+, dataSync servisine günlük süre sınırı koyar.
    @Override
    public void onTimeout(int startId, int fgsType) { stopSelf(); }

    @Override
    public void onDestroy() {
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
