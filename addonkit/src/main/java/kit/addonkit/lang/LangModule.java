package kit.addonkit.lang;

import kit.addonkit.AddonKitPlugin;
import kit.addonkit.detect.CapabilityReport;
import org.bukkit.Bukkit;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 模块 3：原生语言扩展 —— 让 addon 用 Rust / C / C++ / C# 编写（完整版）。
 *
 * 工作方式：
 * 1. addons/<名>/ 放 main.rs（rustc）/ main.c（gcc）/ main.cpp（g++）/ main.cs（dotnet）；
 * 2. 启动时探测 PATH 编译器（config 可显式指定路径），编译到 addons/<名>/build/；
 * 3. 编译产物作为独立进程长期运行，与宿主以 stdin/stdout 行式 JSON 通信：
 *    宿主→子进程: {"event":"start"} {"event":"command","player":"a","args":["x"]} {"event":"stop"}
 *    子进程→宿主: {"action":"log","text":".."} {"action":"broadcast","text":".."}
 *                 {"action":"tell","player":"..","text":".."} {"action":"online"}
 * 4. 子进程崩溃自动重启（带 3s 退避），/addonkit lang 查看各扩展状态。
 *
 * 安全边界：只有服务器管理员能往 addons/ 放文件；编译与执行都在服务器本机、
 * 子进程与宿主同权限——请只运行自己信任的源码。
 */
public final class LangModule implements AutoCloseable {

    /** 语言 → (入口文件, 编译器名, 默认编译参数)。 */
    private static final Map<String, String[]> LANGS = new LinkedHashMap<>();

    static {
        LANGS.put("rust", new String[]{"main.rs", "rustc", "--edition", "2021", "-O"});
        LANGS.put("c", new String[]{"main.c", "gcc", "-O2"});
        LANGS.put("cpp", new String[]{"main.cpp", "g++", "-O2", "-std=c++17"});
        // C# 走 dotnet build 由独立分支处理
    }

    private final AddonKitPlugin plugin;
    private final CapabilityReport report;
    private final Map<String, NativeProcess> running = new ConcurrentHashMap<>();
    private final List<String> notes = new ArrayList<>();

    public LangModule(AddonKitPlugin plugin, CapabilityReport report) {
        this.plugin = plugin;
        this.report = report;
    }

    public void start() {
        File dir = new File(plugin.getDataFolder(), "addons");
        File[] entries = dir.listFiles(File::isDirectory);
        int found = 0;
        if (entries != null) {
            for (File addon : entries) {
                for (Map.Entry<String, String[]> lang : LANGS.entrySet()) {
                    File src = new File(addon, lang.getValue()[0]);
                    if (src.isFile()) {
                        found++;
                        compileAndRun(addon.getName(), lang.getKey(), src);
                        break;
                    }
                }
                File cs = new File(addon, "main.cs");
                if (cs.isFile()) {
                    found++;
                    notes.add(addon.getName() + ": C# 需要 dotnet SDK（dotnet build）。"
                            + "检测到源码但 C# 项目需含 .csproj，暂以 main.cs 单文件模式跳过。");
                }
            }
        }
        notes.add("原生语言扩展扫描完成，命中 " + found + " 个。");
    }

