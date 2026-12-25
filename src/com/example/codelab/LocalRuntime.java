package com.example.codelab;

import android.system.Os;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Local C/C++ execution using the Termux packages downloaded as modules.
 *
 * The Termux bootstrap is unpacked into a private root directory. Packages are
 * unpacked with the bootstrap's own dpkg-deb. For C/C++ the compiler is run
 * without proot by giving clang an explicit sysroot/include/library layout,
 * which keeps the execution layer small and reliable on Android.
 */
public class LocalRuntime {
    public interface EventSink {
        void onEvent(JSONObject event);
    }

    private static final String TERMUX_USR = "/data/data/com.termux/files/usr";
    private static final String TERMUX_HOME = "/data/data/com.termux/files/home";
    private static final String BOOTSTRAP_NAME = "bootstrap-aarch64.zip";
    private static final EventSink NOOP = new EventSink() {
        @Override public void onEvent(JSONObject ignored) {
        }
    };

    private final File filesDir;
    private final File modulesDir;
    private final File rootfs;
    private final File prefix;
    private final File home;
    private final File workDir;
    private final File tmpDir;
    private final File bootstrapMarker;
    private final File debMarker;
    private final Object lock = new Object();

    private volatile String activeId;
    private volatile boolean stopping;
    private volatile Process activeProcess;
    private volatile OutputStream activeStdin;

    public LocalRuntime(File filesDir, File modulesDir) {
        this.filesDir = filesDir;
        this.modulesDir = modulesDir;
        this.rootfs = new File(filesDir, "compiler_root");
        this.prefix = new File(rootfs, "data/data/com.termux/files/usr");
        this.home = new File(rootfs, "data/data/com.termux/files/home");
        this.workDir = new File(filesDir, "local_runtime_work");
        this.tmpDir = new File(rootfs, "tmp");
        this.bootstrapMarker = new File(rootfs, ".bootstrap_done");
        this.debMarker = new File(rootfs, ".local_debs.txt");
    }

