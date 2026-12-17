package com.flojox.ykstakip;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.provider.Settings;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.Icon;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.Chronometer;
import android.text.format.DateUtils;

public class TimerService extends Service {
    private static TimerService instance;
    private Chronometer bubble;
    private boolean running;
    private long start, elapsed;

    static boolean bubbleWanted(Context c) {
        // Android 16+ can show the timer as a system Live Update, so the overlay is off by default.
        return c.getSharedPreferences("sayac", MODE_PRIVATE).getBoolean("bubble", Build.VERSION.SDK_INT < 36);
    }

    static void refresh() { if (instance != null) instance.drawBubble(); }

    /** Optional floating timer shown over other apps. */
    private void drawBubble() {
        WindowManager wm = getSystemService(WindowManager.class);
        if (MainActivity.visible || !bubbleWanted(this) || !Settings.canDrawOverlays(this)) { removeBubble(); return; }
        if (bubble == null) {
            float dp = getResources().getDisplayMetrics().density;
            Chronometer c = new Chronometer(this);
            c.setTextColor(Color.WHITE);
            c.setTextSize(16);
            c.setPadding((int) (14 * dp), (int) (5 * dp), (int) (14 * dp), (int) (5 * dp));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.rgb(79, 70, 229));
            bg.setCornerRadius(20 * dp);
            c.setBackground(bg);
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
            p.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            float[] down = new float[4];
            c.setOnTouchListener((v, e) -> {
                if (e.getAction() == MotionEvent.ACTION_DOWN) {
                    down[0] = e.getRawX(); down[1] = e.getRawY(); down[2] = p.x; down[3] = p.y;
                } else if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    p.x = (int) (down[2] + e.getRawX() - down[0]);
                    p.y = (int) (down[3] + e.getRawY() - down[1]);
                    wm.updateViewLayout(v, p);
                } else if (e.getAction() == MotionEvent.ACTION_UP
                        && Math.hypot(e.getRawX() - down[0], e.getRawY() - down[1]) < 10 * dp) {
                    startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                }
                return true;
            });
            try { wm.addView(c, p); } catch (RuntimeException ignored) { return; }
            bubble = c;
        }
        bubble.stop();
        long past = running ? System.currentTimeMillis() - start : elapsed;
        bubble.setBase(SystemClock.elapsedRealtime() - past);
        if (running) bubble.start();
        bubble.setAlpha(running ? 1f : 0.6f);
    }

    private void removeBubble() {
        if (bubble == null) return;
        bubble.stop();
        getSystemService(WindowManager.class).removeView(bubble);
        bubble = null;
    }

    @Override
    public void onDestroy() {
        removeBubble();
        instance = null;
        super.onDestroy();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) { stopSelf(); return START_NOT_STICKY; }
        running = intent.getBooleanExtra("running", true);
        start = intent.getLongExtra("start", System.currentTimeMillis());
        elapsed = intent.getLongExtra("elapsed", 0);
        instance = this;
        String action = intent.getAction();
        if (action != null) {
            long now = System.currentTimeMillis();
            long past = running ? now - start : elapsed;
            boolean finish = action.equals("finish");
            running = !finish && !running;
            elapsed = past;
            start = now - past;
            getSharedPreferences("sayac", MODE_PRIVATE).edit().putString("pending",
                    "{\"s\":\"" + (finish ? "finish" : running ? "run" : "pause") + "\",\"e\":" + past + ",\"at\":" + now + "}").apply();
            Lock.timer(this, finish ? "finish" : running ? "run" : "pause", past);
            MainActivity.deliver();
            if (finish) {
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                return START_NOT_STICKY;
            }
        }

        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel("sayac", "Sayaç", NotificationManager.IMPORTANCE_DEFAULT);
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);

        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, "sayac")
                .setSmallIcon(R.drawable.ic_timer)
                .setContentTitle(running ? "Ders çalışıyorsun" : "Duraklatıldı")
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_STOPWATCH);

        if (running) {
            // Android renders and advances the elapsed time itself, including in the Live Update chip.
            b.setWhen(start).setShowWhen(true).setUsesChronometer(true);
        } else {
            b.setShowWhen(false).setContentText(DateUtils.formatElapsedTime(elapsed / 1000));
        }

        b.addAction(button(running ? "Duraklat" : "Devam et", "toggle", 1));
        b.addAction(button("Bitir", "finish", 2));

        // Use the documented Live Update extra instead of the API 36.1 Builder method.
        // This keeps the project buildable with compileSdk 36 while requesting promotion on Android 16.
        // A paused timer is deliberately not promoted: Live Updates are for active, ongoing work.
        if (Build.VERSION.SDK_INT >= 36) {
            b.getExtras().putBoolean("android.requestPromotedOngoing", running);
            // Samsung One UI 8.5+: izin listesine girmeden durum çubuğunda hap göstermek için.
            // "ongoingActivityNoti.style" bilerek eklenmedi, eklenirse bu yol devre dışı kalır.
            b.getExtras().putBoolean("android.ongoingActivityNoti.automation", running);
        }

        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        Notification notification = b.build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1, notification);
        }
        drawBubble();
        return START_REDELIVER_INTENT;
    }

    private Notification.Action button(String label, String action, int code) {
        Intent i = new Intent(this, TimerService.class).setAction(action)
                .putExtra("running", running).putExtra("start", start).putExtra("elapsed", elapsed);
        PendingIntent p = PendingIntent.getService(this, code, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_timer), label, p).build();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