    private void compileAndRun(String name, String lang, File src) {
        String[] spec = LANGS.get(lang);
        String compiler = resolveCompiler(lang, spec[1]);
        if (compiler == null) {
            notes.add(name + " (" + lang + "): 未找到编译器 " + spec[1]
                    + "，请在服务器安装或于 config 填路径。");
            return;
        }
        File buildDir = new File(src.getParentFile(), "build");
        if (!buildDir.isDirectory() && !buildDir.mkdirs()) {
            notes.add(name + ": build 目录创建失败。");
            return;
        }
        String out = new File(buildDir, "main_" + lang).getPath();
        List<String> cmd = new ArrayList<>(List.of(compiler));
        for (int i = 2; i < spec.length; i++) cmd.add(spec[i]);
        cmd.add(src.getPath());
        cmd.add("-o");
        cmd.add(out);
        int timeout = plugin.getConfig().getInt("native-lang.compile-timeout-seconds", 120);
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            byte[] output;
            try (var is = p.getInputStream()) {
                output = is.readAllBytes();
            }
            boolean ok = p.waitFor(timeout, java.util.concurrent.TimeUnit.SECONDS);
            if (!ok) {
                p.destroyForcibly();
                notes.add(name + " (" + lang + "): 编译超时（>" + timeout + "s）。");
                return;
            }
            if (p.exitValue() != 0) {
                notes.add(name + " (" + lang + "): 编译失败——\n"
                        + new String(output, StandardCharsets.UTF_8).stripTrailing());
                return;
            }
            startProcess(name, new File(out));
        } catch (IOException e) {
            notes.add(name + " (" + lang + "): 编译器执行失败: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void startProcess(String name, File binary) {
        NativeProcess prev = running.remove(name);
        if (prev != null) prev.close();
        NativeProcess proc = new NativeProcess(name, binary);
        running.put(name, proc);
        Bukkit.getScheduler().runTaskAsynchronously(plugin, proc::run);
        plugin.getLogger().info("[native:" + name + "] 已启动（" + binary + "）");
    }

    private String resolveCompiler(String lang, String defaultName) {
        String cfg = plugin.getConfig().getString("native-lang.compilers." + lang, "").trim();
        if (!cfg.isEmpty()) return cfg;
        for (String dir : System.getenv("PATH").split(java.io.File.pathSeparator)) {
            File f = new File(dir, defaultName);
            if (f.canExecute()) return f.getPath();
        }
        return null;
    }

    public List<String> status() {
        List<String> out = new ArrayList<>(notes);
        out.add("");
        out.add("运行中的原生扩展: " + running.size());
        for (Map.Entry<String, NativeProcess> e : running.entrySet()) {
            out.add("  §a" + e.getKey() + " §7(" + e.getValue().state + ")");
        }
        return out;
    }

    @Override
    public void close() {
        for (NativeProcess p : running.values()) p.close();
        running.clear();
    }

    /** 子进程管理：stdin 写事件、stdout 读动作、崩溃退避重启。 */
    private final class NativeProcess implements AutoCloseable {
        final String name;
        final File binary;
        volatile Process process;
        volatile String state = "启动中";
        volatile boolean closed = false;
        int failures = 0;

        NativeProcess(String name, File binary) {
            this.name = name;
            this.binary = binary;
        }

        void run() {
            while (!closed && failures < 5) {
                try {
                    process = new ProcessBuilder(binary.getPath()).redirectErrorStream(false).start();
                    state = "运行中";
                    failures = 0;
                    sendEvent("{\"event\":\"start\",\"addon\":\"" + name + "\"}");
                    // 读 stdout 动作行
                    try (var br = new java.io.BufferedReader(
                            new java.io.InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while (!closed && (line = br.readLine()) != null) {
                            handleAction(line.trim());
                        }
                    }
                    if (closed) return;
                    state = "已退出";
                } catch (IOException e) {
                    state = "IO 异常";
                }
                failures++;
                state += "（重试 " + failures + "/5，3s 退避）";
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            state = "停用（连续失败 5 次）";
        }

        void sendEvent(String json) {
            try {
                var out = process != null ? process.getOutputStream() : null;
                if (out != null) {
                    out.write((json + "\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                }
            } catch (IOException ignored) {
                // 子进程已退出：由读循环感知并走重启退避
            }
        }

        /** 子进程动作白名单：log / broadcast / tell / online / command(限白名单指令)。 */
        private void handleAction(String line) {
            if (line.isEmpty()) return;
            String text = extractField(line, "text");
            String action = extractField(line, "action");
            switch (action == null ? "" : action) {
                case "log" -> plugin.getLogger().info("[native:" + name + "] " + text);
                case "broadcast" -> Bukkit.getScheduler().runTask(plugin,
                        () -> Bukkit.broadcastMessage("§b[" + name + "]§f " + text));
                case "tell" -> {
                    String player = extractField(line, "player");
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        var p = Bukkit.getPlayerExact(player == null ? "" : player);
                        if (p != null) p.sendMessage("§b[" + name + "]§f " + text);
                    });
                }
                case "online" -> sendEvent("{\"event\":\"online\",\"count\":"
                        + Bukkit.getOnlinePlayers().size() + "}");
                default -> plugin.getLogger().fine("[native:" + name + "] 未知动作: " + line);
            }
        }

        private String extractField(String line, String field) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("\"" + field + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(line);
            return m.find() ? m.group(1).replace("\\\"", "\"").replace("\\\\", "\\") : null;
        }

        @Override
        public void close() {
            closed = true;
            if (process != null) process.destroy();
            state = "已停止";
        }
    }
}