    public void start(final String id, final JSONObject payload, final EventSink sink) {
        if (id == null || id.isEmpty() || payload == null) {
            EventSink s = sink != null ? sink : NOOP;
            emitDone(s, id == null ? "" : id, false, -1, false, "本地运行请求无效");
            return;
        }
        synchronized (lock) {
            if (activeId != null) {
                stopping = true;
                Process old = activeProcess;
                if (old != null) {
                    try { old.destroy(); } catch (Exception ignored) {}
                }
            }
            activeId = id;
            stopping = false;
            activeProcess = null;
            activeStdin = null;
        }
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                runSession(id, payload, sink);
            }
        }, "LocalRuntimeSession");
        t.setDaemon(true);
        t.start();
    }

    public void input(String id, String text) {
        if (id == null || !id.equals(activeId)) return;
        OutputStream out = activeStdin;
        if (out == null || text == null) return;
        try {
            out.write(text.getBytes(Charset.forName("UTF-8")));
            out.flush();
        } catch (Exception ignored) {
        }
    }

    public void stop(String id) {
        if (id != null && !id.equals(activeId)) return;
        stopping = true;
        Process p = activeProcess;
        if (p != null) {
            try { p.destroy(); } catch (Exception ignored) {}
        }
        OutputStream out = activeStdin;
        if (out != null) {
            try { out.close(); } catch (Exception ignored) {}
        }
    }

    public void stopAll() {
        stop(null);
    }

    public void clearPersonalWork() {
        stopAll();
        deleteChildren(workDir);
        workDir.mkdirs();
    }

    private void runSession(String id, JSONObject payload, EventSink sink) {
        EventSink out = sink != null ? sink : NOOP;
        try {
            checkActive(id);
            emitStatus(out, id, "prepare", "正在准备本地运行环境…");
            JSONArray moduleFiles = payload.optJSONArray("moduleFiles");
            prepare(id, moduleFiles, out);
            checkActive(id);
            emitStatus(out, id, "write", "正在写入源文件…");
            JSONObject main = payload.optJSONObject("mainFile");
            JSONArray files = payload.optJSONArray("files");
            if (main == null || files == null) throw new Exception("没有可运行的源文件");
            writeFiles(files);
            checkActive(id);

            String language = payload.optString("language", "cpp").toLowerCase(Locale.US);
            String kind = payload.optString("kind", "cmd");
            boolean debug = "debug".equals(kind);
            boolean isC = "c".equals(language);
            boolean isCpp = "cpp".equals(language);
            boolean isPython = "python".equals(language);
            boolean isJava = "java".equals(language);
            boolean isCs = "cs".equals(language);
            if (!isC && !isCpp && !isPython && !isJava && !isCs) {
                throw new Exception("本地交互运行暂不支持该语言。");
            }
            if (isPython) {
                File python = new File(prefix, "bin/python3");
                if (!python.isFile()) throw new Exception("Python 运行库尚未解压完成");
                String mainName = new File(main.optString("name", "main.py")).getName();
                File mainFile = new File(workDir, mainName);
                if (!mainFile.isFile()) throw new Exception("找不到主文件：" + mainName);
                List<String> cmd = new ArrayList<String>();
                cmd.add(python.getAbsolutePath());
                if (debug) {
                    cmd.add("-m");
                    cmd.add("pdb");
                    cmd.add(mainFile.getAbsolutePath());
                } else {
                    cmd.add(mainFile.getAbsolutePath());
                }
                runInteractive(id, cmd, debug ? pythonPdbCommands(payload) : null, out,
                        debug ? "PDB 已启动；可在下方输入 c、n、s、p、!变量=值 等命令。" : "Python 已启动，在下方输入并回车发送给程序。");
                return;
            }
            if (isJava) {
                runJava(id, payload, main, files, out);
                return;
            }
            if (isCs) {
                runCs(id, main, files, out);
                return;
            }

            emitStatus(out, id, "compile", debug ? "正在编译（带调试信息）…" : "正在编译…");
            JSONObject compileResult = compileAndWait(id, payload, main, files, isC, debug, out);
            checkActive(id);
            if (compileResult.optInt("exitCode", -1) != 0) {
                emitDone(out, id, false, compileResult.optInt("exitCode", -1), false, "编译失败");
                return;
            }
            emitOutput(out, id, "\n");

            if (debug) {
                File gdb = new File(prefix, "bin/gdb");
                if (!gdb.isFile()) throw new Exception("GDB 模块尚未解压完成");
                File gdbInit = new File(workDir, "gdb_init.cmd");
                writeText(gdbInit, gdbInitialCommands(payload));
                List<String> cmd = new ArrayList<String>();
                cmd.add(gdb.getAbsolutePath());
                cmd.add("--data-directory=" + new File(prefix, "share/gdb").getAbsolutePath());
                cmd.add("-q");
                cmd.add("-x");
                cmd.add(gdbInit.getAbsolutePath());
                cmd.add(new File(workDir, "local_app").getAbsolutePath());
                runInteractive(id, cmd, null, out, "GDB 已启动，正在停在程序入口。");
            } else {
                List<String> cmd = new ArrayList<String>();
                cmd.add(new File(workDir, "local_app").getAbsolutePath());
                runInteractive(id, cmd, null, out, "程序已启动，在下方输入并回车发送给程序。");
            }
        } catch (CancelledException e) {
            emitDone(out, id, false, -1, true, "已停止");
        } catch (Exception e) {
            if (stopping || !id.equals(activeId)) emitDone(out, id, false, -1, true, "已停止");
            else emitDone(out, id, false, -1, false, message(e));
        } finally {
            synchronized (lock) {
                if (id.equals(activeId)) {
                    activeId = null;
                    activeProcess = null;
                    activeStdin = null;
                    stopping = false;
                }
            }
        }
    }

    private void checkActive(String id) throws CancelledException {
        if (stopping || !id.equals(activeId)) throw new CancelledException();
    }

    private void prepare(String id, JSONArray moduleFiles, EventSink sink) throws Exception {
        rootfs.mkdirs();
        prefix.mkdirs();
        home.mkdirs();
        workDir.mkdirs();
        tmpDir.mkdirs();

        boolean hasBootstrap = bootstrapMarker.isFile() &&
                new File(prefix, "bin/bash").isFile() &&
                new File(prefix, "bin/dpkg-deb").isFile();
        File bootstrap = null;
        if (moduleFiles != null) {
            for (int i = 0; i < moduleFiles.length(); i++) {
                String name = moduleFiles.optString(i, "");
                if (name.endsWith(".zip") && name.startsWith("bootstrap-")) {
                    File f = new File(modulesDir, name);
                    if (f.isFile()) bootstrap = f;
                    break;
                }
            }
        }
        if (!hasBootstrap) {
            if (bootstrap == null) {
                File direct = new File(modulesDir, BOOTSTRAP_NAME);
                if (direct.isFile()) bootstrap = direct;
            }
            if (bootstrap == null) throw new Exception("缺少本地运行时 bootstrap，请重新下载“本地运行时”模块。");
            emitStatus(sink, id, "extract", "正在解压本地运行时 bootstrap…");
            extractBootstrap(bootstrap, id);
        }

        Set<String> extracted = loadDebIndex();
        List<File> debs = new ArrayList<File>();
        if (moduleFiles != null) {
            Set<String> seen = new HashSet<String>();
            for (int i = 0; i < moduleFiles.length(); i++) {
                String name = moduleFiles.optString(i, "");
                if (!name.endsWith(".deb") || !seen.add(name)) continue;
                File f = new File(modulesDir, name);
                if (!f.isFile()) throw new Exception("模块文件缺失：" + name);
                debs.add(f);
            }
        } else {
            File[] list = modulesDir.listFiles();
            if (list != null) {
                for (File f : list) if (f.isFile() && f.getName().endsWith(".deb")) debs.add(f);
            }
        }
        File dpkg = new File(prefix, "bin/dpkg-deb");
        if (!dpkg.isFile()) throw new Exception("本地运行时 bootstrap 不完整，缺少 dpkg-deb。");

        int n = 0;
        for (File f : debs) {
            checkActive(id);
            String key = f.getName() + "\t" + f.length();
            if (extracted.contains(key)) continue;
            n++;
            emitStatus(sink, id, "extract", "正在解压 " + f.getName() + "（" + n + "/" + debs.size() + "）…");
            extractDeb(f, id);
            extracted.add(key);
            saveDebIndex(extracted);
        }
    }

    private void extractBootstrap(File zipFile, String id) throws Exception {
        bootstrapMarker.delete();
        File zipTarget = new File(prefix, "SYMLINKS.txt");
        String symlinks = null;
        ZipFile zip = new ZipFile(zipFile);
        try {
            ZipEntry sl = zip.getEntry("SYMLINKS.txt");
            if (sl != null) symlinks = new String(readAll(zip.getInputStream(sl)), "UTF-8");
            java.util.Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                checkActive(id);
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (name.equals("SYMLINKS.txt")) continue;
                if (name.startsWith("/") || name.contains("..") || name.indexOf('\0') >= 0) continue;
                File target = new File(prefix, name);
                String canon = target.getCanonicalPath();
                String rootCanon = prefix.getCanonicalPath();
                if (!canon.equals(rootCanon) && !canon.startsWith(rootCanon + File.separator)) {
                    throw new Exception("bootstrap 包含非法路径：" + name);
                }
                if (e.isDirectory()) {
                    target.mkdirs();
                    continue;
                }
                File parent = target.getParentFile();
                if (parent != null) parent.mkdirs();
                if (target.exists() || target.isDirectory()) {
                    if (target.isDirectory()) {
                        // A symlink entry should not replace a directory.
                        continue;
                    }
                    target.delete();
                }
                InputStream in = zip.getInputStream(e);
                try {
                    FileOutputStream fo = new FileOutputStream(target);
                    try {
                        byte[] buf = new byte[65536];
                        int r;
                        while ((r = in.read(buf)) > 0) fo.write(buf, 0, r);
                        fo.flush();
                    } finally {
                        fo.close();
                    }
                } finally {
                    in.close();
                }
                if (name.startsWith("bin/") || name.startsWith("libexec/")) {
                    target.setExecutable(true, false);
                }
            }
        } finally {
            zip.close();
            zipTarget.delete();
        }
        if (symlinks == null) throw new Exception("bootstrap 缺少 SYMLINKS.txt");
        String[] lines = symlinks.split("\\r?\\n");
        for (String line : lines) {
            checkActive(id);
            if (line.isEmpty()) continue;
            int k = line.indexOf('←');
            if (k < 0) continue;
            String targetRaw = line.substring(0, k);
            String linkRaw = line.substring(k + 1);
            File link = resolveLinkPath(linkRaw);
            if (link == null) continue;
            String target = toHostTarget(targetRaw);
            File parent = link.getParentFile();
            if (parent != null) parent.mkdirs();
            if (link.exists() || link.isDirectory()) link.delete();
            try {
                Os.symlink(target, link.getAbsolutePath());
            } catch (Exception e) {
                // A missing target is allowed for some ca-cert links; still report invalid links.
                if (!target.startsWith("/")) throw new Exception("创建 bootstrap 符号链接失败：" + link.getName());
            }
        }
        File marker = new File(rootfs, ".bootstrap_done");
        writeText(marker, "ok\n");
    }

    private File resolveLinkPath(String raw) throws Exception {
        String s = raw == null ? "" : raw.trim();
        if (s.startsWith("./")) s = s.substring(2);
        File link;
        if (s.startsWith("/")) {
            String mapped = toHostTarget(s);
            if (mapped.equals(s) && !s.startsWith(TERMUX_USR) && !s.startsWith(TERMUX_HOME)) {
                return null;
            }
            link = new File(mapped);
        } else {
            link = new File(prefix, s);
        }
        String canon = link.getCanonicalPath();
        String rootCanon = prefix.getCanonicalPath();
        if (!canon.equals(rootCanon) && !canon.startsWith(rootCanon + File.separator)) return null;
        return link;
    }

    private String toHostTarget(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.equals(TERMUX_USR)) return prefix.getAbsolutePath();
        if (s.startsWith(TERMUX_USR + "/")) return new File(prefix, s.substring(TERMUX_USR.length() + 1)).getAbsolutePath();
        if (s.equals(TERMUX_HOME)) return home.getAbsolutePath();
        if (s.startsWith(TERMUX_HOME + "/")) return new File(home, s.substring(TERMUX_HOME.length() + 1)).getAbsolutePath();
        return s;
    }

    private void extractDeb(File deb, String id) throws Exception {
        List<String> cmd = new ArrayList<String>();
        cmd.add(new File(prefix, "bin/dpkg-deb").getAbsolutePath());
        cmd.add("-x");
        cmd.add(deb.getAbsolutePath());
        cmd.add(rootfs.getAbsolutePath());
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(rootfs);
        pb.redirectErrorStream(true);
        applyEnv(pb.environment());
        Process p = pb.start();
        activeProcess = p;
        activeStdin = null;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        InputStream in = p.getInputStream();
        int r;
        try {
            while ((r = in.read(buf)) > 0) {
                if (captured.size() < 1024 * 1024) captured.write(buf, 0, Math.min(r, 1024 * 1024 - captured.size()));
                checkActive(id);
            }
        } finally {
            in.close();
        }
        int code = p.waitFor();
        if (activeProcess == p) activeProcess = null;
        if (code != 0) {
            String text = new String(captured.toByteArray(), "UTF-8").trim();
            throw new Exception("解压 " + deb.getName() + " 失败" + (text.isEmpty() ? "" : "：" + text));
        }
    }

    private Set<String> loadDebIndex() {
        Set<String> out = new HashSet<String>();
        try {
            if (!debMarker.isFile()) return out;
            String text = readText(debMarker);
            for (String line : text.split("\\r?\\n")) if (!line.isEmpty()) out.add(line);
        } catch (Exception ignored) {
        }
        return out;
    }

    private void saveDebIndex(Set<String> set) {
        StringBuilder sb = new StringBuilder();
        for (String s : set) sb.append(s).append('\n');
        try { writeText(debMarker, sb.toString()); } catch (Exception ignored) {}
    }

    private void writeFiles(JSONArray files) throws Exception {
        deleteChildren(workDir);
        workDir.mkdirs();
        for (int i = 0; i < files.length(); i++) {
            JSONObject f = files.optJSONObject(i);
            if (f == null) continue;
            String raw = f.optString("name", "");
            String name = new File(raw).getName();
            if (name.isEmpty() || name.equals(".") || name.equals("..")) continue;
            File target = new File(workDir, name);
            String canon = target.getCanonicalPath();
            String rootCanon = workDir.getCanonicalPath();
            if (!canon.startsWith(rootCanon + File.separator)) throw new Exception("源文件名不合法");
            writeText(target, f.optString("content", ""));
        }
    }

    private void runJava(String id, JSONObject payload, JSONObject main, JSONArray files, EventSink sink) throws Exception {
        File home = findJavaHome();
        if (home == null) throw new Exception("Java 运行库尚未解压完成");
        File javac = new File(home, "bin/javac");
        File java = new File(home, "bin/java");
        if (!javac.isFile() || !java.isFile()) throw new Exception("OpenJDK 文件不完整");
        String source = main.optString("content", "");
        String className = javaClassName(source);
        if (className.isEmpty()) throw new Exception("没有找到 Java 类");
        String packageName = javaPackageName(source);
        String fullName = packageName.isEmpty() ? className : packageName + "." + className;
        List<String> sources = new ArrayList<String>();
        String mainName = new File(main.optString("name", "Main.java")).getName();
        File mainFile = new File(workDir, mainName);
        if (!mainFile.isFile()) throw new Exception("找不到主文件：" + mainName);
        sources.add(mainFile.getAbsolutePath());
        for (int i = 0; i < files.length(); i++) {
            JSONObject f = files.optJSONObject(i);
            if (f == null) continue;
            String n = new File(f.optString("name", "")).getName();
            if (n.equals(mainName) || !n.toLowerCase(Locale.US).endsWith(".java")) continue;
            sources.add(new File(workDir, n).getAbsolutePath());
        }
        List<String> cmd = new ArrayList<String>();
        cmd.add(javac.getAbsolutePath());
        cmd.add("-J-Xint");
        cmd.add("-encoding");
        cmd.add("UTF-8");
        cmd.add("-d");
        cmd.add(workDir.getAbsolutePath());
        cmd.addAll(sources);
        emitStatus(sink, id, "compile", "正在编译 Java…");
        JSONObject compile = runCommandAndWait(id, cmd, sink);
        int code = compile.optInt("exitCode", -1);
        if (code != 0) {
            emitDone(sink, id, false, code, false, "Java 编译失败");
            return;
        }
        emitOutput(sink, id, "\n");
        List<String> run = new ArrayList<String>();
        run.add(java.getAbsolutePath());
        run.add("-cp");
        run.add(workDir.getAbsolutePath());
        run.add(fullName);
        runInteractive(id, run, null, sink, "Java 已启动，在下方输入并回车发送给程序。");
    }

    private void runCs(String id, JSONObject main, JSONArray files, EventSink sink) throws Exception {
        File mono = new File(prefix, "bin/mono");
        File mcs = new File(prefix, "lib/mono/4.5/mcs.exe");
        if (!mono.isFile() || !mcs.isFile()) throw new Exception("C# Mono 运行库尚未解压完成");
        List<String> sources = new ArrayList<String>();
        String mainName = new File(main.optString("name", "Program.cs")).getName();
        File mainFile = new File(workDir, mainName);
        if (!mainFile.isFile()) throw new Exception("找不到主文件：" + mainName);
        sources.add(mainFile.getAbsolutePath());
        for (int i = 0; i < files.length(); i++) {
            JSONObject f = files.optJSONObject(i);
            if (f == null) continue;
            String n = new File(f.optString("name", "")).getName();
            if (n.equals(mainName) || !n.toLowerCase(Locale.US).endsWith(".cs")) continue;
            sources.add(new File(workDir, n).getAbsolutePath());
        }
        File app = new File(workDir, "local_app.exe");
        List<String> cmd = new ArrayList<String>();
        cmd.add(mono.getAbsolutePath());
        cmd.add(mcs.getAbsolutePath());
        cmd.add("-out:" + app.getAbsolutePath());
        cmd.addAll(sources);
        emitStatus(sink, id, "compile", "正在编译 C#…");
        JSONObject compile = runCommandAndWait(id, cmd, sink);
        int code = compile.optInt("exitCode", -1);
        if (code != 0) {
            emitDone(sink, id, false, code, false, "C# 编译失败");
            return;
        }
        emitOutput(sink, id, "\n");
        List<String> run = new ArrayList<String>();
        run.add(mono.getAbsolutePath());
        run.add(app.getAbsolutePath());
        runInteractive(id, run, null, sink, "C# 程序已启动，在下方输入并回车发送给程序。");
    }

    private JSONObject runCommandAndWait(String id, List<String> cmd, EventSink sink) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workDir);
        pb.redirectErrorStream(true);
        applyEnv(pb.environment());
        Process p = pb.start();
        activeProcess = p;
        activeStdin = null;
        String output = readProcessOutput(id, p, sink);
        int code = p.waitFor();
        if (activeProcess == p) activeProcess = null;
        JSONObject r = new JSONObject();
        r.put("exitCode", code);
        r.put("output", output);
        return r;
    }

    private File findJavaHome() {
        File jvm = new File(prefix, "lib/jvm");
        File[] list = jvm.listFiles();
        if (list != null) {
            for (File f : list) {
                if (f.isDirectory() && new File(f, "bin/java").isFile()) return f;
            }
        }
        return null;
    }

    private String javaClassName(String source) {
        String s = stripJavaComments(source);
        Matcher m = Pattern.compile("\\b(?:public\\s+)?(?:final\\s+|abstract\\s+)?(?:class|interface|enum|record)\\s+([A-Za-z_$][\\w$]*)").matcher(s);
        return m.find() ? m.group(1) : "";
    }

    private String javaPackageName(String source) {
        String s = stripJavaComments(source);
        Matcher m = Pattern.compile("(?m)^\\s*package\\s+([A-Za-z_$][\\w$.]*)\\s*;").matcher(s);
        return m.find() ? m.group(1) : "";
    }

    private String stripJavaComments(String s) {
        if (s == null) return "";
        return s.replaceAll("(?s)/\\*.*?\\*/", " ")
                .replaceAll("\"(?:\\\\.|[^\"\\\\])*\"", "\"\"")
                .replaceAll("(?m)//.*$", " ");
    }

    private JSONObject compileAndWait(String id, JSONObject payload, JSONObject main, JSONArray files,
                                      boolean isC, boolean debug, EventSink sink) throws Exception {
        List<String> cmd = new ArrayList<String>();
        File compiler = new File(prefix, "bin/" + (isC ? "clang" : "clang++"));
        if (!compiler.isFile()) throw new Exception("本地 C/C++ 编译器尚未解压完成");
        cmd.add(compiler.getAbsolutePath());
        cmd.add("--sysroot=" + prefix.getAbsolutePath());
        String std = payload.optString("std", "");
        if (!std.isEmpty() && std.matches("[A-Za-z0-9+_-]+")) cmd.add("-std=" + std);
        if (debug) {
            cmd.add("-g");
            cmd.add("-O0");
        } else {
            cmd.add("-O2");
        }
        if (!isC) {
            cmd.add("-isystem");
            cmd.add(new File(prefix, "include/c++/v1").getAbsolutePath());
        }
        cmd.add("-isystem");
        cmd.add(new File(prefix, "include/aarch64-linux-android").getAbsolutePath());
        cmd.add("-isystem");
        cmd.add(new File(prefix, "include").getAbsolutePath());
        cmd.add("-I" + workDir.getAbsolutePath());
        cmd.add("-L" + new File(prefix, "lib").getAbsolutePath());

        String mainName = new File(main.optString("name", "main.cpp")).getName();
        File mainFile = new File(workDir, mainName);
        if (!mainFile.isFile()) throw new Exception("找不到主文件：" + mainName);
        List<File> sources = new ArrayList<File>();
        sources.add(mainFile);
        for (int i = 0; i < files.length(); i++) {
            JSONObject f = files.optJSONObject(i);
            if (f == null) continue;
            String n = new File(f.optString("name", "")).getName();
            if (n.equals(mainName)) continue;
            String lower = n.toLowerCase(Locale.US);
            boolean source = isC ? lower.endsWith(".c") :
                    (lower.endsWith(".cpp") || lower.endsWith(".cc") || lower.endsWith(".cxx") || lower.endsWith(".c"));
            if (source) sources.add(new File(workDir, n));
        }
        File app = new File(workDir, "local_app");
        cmd.add("-o");
        cmd.add(app.getAbsolutePath());
        for (File f : sources) cmd.add(f.getAbsolutePath());

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workDir);
        pb.redirectErrorStream(true);
        applyEnv(pb.environment());
        Process p = pb.start();
        activeProcess = p;
        activeStdin = null;
        String output = readProcessOutput(id, p, sink);
        int code = p.waitFor();
        if (activeProcess == p) activeProcess = null;
        JSONObject r = new JSONObject();
        r.put("exitCode", code);
        r.put("output", output);
        return r;
    }

    private String pythonPdbCommands(JSONObject payload) throws Exception {
        StringBuilder sb = new StringBuilder();
        JSONArray bps = payload.optJSONArray("breakpoints");
        if (bps != null) {
            for (int i = 0; i < bps.length(); i++) {
                JSONObject b = bps.optJSONObject(i);
                if (b == null) continue;
                int line = b.optInt("line", 0);
                String baseName = new File(b.optString("file", "")).getName();
                if (line <= 0 || baseName.isEmpty()) continue;
                String file = new File(workDir, baseName).getAbsolutePath();
                String condition = b.optString("condition", "").replace('\r', ' ').replace('\n', ' ').trim();
                sb.append("b ").append(file).append(":").append(line);
                if (!condition.isEmpty()) sb.append(", ").append(condition);
                sb.append("\n");
            }
        }
        sb.append("c\n");
        return sb.toString();
    }

    private String gdbInitialCommands(JSONObject payload) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("set style enabled off\n");
        sb.append("set pagination off\n");
        sb.append("set confirm off\n");
        sb.append("set startup-with-shell off\n");
        sb.append("set complaints 0\n");
        sb.append("set print symbol-loading off\n");
        sb.append("set debuginfod enabled off\n");
        sb.append("set auto-solib-add off\n");
        sb.append("set print thread-events off\n");
        JSONArray bps = payload.optJSONArray("breakpoints");
        if (bps != null) {
            for (int i = 0; i < bps.length(); i++) {
                JSONObject b = bps.optJSONObject(i);
                if (b == null) continue;
                int line = b.optInt("line", 0);
                String baseName = new File(b.optString("file", "")).getName();
                if (line <= 0 || baseName.isEmpty()) continue;
                String file = new File(workDir, baseName).getAbsolutePath();
                String condition = b.optString("condition", "").replace('\r', ' ').replace('\n', ' ').trim();
                sb.append("break ").append(file).append(":").append(line);
                if (!condition.isEmpty()) sb.append(" if ").append(condition);
                sb.append("\n");
            }
        }
        sb.append("set prompt ").append("__DSH_GDB_PROMPT__").append("\n");
        sb.append("start\n");
        return sb.toString();
    }

    private void runInteractive(String id, List<String> cmd, String initialInput, EventSink sink, String statusText) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workDir);
        pb.redirectErrorStream(true);
        applyEnv(pb.environment());
        Process p = pb.start();
        activeProcess = p;
        activeStdin = p.getOutputStream();
        if (initialInput != null) {
            activeStdin.write(initialInput.getBytes("UTF-8"));
            activeStdin.flush();
        }
        emitStatus(sink, id, "running", statusText);
        readProcessOutput(id, p, sink);
        int code = p.waitFor();
        if (activeProcess == p) activeProcess = null;
        activeStdin = null;
        emitDone(sink, id, true, code, false, "会话结束（退出码 " + code + "）");
    }

    private String readProcessOutput(String id, Process p, EventSink sink) throws Exception {
        InputStream in = p.getInputStream();
        Reader reader = new InputStreamReader(in, "UTF-8");
        char[] buf = new char[2048];
        StringBuilder all = new StringBuilder();
        int r;
        try {
            while ((r = reader.read(buf)) > 0) {
                String s = new String(buf, 0, r);
                if (all.length() < 1000000) all.append(s);
                emitOutput(sink, id, s);
                checkActive(id);
            }
        } finally {
            try { reader.close(); } catch (Exception ignored) {}
        }
        return all.toString();
    }

    private void applyEnv(Map<String, String> env) {
        String lib = new File(prefix, "lib").getAbsolutePath();
        String bin = new File(prefix, "bin").getAbsolutePath();
        env.put("LD_LIBRARY_PATH", lib);
        env.put("PATH", bin + ":/system/bin:/system/xbin");
        env.put("HOME", home.getAbsolutePath());
        env.put("TMPDIR", tmpDir.getAbsolutePath());
        env.put("PREFIX", prefix.getAbsolutePath());
        env.put("TERMUX_PREFIX", prefix.getAbsolutePath());
        env.put("PWD", workDir.getAbsolutePath());
        env.put("TERM", "xterm");
        env.put("LANG", "C.UTF-8");
        env.put("ANDROID_ROOT", "/system");
        env.put("ANDROID_DATA", "/data");
        env.put("SHELL", new File(prefix, "bin/sh").getAbsolutePath());
        // GDB is linked with Guile; tell it where our private prefix lives, otherwise
        // Guile aborts while loading its startup files.
        env.put("GUILE_LOAD_PATH", new File(prefix, "share/guile/3.0").getAbsolutePath());
        env.put("GUILE_LOAD_COMPILED_PATH", new File(prefix, "lib/guile/3.0/ccache").getAbsolutePath());
        env.put("GC_DONT_GC", "1");
        env.put("GUILE_AUTO_COMPILE", "0");
        env.put("PYTHONHOME", prefix.getAbsolutePath());
        File javaHome = findJavaHome();
        if (javaHome != null) {
            env.put("JAVA_HOME", javaHome.getAbsolutePath());
            env.put("PATH", bin + ":" + new File(javaHome, "bin").getAbsolutePath() + ":/system/bin:/system/xbin");
            env.put("LD_LIBRARY_PATH", lib + ":" + new File(javaHome, "lib").getAbsolutePath());
        }
    }

    private void emitStatus(EventSink sink, String id, String phase, String text) {
        emit(sink, id, "status", phase, text, false, -1, false);
    }

    private void emitOutput(EventSink sink, String id, String text) {
        if (text == null || text.isEmpty()) return;
        emit(sink, id, "output", null, text, false, -1, false);
    }

    private void emitDone(EventSink sink, String id, boolean ok, int code, boolean canceled, String text) {
        emit(sink, id, "done", null, text, ok, code, canceled);
    }

    private void emit(EventSink sink, String id, String type, String phase, String text,
                      boolean ok, int code, boolean canceled) {
        if (sink == null) return;
        try {
            JSONObject e = new JSONObject();
            e.put("id", id == null ? "" : id);
            e.put("type", type);
            if (phase != null) e.put("phase", phase);
            if (text != null) e.put("text", text);
            if ("done".equals(type)) {
                e.put("ok", ok);
                e.put("exitCode", code);
                e.put("cancelled", canceled);
            }
            sink.onEvent(e);
        } catch (Exception ignored) {
        }
    }

    private byte[] readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private String readText(File file) throws Exception {
        FileInputStream in = new FileInputStream(file);
        try { return new String(readAll(in), "UTF-8"); } finally { in.close(); }
    }

    private void writeText(File file, String text) throws Exception {
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        Writer w = new OutputStreamWriter(new FileOutputStream(file), "UTF-8");
        try { w.write(text); w.flush(); } finally { w.close(); }
    }

    private void deleteChildren(File dir) {
        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) deleteTree(f);
    }

    private void deleteTree(File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) deleteTree(c);
        }
        f.delete();
    }

    private String message(Exception e) {
        String m = e.getMessage();
        if (m == null || m.trim().isEmpty()) m = e.getClass().getSimpleName();
        return m;
    }

    private static class CancelledException extends Exception {
    }
}
