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
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs AI document-to-question-bank conversion off the WebView thread.
 * Jobs use native HTTP threads, so switching apps does not cancel the request.
 * Up to four jobs run at once; completed results are retained until the page
 * acknowledges or drains them.
 */
public class AiConvertService extends Service {
    private static final String CHANNEL_ID = "ai_conversion";
    private static final int NOTIFICATION_ID = 1002;
    private static final int WORKERS = 3;
    private static final int MAX_ATTEMPTS = 5;
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private static final String ENDPOINT = "https://api.deepseek.com/chat/completions";
    private static final String DEFAULT_MODEL = "deepseek-chat";
    private static final ConcurrentHashMap<String, String> RESULTS = new ConcurrentHashMap<>();
    private final AtomicInteger active = new AtomicInteger(0);
    private ExecutorService executor;
    private Handler handler;
    private PowerManager.WakeLock wakeLock;

    public static boolean submit(Context context, String jobId, String apiKey, String prompt) {
        return submit(context, jobId, apiKey, prompt, "", 32000);
    }

    public static boolean submit(Context context, String jobId, String apiKey, String prompt, String systemPrompt, int maxTokens) {
        return submit(context, jobId, apiKey, prompt, systemPrompt, maxTokens, ENDPOINT, DEFAULT_MODEL);
    }

