package com.example.codelab;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import org.json.JSONObject;
import java.util.Locale;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * Keeps the compiler-module download alive while the app is in the background.
 * The actual download thread remains in MainActivity; this foreground service
 * raises the process priority and shows native progress in the notification shade.
 */
public class CompilerDownloadService extends Service {
    private static final String CHANNEL_ID = "compiler_download";
    private static final int NOTIFICATION_ID = 1001;
    private static volatile CompilerDownloadService instance;
    private Handler handler;
    private PowerManager.WakeLock wakeLock;

    public static void start(Context context, String text) {
        try {
            Intent i = new Intent(context, CompilerDownloadService.class);
            i.putExtra("text", text);
            context.startService(i);
        } catch (Exception ignored) {
        }
    }

    public static void updateProgress(JSONObject progress) {
        final CompilerDownloadService s = instance;
        if (s == null || progress == null || s.handler == null) return;
        final String file = progress.optString("file", "");
        final long received = progress.optLong("overallReceived", 0);
        final long total = progress.optLong("overallTotal", 0);
        final int pct = total > 0 ? (int) Math.max(0, Math.min(100, received * 100 / total)) : 0;
        final boolean retrying = progress.optBoolean("retrying", false);
        final String text = (retrying ? "网络中断，正在自动切换线路重试：" : "正在下载：") + (file.isEmpty() ? "模块" : file) +
                (total > 0 ? " · " + pct + "% · " + formatBytes(received) + " / " + formatBytes(total) : "");
        s.handler.post(new Runnable() {
            @Override public void run() {
                s.updateNotification(text, pct, received, total);
            }
        });
    }

    public static void stop(Context context) {
        try {
            context.stopService(new Intent(context, CompilerDownloadService.class));
        } catch (Exception ignored) {
        }
    }

    private static String formatBytes(long bytes) {
        if (bytes >= 1024L * 1024L * 1024L) return String.format(Locale.US, "%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0);
        if (bytes >= 1024L * 1024L) return String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0);
        if (bytes >= 1024L) return Math.round(bytes / 1024.0) + " KB";
        return bytes + " B";
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        handler = new Handler(Looper.getMainLooper());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        instance = this;
        if (handler == null) handler = new Handler(Looper.getMainLooper());
        acquireWakeLock();
        ensureChannel();
        String text = intent == null ? null : intent.getStringExtra("text");
        if (text == null || text.trim().isEmpty()) text = "正在下载模块…";
        try {
            startForeground(NOTIFICATION_ID, buildNotification(text, 0, 0, 0));
        } catch (Exception ignored) {
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void updateNotification(String text, int pct, long received, long total) {
        if (instance != this) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(NOTIFICATION_ID, buildNotification(text, pct, received, total));
        } catch (Exception ignored) {
        }
    }

    private Notification buildNotification(String text, int pct, long received, long total) {
        Notification.Builder b = new Notification.Builder(this)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("i学编程")
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setPriority(Notification.PRIORITY_LOW)
                .setCategory(Notification.CATEGORY_PROGRESS);
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                Method m = Notification.Builder.class.getMethod("setChannelId", String.class);
                m.invoke(b, CHANNEL_ID);
            } catch (Exception ignored) {
            }
        }
        if (total > 0) b.setProgress(100, pct, false);
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT);
        b.setContentIntent(pi);
        return b.build();
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            Class<?> chClass = Class.forName("android.app.NotificationChannel");
            Constructor<?> ctor = chClass.getConstructor(String.class, CharSequence.class, int.class);
            Object channel = ctor.newInstance(CHANNEL_ID, "模块下载", 2);
            Method create = NotificationManager.class.getMethod("createNotificationChannel", chClass);
            create.invoke(nm, channel);
        } catch (Exception ignored) {
        }
    }

    private void acquireWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iStudy:compilerDownload");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) wakeLock.acquire();
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onDestroy() {
        instance = null;
        if (wakeLock != null) {
            try { if (wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
            wakeLock = null;
        }
        try { stopForeground(true); } catch (Exception ignored) {}
        super.onDestroy();
    }
}
