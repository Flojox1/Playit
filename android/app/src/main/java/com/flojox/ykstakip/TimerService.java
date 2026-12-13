package com.flojox.ykstakip;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.text.format.DateUtils;

public class TimerService extends Service {
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        boolean running = intent.getBooleanExtra("running", true);
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel("sayac", "Sayaç", NotificationManager.IMPORTANCE_DEFAULT);
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, "sayac")
                .setSmallIcon(R.drawable.ic_timer)
                .setContentTitle(running ? "Ders çalışıyorsun" : "Duraklatıldı")
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_STOPWATCH);
        if (running) {
            // Süreyi Android kendisi sayar.
            b.setWhen(intent.getLongExtra("start", System.currentTimeMillis())).setShowWhen(true).setUsesChronometer(true);
        } else {
            b.setShowWhen(false).setContentText(DateUtils.formatElapsedTime(intent.getLongExtra("elapsed", 0) / 1000));
        }
        // Android 16+: durum çubuğunda canlı süre
        b.getExtras().putBoolean("android.requestPromotedOngoing", true);
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, b.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(1, b.build());
        return START_REDELIVER_INTENT;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
