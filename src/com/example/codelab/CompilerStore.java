package com.example.codelab;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Downloads optional local-compiler module files into the app's private storage.
 * It deliberately does not unpack or execute anything yet; that is the next runtime layer.
 */
public class CompilerStore {
    public interface ProgressListener {
        void onProgress(JSONObject progress);
    }

    private final File dir;
    private volatile boolean cancelled = false;
    private volatile boolean downloading = false;
    private volatile boolean importing = false;
    private volatile long cancelEpoch = 0;
    private volatile HttpURLConnection activeConnection;
    private volatile InputStream activeInput;
    private volatile JSONObject lastProgress;

    public CompilerStore(File dir) {
        this.dir = dir;
        if (!dir.exists()) dir.mkdirs();
    }

    public boolean isDownloading() {
        return downloading;
    }

    public JSONObject status() {
        JSONObject out = new JSONObject();
        try {
            JSONObject files = new JSONObject();
            File[] list = dir.listFiles();
            if (list != null) {
                for (File f : list) {
                    if (f.isFile() && !f.getName().endsWith(".part")) {
                        files.put(f.getName(), f.length());
                    }
                }
            }
            out.put("ok", true);
            out.put("files", files);
            out.put("freeBytes", dir.getUsableSpace());
            out.put("downloading", downloading);
            out.put("importing", importing);
            if (downloading && lastProgress != null) out.put("progress", lastProgress);
        } catch (Exception e) {
            putError(out, e);
        }
        return out;
    }

    public JSONObject speedTest(JSONArray urls) {
        JSONObject out = new JSONObject();
        String last = "测速失败";
        JSONObject best = null;
        double bestSpeed = -1;
        try {
            if (urls == null || urls.length() == 0) {
                out.put("ok", false);
                out.put("error", "没有测速链接");
                return out;
            }
            for (int i = 0; i < urls.length(); i++) {
                String url = urls.optString(i, "");
                if (url.isEmpty()) continue;
                try {
                    JSONObject one = speedOne(url);
                    double speed = one.optDouble("speed", 0);
                    if (one.optBoolean("ok", false) && speed > bestSpeed) {
                        bestSpeed = speed;
                        best = one;
                    } else if (!one.optBoolean("ok", false)) {
                        last = one.optString("error", last);
                    }
                } catch (Exception e) {
                    last = errText(e);
                }
            }
            if (best != null) return best;
            out.put("ok", false);
            out.put("error", last);
        } catch (Exception e) {
            putError(out, e);
        }
        return out;
    }