    public static boolean submit(Context context, String jobId, String apiKey, String prompt, String systemPrompt, int maxTokens, String endpoint, String model) {
        try {
            Intent i = new Intent(context, AiConvertService.class);
            i.putExtra("jobId", jobId == null ? "" : jobId);
            i.putExtra("apiKey", apiKey == null ? "" : apiKey);
            i.putExtra("prompt", prompt == null ? "" : prompt);
            i.putExtra("systemPrompt", systemPrompt == null ? "" : systemPrompt);
            i.putExtra("maxTokens", maxTokens);
            i.putExtra("endpoint", endpoint == null || endpoint.trim().isEmpty() ? ENDPOINT : endpoint.trim());
            i.putExtra("model", model == null || model.trim().isEmpty() ? DEFAULT_MODEL : model.trim());
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    Method m = Context.class.getMethod("startForegroundService", Intent.class);
                    m.invoke(context, i);
                    return true;
                } catch (Exception ignored) {
                }
            }
            context.startService(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static String drainResults() {
        JSONObject out = new JSONObject();
        try {
            for (Map.Entry<String, String> e : RESULTS.entrySet()) {
                out.put(e.getKey(), e.getValue());
            }
        } catch (Exception ignored) {
        }
        return out.toString();
    }

    public static void ack(String jobId) {
        if (jobId != null) RESULTS.remove(jobId);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        executor = Executors.newFixedThreadPool(WORKERS);
        handler = new Handler(Looper.getMainLooper());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureChannel();
        acquireWakeLock();
        String jobId = intent == null ? "" : intent.getStringExtra("jobId");
        String apiKey = intent == null ? "" : intent.getStringExtra("apiKey");
        String prompt = intent == null ? "" : intent.getStringExtra("prompt");
        String systemPrompt = intent == null ? "" : intent.getStringExtra("systemPrompt");
        int maxTokens = intent == null ? 32000 : intent.getIntExtra("maxTokens", 32000);
        String endpoint = intent == null ? "" : intent.getStringExtra("endpoint");
        String model = intent == null ? "" : intent.getStringExtra("model");
        if (endpoint == null || endpoint.trim().isEmpty()) endpoint = ENDPOINT;
        if (model == null || model.trim().isEmpty()) model = DEFAULT_MODEL;
        if (jobId == null) jobId = "";
        if (apiKey == null) apiKey = "";
        if (prompt == null) prompt = "";
        if (systemPrompt == null) systemPrompt = "";
        if (maxTokens < 1000 || maxTokens > 32000) maxTokens = 32000;
        if (!jobId.isEmpty()) active.incrementAndGet();
        try {
            startForeground(NOTIFICATION_ID, buildNotification(active.get()));
        } catch (Exception ignored) {
        }
        if (jobId.isEmpty()) {
            if (active.get() == 0) {
                stopForeground(true);
                stopSelf();
            }
            return START_NOT_STICKY;
        }
        final String fid = jobId;
        final String fkey = apiKey;
        final String fprompt = prompt;
        final String fsystem = systemPrompt;
        final int fmax = maxTokens;
        final String fendpoint = endpoint;
        final String fmodel = model;
        try {
            executor.execute(new Runnable() {
                @Override
                public void run() {
                    String result;
                    if (fprompt.trim().isEmpty()) {
                        result = errorResult(0, "文档内容为空");
                    } else if (fkey.trim().isEmpty()) {
                        result = errorResult(0, "请先在 AI 设置中填写 API Key");
                    } else {
                        result = convertWithRetry(fkey, fprompt, fsystem, fmax, fendpoint, fmodel);
                    }
                    RESULTS.put(fid, result);
                    MainActivity.deliverAiResult(fid, result);
                    final int left = active.decrementAndGet();
                    if (handler != null) {
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (left <= 0) {
                                    releaseWakeLock();
                                    try { stopForeground(true); } catch (Exception ignored) {}
                                    stopSelf();
                                } else {
                                    updateNotification(left);
                                }
                            }
                        });
                    }
                }
            });
        } catch (Exception e) {
            active.decrementAndGet();
            RESULTS.put(fid, errorResult(0, "无法启动转换线程：" + e.getMessage()));
            MainActivity.deliverAiResult(fid, RESULTS.get(fid));
            if (active.get() == 0) {
                releaseWakeLock();
                try { stopForeground(true); } catch (Exception ignored) {}
                stopSelf();
            }
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private String convertWithRetry(String apiKey, String prompt, String systemPrompt, int maxTokens, String endpoint, String model) {
        JSONObject last = null;
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            last = postOnce(apiKey, prompt, systemPrompt, maxTokens, endpoint, model, true);
            if (last != null && !last.optBoolean("ok", false) && last.optInt("status", 0) == 400 && needsJsonModeFallback(last.optString("error", ""))) {
                last = postOnce(apiKey, prompt, systemPrompt, maxTokens, endpoint, model, false);
            }
            if (last != null) {
                if (last.optBoolean("ok", false)) return last.toString();
                int status = last.optInt("status", 0);
                boolean retryable = status == 0 || status == 408 || status == 429 || status >= 500;
                if (!retryable || attempt == MAX_ATTEMPTS - 1) return last.toString();
            }
            try {
                Thread.sleep(2000L * (attempt + 1));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return errorResult(0, "转换已中断");
            }
        }
        return last == null ? errorResult(0, "AI 转换失败") : last.toString();
    }

    private JSONObject postOnce(String apiKey, String prompt, String systemPrompt, int maxTokens, String endpoint, String model, boolean jsonMode) {
        int status = 0;
        HttpURLConnection conn = null;
        try {
            JSONObject body = new JSONObject();
            body.put("model", model == null || model.trim().isEmpty() ? DEFAULT_MODEL : model.trim());
            body.put("temperature", 0.1);
            body.put("max_tokens", maxTokens);
            if (jsonMode) {
                JSONObject responseFormat = new JSONObject();
                responseFormat.put("type", "json_object");
                body.put("response_format", responseFormat);
            }
            JSONArray messages = new JSONArray();
            if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
                JSONObject systemMessage = new JSONObject();
                systemMessage.put("role", "system");
                systemMessage.put("content", systemPrompt);
                messages.put(systemMessage);
            }
            JSONObject message = new JSONObject();
            message.put("role", "user");
            message.put("content", prompt);
            messages.put(message);
            body.put("messages", messages);
            final byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);

            URL url = new URL(endpoint == null || endpoint.trim().isEmpty() ? ENDPOINT : endpoint.trim());
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(600000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setFixedLengthStreamingMode(payload.length);
            OutputStream os = conn.getOutputStream();
            try {
                os.write(payload);
                os.flush();
            } finally {
                try { os.close(); } catch (Exception ignored) {}
            }
            status = conn.getResponseCode();
            InputStream is = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String text;
            try {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                if (is != null) {
                    byte[] buf = new byte[8192];
                    int n;
                    int total = 0;
                    while ((n = is.read(buf)) > 0) {
                        if (total + n > MAX_RESPONSE_BYTES) {
                            int take = Math.max(0, MAX_RESPONSE_BYTES - total);
                            if (take > 0) bo.write(buf, 0, take);
                            total += take;
                            break;
                        }
                        bo.write(buf, 0, n);
                        total += n;
                    }
                }
                text = new String(bo.toByteArray(), StandardCharsets.UTF_8);
            } finally {
                if (is != null) try { is.close(); } catch (Exception ignored) {}
            }
            JSONObject out = new JSONObject();
            out.put("status", status);
            if (status >= 200 && status < 300) {
                JSONObject root = new JSONObject(text);
                JSONArray choices = root.optJSONArray("choices");
                JSONObject choice = choices != null && choices.length() > 0 ? choices.optJSONObject(0) : null;
                JSONObject choiceMessage = choice == null ? null : choice.optJSONObject("message");
                String content = choiceMessage == null ? "" : choiceMessage.optString("content", "");
                String finishReason = choice == null ? "" : choice.optString("finish_reason", "");
                out.put("ok", true);
                out.put("content", content);
                out.put("finishReason", finishReason);
            } else {
                out.put("ok", false);
                out.put("error", extractApiError(text, status));
            }
            return out;
        } catch (Exception e) {
            try {
                JSONObject err = new JSONObject();
                err.put("ok", false);
                err.put("status", status);
                err.put("error", e.getClass().getSimpleName() + ": " + (e.getMessage() == null ? "" : e.getMessage()));
                return err;
            } catch (Exception ignored) {
                return null;
            }
        } finally {
            if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
        }
    }

    private static boolean needsJsonModeFallback(String error) {
        String s = error == null ? "" : error.toLowerCase(java.util.Locale.US);
        return s.contains("response_format") || s.contains("json_object") || s.contains("json mode") || s.contains("json模式") || s.contains("response format");
    }

    private static String extractApiError(String text, int status) {
        String message = "";
        try {
            JSONObject root = new JSONObject(text == null ? "" : text);
            JSONObject error = root.optJSONObject("error");
            if (error != null) message = error.optString("message", "");
            if (message.isEmpty()) message = root.optString("message", "");
        } catch (Exception ignored) {
        }
        if (message == null) message = "";
        if (message.length() > 300) message = message.substring(0, 300);
        return "AI 转换失败（HTTP " + status + "）" + (message.isEmpty() ? "" : "：" + message);
    }

    private static String errorResult(int status, String message) {
        try {
            JSONObject out = new JSONObject();
            out.put("ok", false);
            out.put("status", status);
            out.put("error", message == null ? "AI 转换失败" : message);
            return out.toString();
        } catch (Exception e) {
            return "{\"ok\":false,\"error\":\"AI 转换失败\"}";
        }
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            Class<?> chClass = Class.forName("android.app.NotificationChannel");
            Constructor<?> ctor = chClass.getConstructor(String.class, CharSequence.class, int.class);
            Object channel = ctor.newInstance(CHANNEL_ID, "AI 转换", 2);
            Method create = NotificationManager.class.getMethod("createNotificationChannel", chClass);
            create.invoke(nm, channel);
        } catch (Exception ignored) {
        }
    }

    private Notification buildNotification(int count) {
        String text = count > 0 ? ("后台转换中 · " + count + " 个任务") : "准备 AI 转换…";
        Notification.Builder b = new Notification.Builder(this)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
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
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_UPDATE_CURRENT);
        b.setContentIntent(pi);
        return b.build();
    }

    private void updateNotification(int count) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(NOTIFICATION_ID, buildNotification(count));
        } catch (Exception ignored) {
        }
    }

    private void acquireWakeLock() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "iStudy:aiConversion");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) wakeLock.acquire();
        } catch (Exception ignored) {
        }
    }

    private void releaseWakeLock() {
        if (wakeLock != null) {
            try { if (wakeLock.isHeld()) wakeLock.release(); } catch (Exception ignored) {}
            wakeLock = null;
        }
    }

    @Override
    public void onDestroy() {
        if (executor != null) {
            try { executor.shutdown(); } catch (Exception ignored) {}
        }
        releaseWakeLock();
        try { stopForeground(true); } catch (Exception ignored) {}
        super.onDestroy();
    }
}
