package com.flojox.ykstakip;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Date;
import java.util.Set;

/** Kilit süresince öndeki uygulamaya bakar, engelliyse üstünü kapatır. */
public class LockService extends Service {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private View cover;
    private String front = "";
    private long since;
    private Set<String> blocked;
    private String shownText = "";

    static void start(Context c) {
        try { c.startForegroundService(new Intent(c, LockService.class)); } catch (RuntimeException ignored) { }
    }

    private final Runnable check = new Runnable() {
        @Override
        public void run() {
            long now = System.currentTimeMillis();
            if (!Lock.wanted(LockService.this)) { Lock.clear(LockService.this); stopSelf(); return; }
            boolean screen = getSystemService(PowerManager.class).isInteractive();
            boolean locked = Lock.timeOpen(LockService.this) || Lock.goalOpen(LockService.this) || Lock.dailyOpen(LockService.this);
            // Kullanıcı kilit sürerken yeni uygulama eklediyse listeyi gecikmeden yenile.
            blocked = Lock.blocked(LockService.this);
            NetService.sync(LockService.this, locked);
            String text = text();
            if (!text.equals(shownText)) getSystemService(NotificationManager.class).notify(2, notification());
            UsageEvents events = getSystemService(UsageStatsManager.class).queryEvents(since, now);
            UsageEvents.Event e = new UsageEvents.Event();
            while (events != null && events.getNextEvent(e))
                if (e.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED) front = e.getPackageName();
            since = now - 1000;
            if (locked && screen && blocked.contains(front)) show(); else hide();
            handler.postDelayed(this, screen ? 700 : 5000);
        }
    };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationChannel ch = new NotificationChannel("kilit", "Odak kilidi", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
        Notification n = notification();
        if (Build.VERSION.SDK_INT >= 34) startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(2, n);
        blocked = Lock.blocked(this);
        since = System.currentTimeMillis() - 60 * 60 * 1000;
        handler.removeCallbacks(check);
        handler.post(check);
        return START_STICKY;
    }

    private String text() {
        if (Lock.timeOpen(this)) return end() + "'e kadar kilitli";
        if (Lock.dailyOpen(this)) return "Günlük engel " + Lock.dailyText(this) + "'e kadar";
        if (Lock.goalOpen(this)) return "Bugün " + Lock.studied(this) / 60000 + " / " + Lock.goal(this) + " dk çalışıldı";
        if (Lock.dailyOn(this)) return "Günlük engel yarın 00:00'da yeniden başlar";
        return "Bugünkü hedef tamam";
    }

    private Notification notification() {
        shownText = text();
        PendingIntent open = PendingIntent.getActivity(this, 10, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, "kilit")
                .setSmallIcon(R.drawable.ic_timer)
                .setContentTitle("Odak kilidi")
                .setContentText(shownText)
                .setContentIntent(open)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .build();
    }

    private String end() { return DateFormat.getTimeFormat(this).format(new Date(Lock.until(this))); }

    private void show() {
        if (cover != null || !Settings.canDrawOverlays(this)) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(Color.rgb(10, 10, 13));
        box.setClickable(true);
        TextView t = new TextView(this);
        t.setText("Ders zamanı\n\n" + (Lock.timeOpen(this) ? "Bu uygulama " + end() + "'e kadar kilitli."
                : Lock.dailyOpen(this) ? "Bu uygulama bugün " + Lock.dailyText(this) + "'e kadar kilitli."
                : "Açmak için bugün " + Math.max(1, Lock.goal(this) - Lock.studied(this) / 60000) + " dakika daha çalış."));
        t.setTextColor(Color.WHITE);
        t.setTextSize(22);
        t.setGravity(Gravity.CENTER);
        t.setPadding(48, 48, 48, 48);
        box.addView(t);
        Button home = new Button(this);
        home.setText("Ana ekrana dön");
        home.setOnClickListener(v -> {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            front = "";
            hide();
        });
        box.addView(home, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        Button study = new Button(this);
        study.setText("Sayacı aç");
        study.setOnClickListener(v -> {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            front = "";
            hide();
        });
        box.addView(study, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.OPAQUE);
        try { getSystemService(WindowManager.class).addView(box, p); cover = box; } catch (RuntimeException ignored) { }
    }

    private void hide() {
        if (cover == null) return;
        getSystemService(WindowManager.class).removeView(cover);
        cover = null;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(check);
        NetService.sync(this, false);
        hide();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