    private JSONObject speedOne(String url) throws Exception {
        JSONObject out = new JSONObject();
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = openStream(url, "bytes=0-262143", 6000, 15000);
            in = conn.getInputStream();
            byte[] buf = new byte[32768];
            long bytes = 0;
            long start = System.currentTimeMillis();
            int n;
            while (bytes < 262144 && (n = in.read(buf)) > 0) {
                bytes += n;
            }
            long ms = Math.max(1L, System.currentTimeMillis() - start);
            out.put("ok", bytes > 0);
            out.put("bytes", bytes);
            out.put("ms", ms);
            out.put("speed", bytes * 1000.0 / ms);
            out.put("url", url);
            if (bytes <= 0) out.put("error", "测速没有读到数据");
            return out;
        } finally {
            closeQuietly(in);
            if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
        }
    }

    public JSONObject download(JSONArray specs, ProgressListener listener) {
        return download(specs, listener, cancelEpoch);
    }

    public JSONObject download(JSONArray specs, ProgressListener listener, long baseEpoch) {
        JSONObject out = new JSONObject();
        if (downloading) {
            try {
                out.put("ok", false);
                out.put("error", "已有下载任务在进行");
            } catch (Exception ignored) {}
            return out;
        }
        downloading = true;
        cancelled = false;
        lastProgress = null;
        if (cancelEpoch != baseEpoch) {
            downloading = false;
            try { out.put("ok", false); out.put("error", "已取消"); } catch (Exception ignored) {}
            return out;
        }
        long startedAt = System.currentTimeMillis();
        try {
            if (specs == null) specs = new JSONArray();
            List<JSONObject> pending = new ArrayList<>();
            long plannedBytes = 0;
            for (int i = 0; i < specs.length(); i++) {
                JSONObject spec = specs.optJSONObject(i);
                if (spec == null) continue;
                String name = spec.optString("name", "");
                validateName(name);
                long expected = spec.optLong("size", 0);
                File target = new File(dir, name);
                if (expected > 0 && target.isFile() && target.length() == expected) continue;
                pending.add(spec);
                plannedBytes += Math.max(0, expected);
            }
            if (pending.isEmpty()) {
                out.put("ok", true);
                out.put("filesDownloaded", 0);
                out.put("bytes", 0);
                out.put("elapsedMs", 0);
                return out;
            }
            long usable = dir.getUsableSpace();
            if (usable > 0 && plannedBytes > usable) {
                out.put("ok", false);
                out.put("error", "手机剩余空间不足（约需 " + (plannedBytes / 1024 / 1024) + " MB）");
                return out;
            }
            long overallTotal = plannedBytes;
            long overallReceived = 0;
            int done = 0;
            for (int i = 0; i < pending.size(); i++) {
                if (cancelled || cancelEpoch != baseEpoch) throw new IOException("已取消");
                JSONObject spec = pending.get(i);
                String name = spec.optString("name", "");
                long expected = spec.optLong("size", 0);
                String sha = spec.optString("sha256", "");
                JSONArray urls = spec.optJSONArray("urls");
                long bytes = downloadOne(name, expected, sha, urls, overallReceived, overallTotal, i, pending.size(), done, listener, startedAt);
                overallReceived += bytes;
                done++;
            }
            out.put("ok", true);
            out.put("filesDownloaded", done);
            out.put("bytes", overallReceived);
            out.put("elapsedMs", System.currentTimeMillis() - startedAt);
        } catch (Exception e) {
            putError(out, e);
        } finally {
            downloading = false;
            lastProgress = null;
        }
        return out;
    }

    private long downloadOne(String name, long expected, String sha, JSONArray urls,
                             long overallBase, long overallTotal, int index, int count,
                             int doneCount, ProgressListener listener, long startedAt) throws Exception {
        if (urls == null || urls.length() == 0) throw new IOException("没有下载链接");
        File target = new File(dir, name);
        File temp = new File(dir, name + ".part");
        if (expected > 0 && temp.exists() && temp.length() > expected) temp.delete();
        String last = "下载失败";
        for (int pass = 0; pass < 2; pass++) {
            boolean progressed = false;
            for (int ui = 0; ui < urls.length(); ui++) {
                if (cancelled) throw new IOException("已取消");
                String url = urls.optString(ui, "");
                if (url.isEmpty()) continue;
                long before = temp.exists() ? temp.length() : 0;
                if (expected > 0 && before == expected) {
                    try {
                        String actual = sha256File(temp);
                        if (sha == null || sha.isEmpty() || actual.equalsIgnoreCase(sha)) {
                            publishTemp(temp, target);
                            emitProgress(listener, name, index, count, doneCount + 1, expected, expected,
                                    overallBase + expected, overallTotal, startedAt, overallBase + expected >= overallTotal);
                            return expected;
                        }
                    } catch (Exception e) {
                        last = errText(e);
                    }
                    temp.delete();
                    before = 0;
                }
                HttpURLConnection conn = null;
                InputStream in = null;
                FileOutputStream out = null;
                try {
                    String range = before > 0 ? ("bytes=" + before + "-") : null;
                    conn = openStream(url, range, 12000, 20000, true);
                    int code = conn.getResponseCode();
                    boolean append = before > 0 && code == 206;
                    if (before > 0 && code == 200) {
                        // The server ignored Range; restart this file from zero.
                        before = 0;
                        append = false;
                    }
                    long contentLength = conn.getContentLength();
                    long fileTotal = expected > 0 ? expected : (append && contentLength > 0 ? before + contentLength : contentLength);
                    in = conn.getInputStream();
                    activeInput = in;
                    out = new FileOutputStream(temp, append);
                    byte[] buf = new byte[65536];
                    long received = append ? before : 0;
                    long lastNotify = 0;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (cancelled) throw new IOException("已取消");
                        out.write(buf, 0, n);
                        received += n;
                        long now = System.currentTimeMillis();
                        if (listener != null && (now - lastNotify >= 250 || (fileTotal > 0 && received >= fileTotal))) {
                            lastNotify = now;
                            emitProgress(listener, name, index, count, doneCount, received, fileTotal,
                                    overallBase + received, overallTotal, startedAt, false);
                        }
                    }
                    out.flush();
                    out.close();
                    out = null;
                    in.close();
                    in = null;
                    if (expected > 0 && received != expected) {
                        if (received > expected) temp.delete();
                        throw new IOException("文件大小不符：" + received + " / " + expected);
                    }
                    if (sha != null && !sha.isEmpty()) {
                        String actual = sha256File(temp);
                        if (!actual.equalsIgnoreCase(sha)) {
                            temp.delete();
                            throw new IOException("SHA256 校验失败");
                        }
                    }
                    publishTemp(temp, target);
                    emitProgress(listener, name, index, count, doneCount + 1, received, fileTotal,
                            overallBase + received, overallTotal, startedAt, overallBase + received >= overallTotal);
                    return received;
                } catch (Exception e) {
                    last = errText(e);
                    if (cancelled) throw new IOException("已取消");
                    if (temp.exists() && expected > 0 && temp.length() > expected) temp.delete();
                    long partial = temp.exists() ? temp.length() : 0;
                    emitRetry(listener, name, index, count, doneCount, partial,
                            expected > 0 ? expected : 0, overallBase + partial, overallTotal, startedAt);
                } finally {
                    if (activeInput == in) activeInput = null;
                    if (activeConnection == conn) activeConnection = null;
                    closeQuietly(in);
                    closeQuietly(out);
                    if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
                }
                if (temp.exists() && temp.length() > before) progressed = true;
            }
            if (!progressed) break;
        }
        throw new IOException(last);
    }

    private void emitProgress(ProgressListener listener, String name, int index, int count, int doneCount,
                              long fileReceived, long fileTotal, long overallReceived, long overallTotal,
                              long startedAt, boolean finalFile) throws Exception {
        if (listener == null) return;
        JSONObject p = new JSONObject();
        p.put("file", name);
        p.put("index", index);
        p.put("fileCount", count);
        p.put("doneFiles", doneCount);
        p.put("fileReceived", fileReceived);
        p.put("fileTotal", fileTotal);
        p.put("overallReceived", overallReceived);
        p.put("overallTotal", overallTotal);
        p.put("elapsedMs", System.currentTimeMillis() - startedAt);
        if (finalFile) p.put("finalFile", true);
        lastProgress = p;
        listener.onProgress(p);
    }

    private void emitRetry(ProgressListener listener, String name, int index, int count, int doneCount,
                           long fileReceived, long fileTotal, long overallReceived, long overallTotal,
                           long startedAt) throws Exception {
        if (listener == null) return;
        JSONObject p = new JSONObject();
        p.put("file", name);
        p.put("index", index);
        p.put("fileCount", count);
        p.put("doneFiles", doneCount);
        p.put("fileReceived", fileReceived);
        p.put("fileTotal", fileTotal);
        p.put("overallReceived", overallReceived);
        p.put("overallTotal", overallTotal);
        p.put("elapsedMs", System.currentTimeMillis() - startedAt);
        p.put("retrying", true);
        lastProgress = p;
        listener.onProgress(p);
    }

    private void publishTemp(File temp, File target) throws IOException {
        if (target.exists()) target.delete();
        if (temp.renameTo(target)) return;
        FileInputStream fin = new FileInputStream(temp);
        FileOutputStream fout = new FileOutputStream(target);
        try {
            byte[] cp = new byte[65536];
            int m;
            while ((m = fin.read(cp)) > 0) fout.write(cp, 0, m);
            fout.flush();
        } finally {
            closeQuietly(fin);
            closeQuietly(fout);
        }
        temp.delete();
    }

    private String sha256File(File file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return hex(md.digest());
    }

    public JSONObject importStream(InputStream in, String displayName, JSONObject manifest) {
        JSONObject out = new JSONObject();
        if (in == null) return putError(out, "没有可读取的文件");
        if (downloading || importing) return putError(out, "已有下载或导入任务在进行");
        importing = true;
        File temp = new File(dir, ".import-" + System.currentTimeMillis() + ".part");
        try {
            JSONObject knownByName = new JSONObject();
            JSONObject knownBySha = new JSONObject();
            addKnownFile(knownByName, knownBySha, manifest.optJSONObject("bootstrap"));
            JSONObject modules = manifest.optJSONObject("modules");
            if (modules != null) {
                java.util.Iterator<String> it = modules.keys();
                while (it.hasNext()) {
                    String mid = it.next();
                    JSONObject mod = modules.optJSONObject(mid);
                    JSONArray fs = mod == null ? null : mod.optJSONArray("files");
                    if (fs == null) continue;
                    for (int i = 0; i < fs.length(); i++) addKnownFile(knownByName, knownBySha, fs.optJSONObject(i));
                }
            }
            if (knownByName.length() == 0) return putError(out, "模块清单为空");
            String sha;
            long size;
            try (FileOutputStream fo = new FileOutputStream(temp)) {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] buf = new byte[65536];
                int n;
                size = 0;
                while ((n = in.read(buf)) > 0) {
                    fo.write(buf, 0, n);
                    md.update(buf, 0, n);
                    size += n;
                }
                sha = hex(md.digest());
            }
            String display = baseName(displayName);
            JSONObject exact = knownByName.optJSONObject(display);
            if (exact != null) {
                if (!matchesKnown(sha, size, exact)) throw new IOException("文件校验失败：文件名匹配，但大小或 SHA256 不匹配");
                storeTemp(temp, display);
                out.put("ok", true);
                out.put("imported", new JSONArray().put(display));
                out.put("count", 1);
                return out;
            }
            String sameHashName = knownBySha.optString(sha, "");
            if (!sameHashName.isEmpty()) {
                JSONObject expected = knownByName.optJSONObject(sameHashName);
                if (expected == null || !matchesKnown(sha, size, expected)) throw new IOException("文件校验失败");
                storeTemp(temp, sameHashName);
                out.put("ok", true);
                out.put("imported", new JSONArray().put(sameHashName));
                out.put("count", 1);
                return out;
            }
            if (looksLikeZip(temp)) {
                JSONObject bundle = importZipBundle(temp, knownByName);
                if (bundle.optBoolean("ok", false)) return bundle;
                throw new IOException(bundle.optString("error", "压缩包校验失败"));
            }
            throw new IOException("文件不在模块清单中或不是受支持的 zip 模块包");
        } catch (Exception e) {
            putError(out, e);
        } finally {
            importing = false;
            if (temp.exists()) temp.delete();
            closeQuietly(in);
        }
        return out;
    }

    private void addKnownFile(JSONObject byName, JSONObject bySha, JSONObject spec) throws Exception {
        if (spec == null) return;
        String name = baseName(spec.optString("name", ""));
        if (name.isEmpty()) return;
        JSONObject copy = new JSONObject();
        copy.put("name", name);
        copy.put("size", spec.optLong("size", 0));
        copy.put("sha256", spec.optString("sha256", "").toLowerCase());
        byName.put(name, copy);
        if (!copy.optString("sha256", "").isEmpty()) bySha.put(copy.optString("sha256", ""), name);
    }

    private JSONObject importZipBundle(File zipFile, JSONObject knownByName) {
        JSONObject out = new JSONObject();
        Map<String, JSONObject> selected = new LinkedHashMap<>();
        try (ZipFile zf = new ZipFile(zipFile)) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                String name = baseName(e.getName());
                JSONObject expected = knownByName.optJSONObject(name);
                if (expected == null) throw new IOException("压缩包包含不在模块清单中的文件：" + name);
                try (InputStream in = zf.getInputStream(e)) {
                    MessageDigest md = MessageDigest.getInstance("SHA-256");
                    byte[] buf = new byte[65536];
                    int n; long size = 0;
                    while ((n = in.read(buf)) > 0) {
                        md.update(buf, 0, n);
                        size += n;
                    }
                    if (!matchesKnown(hex(md.digest()), size, expected)) throw new IOException("压缩包内文件校验失败：" + name);
                }
                selected.put(name, expected);
            }
            if (selected.isEmpty()) throw new IOException("压缩包里没有模块文件");
            // Second pass: only after every entry has passed validation.
            en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                String name = baseName(e.getName());
                if (!selected.containsKey(name)) continue;
                try (InputStream in = zf.getInputStream(e)) {
                    File target = new File(dir, name);
                    if (target.exists() && target.length() == selected.get(name).optLong("size", 0)) continue;
                    File part = new File(dir, name + ".part");
                    try (FileOutputStream fo = new FileOutputStream(part)) {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
                    }
                    if (target.exists()) target.delete();
                    if (!part.renameTo(target)) {
                        copyFile(part, target);
                        part.delete();
                    }
                }
            }
            JSONArray imported = new JSONArray();
            for (String n : selected.keySet()) imported.put(n);
            out.put("ok", true);
            out.put("imported", imported);
            out.put("count", imported.length());
        } catch (Exception e) {
            putError(out, e);
        }
        return out;
    }

    private boolean matchesKnown(String sha, long size, JSONObject expected) {
        long expSize = expected.optLong("size", 0);
        String expSha = expected.optString("sha256", "").toLowerCase();
        return (expSize <= 0 || expSize == size) && !expSha.isEmpty() && expSha.equals(sha.toLowerCase());
    }

    private boolean looksLikeZip(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[2];
            return in.read(b) == 2 && b[0] == 'P' && b[1] == 'K';
        } catch (Exception e) {
            return false;
        }
    }

    private String baseName(String name) {
        if (name == null) return "";
        String s = name.replace('\\', '/');
        int p = s.lastIndexOf('/');
        if (p >= 0) s = s.substring(p + 1);
        return s.trim();
    }

    private void storeTemp(File temp, String name) throws IOException {
        File target = new File(dir, name);
        if (target.exists()) target.delete();
        if (!temp.renameTo(target)) {
            copyFile(temp, target);
            temp.delete();
        }
    }

    private void copyFile(File from, File to) throws IOException {
        try (InputStream in = new FileInputStream(from); FileOutputStream out = new FileOutputStream(to)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        }
    }

    private JSONObject putError(JSONObject out, String message) {
        try {
            out.put("ok", false);
            out.put("error", message == null ? "未知错误" : message);
        } catch (Exception ignored) {}
        return out;
    }

    public JSONObject delete(JSONArray names) {
        JSONObject out = new JSONObject();
        try {
            int deleted = 0;
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String name = names.optString(i, "");
                    validateName(name);
                    File f = new File(dir, name);
                    if (f.isFile() && f.delete()) deleted++;
                    File part = new File(dir, name + ".part");
                    if (part.isFile()) part.delete();
                }
            }
            out.put("ok", true);
            out.put("deleted", deleted);
        } catch (Exception e) {
            putError(out, e);
        }
        return out;
    }

    public long cancelEpoch() {
        return cancelEpoch;
    }

    public void cancel() {
        cancelled = true;
        cancelEpoch++;
        InputStream in = activeInput;
        if (in != null) closeQuietly(in);
        HttpURLConnection c = activeConnection;
        if (c != null) {
            try { c.disconnect(); } catch (Exception ignored) {}
            activeConnection = null;
        }
    }

    private HttpURLConnection openStream(String urlText, String range) throws Exception {
        return openStream(urlText, range, 30000, 60000);
    }

    private HttpURLConnection openStream(String urlText, String range, int connectMs, int readMs) throws Exception {
        return openStream(urlText, range, connectMs, readMs, false);
    }

    private HttpURLConnection openStream(String urlText, String range, int connectMs, int readMs, boolean track) throws Exception {
        URL current = new URL(urlText);
        HttpURLConnection conn = null;
        for (int hop = 0; hop < 6; hop++) {
            String proto = current.getProtocol();
            if (!"http".equals(proto) && !"https".equals(proto)) throw new IOException("仅支持 http/https");
            conn = (HttpURLConnection) current.openConnection();
            if (track) activeConnection = conn;
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectMs);
            conn.setReadTimeout(readMs);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36");
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (range != null) conn.setRequestProperty("Range", range);
            int code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                if (track && activeConnection == conn) activeConnection = null;
                conn.disconnect();
                conn = null;
                if (loc == null || loc.isEmpty()) throw new IOException("重定向缺少 Location");
                current = new URL(current, loc);
                continue;
            }
            if (code != 200 && code != 206) {
                if (track && activeConnection == conn) activeConnection = null;
                try { conn.disconnect(); } catch (Exception ignored) {}
                throw new IOException("HTTP " + code);
            }
            return conn;
        }
        throw new IOException("重定向次数过多");
    }

    private void validateName(String name) throws IOException {
        if (name == null || name.isEmpty() || name.length() > 180 || name.contains("/") || name.contains("\\") || name.equals(".") || name.equals("..")) {
            throw new IOException("非法文件名");
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-' || c == '+' || c == ':';
            if (!ok) throw new IOException("非法文件名");
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) try { c.close(); } catch (Exception ignored) {}
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    private static String errText(Exception e) {
        return (e.getMessage() == null || e.getMessage().isEmpty()) ? e.getClass().getSimpleName() : e.getMessage();
    }

    private static void putError(JSONObject out, Exception e) {
        try {
            out.put("ok", false);
            out.put("error", errText(e));
        } catch (Exception ignored) {}
    }
}
