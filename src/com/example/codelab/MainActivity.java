package com.example.codelab;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.graphics.Color;
import android.hardware.input.InputManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.InputDevice;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.JSONObject;
import org.json.JSONArray;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.Locale;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public class MainActivity extends Activity {
    private static final String[] ICON_THEMES = {"dark","light","onedark","vscode","dracula","github","solarized","catppuccin","gruvbox","onelight",
            "shuawarmlight","shuawarmdark","shuainklight","shuainkdark","shuaswisslight","shuaswissdark",
            "shuaclassiclight","shuaclassicdark","shuaoxfordlight","shuaoxforddark","shuanordiclight","shuanordicdark",
            "shuasakuralight","shuasakuradark","shuacreamlight","shuacreamdark"};
    private static final String[] ICON_ALIASES = {".IconDark",".IconLight",".IconOneDark",".IconVSCode",".IconDracula",".IconGithub",".IconSolarized",".IconCatppuccin",".IconGruvbox",".IconOneLight",
            ".IconShuaWarmLight",".IconShuaWarmDark",".IconShuaInkLight",".IconShuaInkDark",".IconShuaSwissLight",".IconShuaSwissDark",
            ".IconShuaClassicLight",".IconShuaClassicDark",".IconShuaOxfordLight",".IconShuaOxfordDark",".IconShuaNordicLight",".IconShuaNordicDark",
            ".IconShuaSakuraLight",".IconShuaSakuraDark",".IconShuaCreamLight",".IconShuaCreamDark"};
    private static final int REQ_PICK = 1001;
    private static final int REQ_SAVE = 1002;
    private static final int REQ_IMPORT = 1003;
    private WebView webView;
    private static volatile WebView activeWebView;
    private ValueCallback<Uri[]> filePathCallback;
    private byte[] pendingData;
    private String pendingName;
    private String pendingCompilerManifest;
    private volatile String pendingIconTheme;
    private static CompilerStore compilerStore;
    private LocalRuntime localRuntime;
    private static Context appContext;
    private InputManager inputManager;
    private InputManager.InputDeviceListener inputDeviceListener;
    private boolean inputDeviceListenerRegistered = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        appContext = getApplicationContext();
        inputManager = (InputManager) getSystemService(Context.INPUT_SERVICE);
        inputDeviceListener = new InputManager.InputDeviceListener() {
            @Override public void onInputDeviceAdded(int deviceId) { notifyHardwareKeyboard(); }
            @Override public void onInputDeviceRemoved(int deviceId) { notifyHardwareKeyboard(); }
            @Override public void onInputDeviceChanged(int deviceId) { notifyHardwareKeyboard(); }
        };
        webView = new WebView(this);
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setBuiltInZoomControls(false);
        // Honor the page's mobile viewport instead of laying it out at a
        // desktop width on phones; this also keeps the responsive layouts
        // from being clipped at the right edge.
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(false);
        webView.setBackgroundColor(Color.parseColor("#0b0f14"));
        activeWebView = webView;
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request != null && "OPTIONS".equalsIgnoreCase(request.getMethod())) {
                    WebResourceResponse preflight = serveModulePreflight(request.getUrl());
                    if (preflight != null) return preflight;
                }
                WebResourceResponse module = serveModuleFile(request == null ? null : request.getUrl());
                if (module != null) return module;
                return super.shouldInterceptRequest(view, request);
            }
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                notifyHardwareKeyboard();
            }
        });
        webView.addJavascriptInterface(new Saver(), "AndroidSaver");
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = callback;
                try {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    i.setType("*/*");
                    if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    }
                    startActivityForResult(Intent.createChooser(i, "选择文件"), REQ_PICK);
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
            }
        });
        setContentView(webView);
        webView.loadUrl("file:///android_asset/index.html");
    }

    @Override
    protected void onDestroy() {
        unregisterInputDeviceListener();
        if (activeWebView == webView) activeWebView = null;
        if (localRuntime != null) localRuntime.stopAll();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (webView != null) {
            try {
                webView.evaluateJavascript("(function(){ try { if (window.__appHandleBack) return !!window.__appHandleBack(); return !!(window.__examHandleBack && window.__examHandleBack()); } catch(e) { return false; } })()", new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        if (!"true".equals(value)) {
                            MainActivity.super.onBackPressed();
                        }
                    }
                });
                return;
            } catch (Exception e) {
                // Fall through to normal back behavior.
            }
        }
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        unregisterInputDeviceListener();
        if (webView != null) {
            try {
                webView.evaluateJavascript("(function(){ try { if (window.__onAppBackground) return window.__onAppBackground(); } catch(e){} })()", null);
            } catch (Exception ignored) {}
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            try {
                webView.evaluateJavascript("(function(){ try { if (window.__onAppResume) return window.__onAppResume(); } catch(e){} })()", null);
            } catch (Exception ignored) {}
        }
        registerInputDeviceListener();
        notifyHardwareKeyboard();
    }

    @Override
    protected void onStop() {
        super.onStop();
        final String theme = pendingIconTheme;
        pendingIconTheme = null;
        if (theme != null) {
            applyThemeIcon(theme);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_PICK) {
            if (filePathCallback == null) return;
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int n = data.getClipData().getItemCount();
                    results = new Uri[n];
                    for (int i = 0; i < n; i++) results[i] = data.getClipData().getItemAt(i).getUri();
                } else if (data.getData() != null) {
                    results = new Uri[]{ data.getData() };
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
            return;
        }
        if (requestCode == REQ_IMPORT) {
            final String manifestText = pendingCompilerManifest;
            pendingCompilerManifest = null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null) {
                postCompiler("__onCompilerImport", compilerError("已取消导入"));
                return;
            }
            final Uri uri = data.getData();
            new Thread(new Runnable() {
                @Override public void run() {
                    JSONObject result;
                    InputStream in = null;
                    try {
                        String name = importDisplayName(uri);
                        in = getContentResolver().openInputStream(uri);
                        if (in == null) throw new Exception("无法读取所选文件");
                        JSONObject manifest = new JSONObject(manifestText == null ? "{}" : manifestText);
                        result = getCompilerStore().importStream(in, name, manifest);
                    } catch (Exception e) {
                        result = compilerError(e.getMessage());
                    } finally {
                        if (in != null) try { in.close(); } catch (Exception ignored) {}
                    }
                    postCompiler("__onCompilerImport", result);
                }
            }).start();
            return;
        }
        if (requestCode == REQ_SAVE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null && pendingData != null) {
                try {
                    OutputStream os = getContentResolver().openOutputStream(data.getData());
                    os.write(pendingData);
                    os.close();
                    notifyPage("已保存 " + pendingName);
                } catch (Exception e) {
                    notifyPage("保存失败：" + e.getMessage());
                }
            }
            pendingData = null;
            pendingName = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private static String iconAliasFor(String theme) {
        if (theme != null) {
            for (int i = 0; i < ICON_THEMES.length; i++) {
                if (ICON_THEMES[i].equals(theme)) return ICON_ALIASES[i];
            }
        }
        return ICON_ALIASES[0];
    }

    private boolean isIconAliasOn(PackageManager pm, String pkg, String alias) {
        int state = pm.getComponentEnabledSetting(new ComponentName(pkg, pkg + alias));
        if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return true;
        if (state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) return false;
        return ".IconDark".equals(alias);
    }

    private void applyThemeIcon(String theme) {
        String wanted = iconAliasFor(theme);
        PackageManager pm = getPackageManager();
        String pkg = getPackageName();
        boolean selectedOn = isIconAliasOn(pm, pkg, wanted);
        boolean anotherOn = false;
        for (int i = 0; i < ICON_ALIASES.length; i++) {
            if (!ICON_ALIASES[i].equals(wanted) && isIconAliasOn(pm, pkg, ICON_ALIASES[i])) {
                anotherOn = true;
                break;
            }
        }
        if (selectedOn && !anotherOn) return;
        ComponentName selected = new ComponentName(pkg, pkg + wanted);
        if (!selectedOn) {
            pm.setComponentEnabledSetting(selected,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);
        }
        for (int i = 0; i < ICON_ALIASES.length; i++) {
            if (ICON_ALIASES[i].equals(wanted)) continue;
            if (isIconAliasOn(pm, pkg, ICON_ALIASES[i])) {
                pm.setComponentEnabledSetting(new ComponentName(pkg, pkg + ICON_ALIASES[i]),
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
            }
        }
    }

    private static synchronized CompilerStore getCompilerStore() {
        if (compilerStore == null) compilerStore = new CompilerStore(new File(appContext.getFilesDir(), "compiler_modules"));
        return compilerStore;
    }

    private LocalRuntime getLocalRuntime() {
        if (localRuntime == null) {
            localRuntime = new LocalRuntime(getFilesDir(), new File(getFilesDir(), "compiler_modules"));
        }
        return localRuntime;
    }

    static void deliverAiResult(final String jobId, final String resultJson) {
        final WebView view = activeWebView;
        if (view == null) return;
        view.post(new Runnable() {
            @Override public void run() {
                if (activeWebView != view) return;
                try {
                    String js = "window.__onAiConvert && window.__onAiConvert(" +
                        JSONObject.quote(jobId == null ? "" : jobId) + "," +
                        JSONObject.quote(resultJson == null ? "{}" : resultJson) + ");";
                    view.evaluateJavascript(js, null);
                } catch (Exception ignored) {}
            }
        });
    }

    private void postCompiler(final String fn, final JSONObject data) {
        if (webView == null || data == null) return;
        final String js = "window." + fn + " && window." + fn + "(" + JSONObject.quote(data.toString()) + ");";
        webView.post(new Runnable() {
            @Override public void run() {
                try { webView.evaluateJavascript(js, null); } catch (Exception ignored) {}
            }
        });
    }

    private static JSONObject compilerError(String message) {
        JSONObject out = new JSONObject();
        try {
            out.put("ok", false);
            out.put("error", message == null ? "未知错误" : message);
        } catch (Exception ignored) {}
        return out;
    }

    private void notifyPage(final String message) {
        final String js = "window.__appToast && window.__appToast(" + JSONObject.quote(message) + ");";
        webView.post(new Runnable() {
            @Override public void run() {
                webView.evaluateJavascript(js, null);
            }
        });
    }

    private String importDisplayName(Uri uri) {
        String name = "";
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{ OpenableColumns.DISPLAY_NAME }, null, null, null);
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Exception ignored) {}
        }
        if (name == null || name.trim().isEmpty()) name = uri.getLastPathSegment();
        if (name == null || name.trim().isEmpty()) name = "import.bin";
        return name;
    }

    /**
     * Serves downloaded optional modules (PDF.js / Tesseract.js and language models)
     * through a stable virtual HTTPS origin so Web Workers and fetch() can use them.
     */
    private WebResourceResponse serveModuleFile(Uri uri) {
        if (uri == null || !"https".equals(uri.getScheme()) || !"appassets.local".equals(uri.getHost())) return null;
        String path = uri.getPath();
        if (path == null || !path.startsWith("/modules/")) return null;
        String name = path.substring("/modules/".length());
        if (name.isEmpty() || name.length() > 180 || name.indexOf('/') >= 0 || name.indexOf('\\') >= 0 || name.equals("..") || name.equals(".")) {
            return module404();
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-' || c == '+';
            if (!ok) return module404();
        }
        File dir = new File(getFilesDir(), "compiler_modules");
        File file = new File(dir, name);
        try {
            if (!file.getCanonicalFile().getParentFile().equals(dir.getCanonicalFile()) || !file.isFile()) return module404();
            String mime = "application/octet-stream";
            String lower = name.toLowerCase(Locale.US);
            if (lower.endsWith(".js")) mime = "application/javascript";
            else if (lower.endsWith(".wasm")) mime = "application/wasm";
            else if (lower.endsWith(".gz")) mime = "application/gzip";
            else if (lower.endsWith(".json")) mime = "application/json";
            else if (lower.endsWith(".txt")) mime = "text/plain; charset=utf-8";
            Map<String, String> headers = new HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            headers.put("Access-Control-Allow-Headers", "*");
            headers.put("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
            headers.put("Cache-Control", "no-store");
            return new WebResourceResponse(mime, null, 200, "OK", headers, new FileInputStream(file));
        } catch (Exception e) {
            return module404();
        }
    }

    private WebResourceResponse serveModulePreflight(Uri uri) {
        if (uri == null || !"https".equals(uri.getScheme()) || !"appassets.local".equals(uri.getHost())) return null;
        String path = uri.getPath();
        if (path == null || !path.startsWith("/modules/")) return null;
        Map<String, String> headers = new HashMap<>();
        headers.put("Access-Control-Allow-Origin", "*");
        headers.put("Access-Control-Allow-Headers", "*");
        headers.put("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
        return new WebResourceResponse("text/plain", null, 204, "No Content", headers, new ByteArrayInputStream(new byte[0]));
    }

    private WebResourceResponse module404() {
        Map<String, String> headers = new HashMap<>();
        headers.put("Access-Control-Allow-Origin", "*");
        headers.put("Cache-Control", "no-store");
        return new WebResourceResponse("text/plain", "utf-8", 404, "Not Found", headers,
                new ByteArrayInputStream("module not downloaded".getBytes(StandardCharsets.UTF_8)));
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        notifyHardwareKeyboard();
    }

    private void registerInputDeviceListener() {
        if (inputManager == null || inputDeviceListener == null || inputDeviceListenerRegistered) return;
        try {
            inputManager.registerInputDeviceListener(inputDeviceListener, new Handler(Looper.getMainLooper()));
            inputDeviceListenerRegistered = true;
        } catch (Exception ignored) {}
    }

    private void unregisterInputDeviceListener() {
        if (inputManager == null || inputDeviceListener == null || !inputDeviceListenerRegistered) return;
        try { inputManager.unregisterInputDeviceListener(inputDeviceListener); } catch (Exception ignored) {}
        inputDeviceListenerRegistered = false;
    }

    private boolean hasHardwareKeyboard() {
        try {
            InputManager im = inputManager != null ? inputManager : (InputManager) getSystemService(Context.INPUT_SERVICE);
            if (im != null) {
                int[] ids = im.getInputDeviceIds();
                if (ids != null) {
                    for (int id : ids) {
                        InputDevice device = im.getInputDevice(id);
                        if (device == null || device.isVirtual()) continue;
                        int sources = device.getSources();
                        boolean hasKeyboard = (sources & InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD;
                        if (hasKeyboard && device.getKeyboardType() != InputDevice.KEYBOARD_TYPE_NONE) return true;
                    }
                }
            }
        } catch (Exception ignored) {}
        try {
            return getResources().getConfiguration().hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO;
        } catch (Exception e) {
            return false;
        }
    }

    private void hideSoftKeyboard() {
        try {
            if (webView == null) return;
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(webView.getWindowToken(), 0);
        } catch (Exception ignored) {}
    }

    private void notifyHardwareKeyboard() {
        if (webView == null) return;
        webView.post(new Runnable() {
            @Override public void run() {
                if (webView == null) return;
                final boolean connected = hasHardwareKeyboard();
                try {
                    webView.evaluateJavascript("window.__setHardwareKeyboard && window.__setHardwareKeyboard(" + (connected ? "true" : "false") + ");", null);
                } catch (Exception ignored) {}
                if (connected) hideSoftKeyboard();
            }
        });
    }

    private class Saver {
        @JavascriptInterface
        public boolean hasHardwareKeyboard() {
            return MainActivity.this.hasHardwareKeyboard();
        }

        @JavascriptInterface
        public void hideKeyboard() {
            runOnUiThread(new Runnable() {
                @Override public void run() { hideSoftKeyboard(); }
            });
        }

        @JavascriptInterface
        public void setThemeIcon(final String theme) {
            pendingIconTheme = theme;
        }

        @JavascriptInterface
        public void openUrl(final String url) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    try {
                        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
                            notifyPage("仅支持打开 http/https 链接。");
                            return;
                        }
                        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                        startActivity(i);
                    } catch (Exception e) {
                        notifyPage("无法打开浏览器，请手动访问该链接。");
                    }
                }
            });
        }

        @JavascriptInterface
        public void setExamSecure(final boolean secure) {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    try {
                        if (secure) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
                        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
                    } catch (Exception ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void openApiKeyPage() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    try {
                        Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("https://platform.deepseek.com/api_keys"));
                        startActivity(i);
                    } catch (Exception e) {
                        notifyPage("无法打开浏览器，请手动访问 platform.deepseek.com/api_keys。");
                    }
                }
            });
        }

        @JavascriptInterface
        public void readClipboard() {
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    String value = "";
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null && cm.hasPrimaryClip()) {
                            ClipData clip = cm.getPrimaryClip();
                            if (clip != null && clip.getItemCount() > 0) {
                                CharSequence s = clip.getItemAt(0).coerceToText(MainActivity.this);
                                if (s != null) value = s.toString();
                            }
                        }
                    } catch (Exception e) {
                        value = "";
                    }
                    if (value.length() > 4000) value = value.substring(0, 4000);
                    final String payload = "window.__onClipboardRead && window.__onClipboardRead(" + JSONObject.quote(value) + ");";
                    webView.post(new Runnable() {
                        @Override public void run() {
                            webView.evaluateJavascript(payload, null);
                        }
                    });
                }
            });
        }

        @JavascriptInterface
        public boolean aiConvert(final String jobId, final String apiKey, final String prompt) {
            return AiConvertService.submit(getApplicationContext(), jobId, apiKey, prompt);
        }

        @JavascriptInterface
        public boolean aiConvertEx(final String jobId, final String apiKey, final String prompt, final String systemPrompt, final int maxTokens) {
            return AiConvertService.submit(getApplicationContext(), jobId, apiKey, prompt, systemPrompt, maxTokens);
        }

        @JavascriptInterface
        public boolean aiConvertProvider(final String jobId, final String apiKey, final String prompt, final String systemPrompt, final int maxTokens, final String endpoint, final String model) {
            return AiConvertService.submit(getApplicationContext(), jobId, apiKey, prompt, systemPrompt, maxTokens, endpoint, model);
        }

        @JavascriptInterface
        public String aiDrainResults() {
            return AiConvertService.drainResults();
        }

        @JavascriptInterface
        public void aiAck(final String jobId) {
            AiConvertService.ack(jobId);
        }

        @JavascriptInterface
        public void fetchUrl(final String url, final String headersJson, final String callbackId) {
            new Thread(new Runnable() {
                @Override public void run() {
                    JSONObject result = fetchUrlInternal(url, headersJson);
                    final String js = "window.__onLearnFetch && window.__onLearnFetch(" +
                        JSONObject.quote(callbackId) + "," + JSONObject.quote(result.toString()) + ");";
                    webView.post(new Runnable() {
                        @Override public void run() {
                            try { webView.evaluateJavascript(js, null); } catch (Exception ignored) {}
                        }
                    });
                }
            }).start();
        }

        @JavascriptInterface
        public void aiHttp(final String requestId, final String urlText, final String headersJson, final String bodyText) {
            new Thread(new Runnable() {
                @Override public void run() {
                    JSONObject result = new JSONObject();
                    HttpURLConnection conn = null;
                    try {
                        URL url = new URL(urlText == null ? "" : urlText);
                        String proto = url.getProtocol();
                        if (!"http".equals(proto) && !"https".equals(proto)) throw new IllegalArgumentException("仅支持 http/https AI 接口");
                        conn = (HttpURLConnection) url.openConnection();
                        conn.setConnectTimeout(20000);
                        conn.setReadTimeout(180000);
                        conn.setRequestMethod("POST");
                        conn.setDoOutput(true);
                        conn.setRequestProperty("Accept-Encoding", "identity");
                        JSONObject headers = new JSONObject(headersJson == null || headersJson.isEmpty() ? "{}" : headersJson);
                        Iterator<String> keys = headers.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            if (k == null || k.equalsIgnoreCase("Host") || k.equalsIgnoreCase("Content-Length")) continue;
                            conn.setRequestProperty(k, headers.optString(k, ""));
                        }
                        byte[] payload = (bodyText == null ? "" : bodyText).getBytes(StandardCharsets.UTF_8);
                        conn.setFixedLengthStreamingMode(payload.length);
                        OutputStream os = conn.getOutputStream();
                        try {
                            os.write(payload);
                            os.flush();
                        } finally {
                            try { os.close(); } catch (Exception ignored) {}
                        }
                        int status = conn.getResponseCode();
                        InputStream is = null;
                        String text;
                        try {
                            is = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
                            ByteArrayOutputStream bo = new ByteArrayOutputStream();
                            if (is != null) {
                                byte[] buf = new byte[8192];
                                int n, total = 0;
                                while ((n = is.read(buf)) > 0) {
                                    int limit = 16 * 1024 * 1024;
                                    if (total + n > limit) {
                                        int take = Math.max(0, limit - total);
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
                        result.put("status", status);
                        result.put("ok", status >= 200 && status < 300);
                        result.put("content", text);
                    } catch (Exception e) {
                        try {
                            result.put("status", 0);
                            result.put("ok", false);
                            result.put("content", "");
                            result.put("error", e.getClass().getSimpleName() + ": " + (e.getMessage() == null ? "" : e.getMessage()));
                        } catch (Exception ignored) {}
                    } finally {
                        if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
                    }
                    postAiHttp(requestId, result);
                }
            }).start();
        }

        private void postAiHttp(final String requestId, final JSONObject result) {
            if (webView == null || result == null) return;
            final String js = "window.__onAiHttp && window.__onAiHttp(" + JSONObject.quote(requestId == null ? "" : requestId) + "," + JSONObject.quote(result.toString()) + ");";
            webView.post(new Runnable() {
                @Override public void run() {
                    try { webView.evaluateJavascript(js, null); } catch (Exception ignored) {}
                }
            });
        }

        private JSONObject fetchUrlInternal(String urlText, String headersJson) {
            JSONObject out = new JSONObject();
            HttpURLConnection conn = null;
            try {
                URL current = new URL(urlText);
                JSONObject customHeaders = new JSONObject(headersJson == null || headersJson.isEmpty() ? "{}" : headersJson);
                Map<String, Map<String, String>> cookies = new HashMap<String, Map<String, String>>();
                for (int hop = 0; hop < 6; hop++) {
                    String proto = current.getProtocol();
                    if (!"http".equals(proto) && !"https".equals(proto)) {
                        throw new IllegalArgumentException("仅支持 http/https 链接");
                    }
                    conn = (HttpURLConnection) current.openConnection();
                    conn.setInstanceFollowRedirects(false);
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(25000);
                    conn.setRequestMethod("GET");
                    conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36");
                    conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8");
                    conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
                    conn.setRequestProperty("Accept-Encoding", "identity");
                    String host = current.getHost();
                    if (host != null && (host.endsWith("luogu.com.cn") || host.endsWith("luogu.com"))) {
                        conn.setRequestProperty("Referer", "https://www.luogu.com.cn/");
                    } else if (host != null && host.endsWith("codeforces.com")) {
                        conn.setRequestProperty("Referer", "https://codeforces.com/");
                    } else if (host != null && host.endsWith("atcoder.jp")) {
                        conn.setRequestProperty("Referer", "https://atcoder.jp/");
                    }
                    Map<String, String> hostCookies = cookies.get(host);
                    if (hostCookies == null) { hostCookies = new HashMap<String, String>(); cookies.put(host, hostCookies); }
                    if (!hostCookies.isEmpty()) {
                        StringBuilder ck = new StringBuilder();
                        for (Map.Entry<String, String> e : hostCookies.entrySet()) {
                            if (ck.length() > 0) ck.append("; ");
                            ck.append(e.getKey()).append('=').append(e.getValue());
                        }
                        conn.setRequestProperty("Cookie", ck.toString());
                    }
                    Iterator<String> hk = customHeaders.keys();
                    while (hk.hasNext()) {
                        String k = hk.next();
                        if (k == null || k.equalsIgnoreCase("Host") || k.equalsIgnoreCase("Cookie") || k.equalsIgnoreCase("Content-Length")) continue;
                        conn.setRequestProperty(k, customHeaders.optString(k, ""));
                    }
                    int code = conn.getResponseCode();
                    for (Map.Entry<String, List<String>> e : conn.getHeaderFields().entrySet()) {
                        String key = e.getKey();
                        if (key != null && key.equalsIgnoreCase("Set-Cookie")) {
                            for (String val : e.getValue()) {
                                if (val == null) continue;
                                String first = val;
                                int semi = first.indexOf(';');
                                if (semi >= 0) first = first.substring(0, semi);
                                int eq = first.indexOf('=');
                                if (eq > 0) hostCookies.put(first.substring(0, eq).trim(), first.substring(eq + 1).trim());
                            }
                        }
                    }
                    if (code >= 300 && code < 400) {
                        String loc = conn.getHeaderField("Location");
                        conn.disconnect(); conn = null;
                        if (loc == null || loc.isEmpty()) throw new IllegalStateException("重定向缺少 Location");
                        current = new URL(current, loc);
                        continue;
                    }
                    InputStream is = null;
                    try {
                        is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
                        ByteArrayOutputStream bo = new ByteArrayOutputStream();
                        if (is != null) {
                            byte[] buf = new byte[8192];
                            int n; int total = 0;
                            while ((n = is.read(buf)) > 0) {
                                if (total + n > 2000000) {
                                    int take = Math.max(0, 2000000 - total);
                                    if (take > 0) bo.write(buf, 0, take);
                                    total += take;
                                    break;
                                }
                                bo.write(buf, 0, n);
                                total += n;
                            }
                        }
                        String ctype = conn.getContentType();
                        Charset cs = StandardCharsets.UTF_8;
                        if (ctype != null) {
                            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)charset=([^;]+)").matcher(ctype);
                            if (m.find()) {
                                String cn = m.group(1).trim().replace("\"", "").replace("'", "");
                                try { cs = Charset.forName(cn); } catch (Exception ignored) {}
                            }
                        }
                        out.put("ok", code >= 200 && code < 400);
                        out.put("status", code);
                        out.put("url", current.toString());
                        out.put("contentType", ctype == null ? "" : ctype);
                        out.put("body", new String(bo.toByteArray(), cs));
                        return out;
                    } finally {
                        if (is != null) try { is.close(); } catch (Exception ignored) {}
                        if (conn != null) conn.disconnect();
                        conn = null;
                    }
                }
                throw new IllegalStateException("重定向次数过多");
            } catch (Exception e) {
                try {
                    out.put("ok", false);
                    out.put("status", 0);
                    out.put("url", urlText == null ? "" : urlText);
                    out.put("contentType", "");
                    out.put("body", "");
                    out.put("error", e.getClass().getSimpleName() + ": " + (e.getMessage() == null ? "" : e.getMessage()));
                } catch (Exception ignored) {}
                return out;
            } finally {
                if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
            }
        }

        @JavascriptInterface
        public void saveFile(final String name, final String base64, final String mime) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    try {
                        pendingData = Base64.decode(base64, Base64.DEFAULT);
                        pendingName = name;
                        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType(mime == null || mime.isEmpty() ? "application/octet-stream" : mime);
                        i.putExtra(Intent.EXTRA_TITLE, name);
                        startActivityForResult(i, REQ_SAVE);
                    } catch (Exception e) {
                        notifyPage("保存失败：" + e.getMessage());
                    }
                }
            });
        }

        @JavascriptInterface
        public void compilerStatus() {
            new Thread(new Runnable() {
                @Override public void run() {
                    postCompiler("__onCompilerStatus", getCompilerStore().status());
                }
            }).start();
        }

        @JavascriptInterface
        public void compilerSpeedTest(final String urlsJson) {
            new Thread(new Runnable() {
                @Override public void run() {
                    JSONObject result;
                    try {
                        JSONArray urls = new JSONArray(urlsJson == null ? "[]" : urlsJson);
                        result = getCompilerStore().speedTest(urls);
                    } catch (Exception e) {
                        result = compilerError(e.getMessage());
                    }
                    postCompiler("__onCompilerSpeed", result);
                }
            }).start();
        }

        @JavascriptInterface
        public void localStart(final String payloadJson) {
            String id = "";
            try {
                final JSONObject payload = new JSONObject(payloadJson == null ? "{}" : payloadJson);
                id = payload.optString("id", "");
                getLocalRuntime().start(id, payload, new LocalRuntime.EventSink() {
                    @Override public void onEvent(JSONObject event) {
                        postCompiler("__onLocalEvent", event);
                    }
                });
            } catch (Exception e) {
                try {
                    JSONObject event = new JSONObject();
                    event.put("id", id);
                    event.put("type", "done");
                    event.put("ok", false);
                    event.put("exitCode", -1);
                    event.put("cancelled", false);
                    event.put("text", "启动本地运行失败：" + e.getMessage());
                    postCompiler("__onLocalEvent", event);
                } catch (Exception ignored) {}
            }
        }

        @JavascriptInterface
        public void localInput(String id, String text) {
            getLocalRuntime().input(id, text);
        }

        @JavascriptInterface
        public void localStop(String id) {
            getLocalRuntime().stop(id);
        }

        @JavascriptInterface
        public void compilerDownload(final String filesJson) {
            final CompilerStore store = getCompilerStore();
            final Context app = getApplicationContext();
            if (store.isDownloading()) {
                postCompiler("__onCompilerDone", compilerError("已有下载任务在进行"));
                return;
            }
            final long startEpoch = store.cancelEpoch();
            CompilerDownloadService.start(app, "正在下载模块…");
            new Thread(new Runnable() {
                @Override public void run() {
                    JSONObject result;
                    try {
                        JSONArray files = new JSONArray(filesJson == null ? "[]" : filesJson);
                        result = store.download(files, new CompilerStore.ProgressListener() {
                            @Override public void onProgress(JSONObject progress) {
                                CompilerDownloadService.updateProgress(progress);
                                postCompiler("__onCompilerProgress", progress);
                            }
                        }, startEpoch);
                    } catch (Exception e) {
                        result = compilerError(e.getMessage());
                    }
                    boolean alreadyRunning = result != null && !result.optBoolean("ok", false) && "已有下载任务在进行".equals(result.optString("error", ""));
                    if (!alreadyRunning) CompilerDownloadService.stop(app);
                    postCompiler("__onCompilerDone", result);
                }
            }).start();
        }

        @JavascriptInterface
        public void compilerDelete(final String namesJson) {
            new Thread(new Runnable() {
                @Override public void run() {
                    JSONObject result;
                    try {
                        JSONArray names = new JSONArray(namesJson == null ? "[]" : namesJson);
                        result = getCompilerStore().delete(names);
                    } catch (Exception e) {
                        result = compilerError(e.getMessage());
                    }
                    postCompiler("__onCompilerDelete", result);
                }
            }).start();
        }

        @JavascriptInterface
        public void compilerImport(final String manifestJson) {
            pendingCompilerManifest = manifestJson == null ? "{}" : manifestJson;
            runOnUiThread(new Runnable() {
                @Override public void run() {
                    try {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("*/*");
                        startActivityForResult(i, REQ_IMPORT);
                    } catch (Exception e) {
                        pendingCompilerManifest = null;
                        postCompiler("__onCompilerImport", compilerError(e.getMessage()));
                    }
                }
            });
        }

        @JavascriptInterface
        public void compilerCheckStatus() {
            new Thread(new Runnable() {
                @Override public void run() {
                    postCompiler("__onCompilerCheckStatus", getCompilerStore().status());
                }
            }).start();
        }

        @JavascriptInterface
        public void compilerCancelDownload() {
            getCompilerStore().cancel();
        }

        @JavascriptInterface
        public void clearPersonalFiles() {
            try {
                getLocalRuntime().clearPersonalWork();
            } catch (Exception ignored) {}
        }
    }
}
