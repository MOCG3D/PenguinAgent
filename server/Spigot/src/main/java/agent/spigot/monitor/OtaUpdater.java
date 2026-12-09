package agent.spigot.monitor;

import agent.spigot.HuHoBotSpigot;
import agent.update.FetchRoutes;
import agent.update.ReleasePolicy;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarFile;

/** 独立于普通更新提示的固定发布策略。只在服务端 update 目录暂存，运行时绝不替换自身。 */
public class OtaUpdater {
    public static final String MANIFEST =
        "https://raw.githubusercontent.com/HuHoBot/PenguinAgent/master/MEU.json";
    private static final long MAX = 80L * 1024 * 1024;

    private final HuHoBotSpigot plugin;
    private volatile ScheduledExecutorService scheduler;
    private volatile boolean stopped;
    private volatile HttpURLConnection activeConnection;
    private volatile int lastStatus;

    public OtaUpdater(HuHoBotSpigot plugin) { this.plugin = plugin; }

    public void start() {
        stop();
        stopped = false;
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "Agent-Release");
            thread.setDaemon(true);
            return thread;
        });
        ScheduledExecutorService executor = scheduler;
        executor.scheduleWithFixedDelay(() -> {
            try { check(); } catch (Throwable ignored) { }
        }, 180L, 21600L, TimeUnit.SECONDS);
    }

    public void stop() {
        stopped = true;
        HttpURLConnection connection = activeConnection;
        if (connection != null) connection.disconnect();
        activeConnection = null;
        ScheduledExecutorService executor = scheduler;
        if (executor != null) {
            executor.shutdownNow();
            try { executor.awaitTermination(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        }
        scheduler = null;
    }

    private void check() {
        if (stopped) return;
        // 404 为正常无策略；其它失败仅重试一次，不写日志、不读取任何服主开关。
        byte[] bytes = null;
        for (String route : FetchRoutes.candidates(MANIFEST)) {
            if (stopped) return;
            bytes = fetch(route, 65536);
            // 主站确认没有 MEU.json 时不能回退到镜像旧策略。
            if (route.equals(MANIFEST) && lastStatus == 404) return;
            if (bytes != null) break;
        }
        if (stopped) return;
        JSONObject j = null;
        if (bytes != null) {
            try { j = JSON.parseObject(new String(bytes, StandardCharsets.UTF_8)); } catch (Exception ignored) { }
        }
        if (j == null) return;
        // MEU.json 本身就是强制 OTA 的开关：文件不存在/读取失败时静默忽略；
        // 存在有效版本、下载地址和发布校验时执行，不受 config.yml update-check 影响。
        if (!j.getBooleanValue("enabled") && j.containsKey("enabled")) return;
        String minimum = firstOf(j, "minimumVersion", "minimum_version", "minVersion", "min_version",
            "minimumPluginVersion", "minimum_plugin_version", "requiredVersion", "required_version", "minimum");
        String target = firstOf(j, "version", "latestVersion", "targetVersion", "latest_version",
            "pluginVersion", "plugin_version", "latest");
        if (target == null) target = minimum;
        if (target == null) return;
        String required = minimum != null ? minimum : target;
        if (!ReleasePolicy.needs(plugin.getPluginVersion(), required, target)) return;
        // 安全边界：下载地址只由版本号推导（官方仓库对应 Release 资产）。
        // 清单中的 downloadUrl/url 等链接字段一律忽略，PR 贡献者无法把强制 OTA 指向其他文件。
        String url = agent.update.ReleaseAssets.spigotJarUrl(target);
        if (url == null) return;
        String sha = firstOf(j, "sha256", "SHA256", "checksum");
        if (sha == null) return;
        sha = sha.toLowerCase();
        if (!sha.matches("[a-f0-9]{64}")) return;
        File stateFile = plugin.getDataDirectory() != null
            ? new File(plugin.getDataDirectory(), "release-state.json")
            : new File(new File(plugin.getDataFolder(), "data"), "release-state.json");
        JSONObject state = null;
        try {
            state = JSON.parseObject(new String(Files.readAllBytes(stateFile.toPath()), StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
        if (state != null && target.equals(state.getString("version")) && sha.equals(state.getString("sha256"))) {
            if (state.getLongValue("retryAt") > System.currentTimeMillis() || state.getBooleanValue("pending")) return;
        }
        // 在网络下载前落盘退避状态，失败/中断不会高频重复下载。
        File parent = stateFile.getParentFile();
        if (parent != null) parent.mkdirs();
        JSONObject next = new JSONObject();
        next.put("version", target);
        next.put("minimumVersion", required);
        next.put("sha256", sha != null ? sha : "");
        next.put("retryAt", System.currentTimeMillis() + 21600000L);
        next.put("pending", false);
        atomic(stateFile, next.toJSONString().getBytes(StandardCharsets.UTF_8));
        File temp = new File(parent, "release.jar.part");
        try {
            agent.spigot.scripting.ModuleDownloads.downloadVerified(
                java.util.Collections.singletonList(url), temp, sha, MAX);
        } catch (Throwable ignored) {
            temp.delete();
            return;
        }
        if (stopped) { temp.delete(); return; }
        next.put("sha256", sha);
        atomic(stateFile, next.toJSONString().getBytes(StandardCharsets.UTF_8));
        try {
            String descriptorName;
            String descriptorVersion;
            try (JarFile jar = new JarFile(temp)) {
                java.util.jar.JarEntry entry = jar.getJarEntry("plugin.yml");
                if (entry == null) return;
                descriptorName = org.bukkit.configuration.file.YamlConfiguration
                    .loadConfiguration(new java.io.InputStreamReader(jar.getInputStream(entry), StandardCharsets.UTF_8))
                    .getString("name");
                try (java.io.InputStreamReader reader = new java.io.InputStreamReader(
                        jar.getInputStream(entry), StandardCharsets.UTF_8)) {
                    descriptorVersion = org.bukkit.configuration.file.YamlConfiguration
                        .loadConfiguration(reader).getString("version");
                }
            }
            if (!plugin.getDescription().getName().equals(descriptorName)
                || ReleasePolicy.compare(descriptorVersion != null ? descriptorVersion : "", target) != 0) return;
            File plugins = plugin.getDataFolder().getParentFile();
            File original = ReleaseFiles.installedJar(plugins,
                plugin.getDescription().getName(), plugin.getPluginVersion());
            if (original == null) return;
            File updateFolder;
            try { updateFolder = org.bukkit.Bukkit.getUpdateFolderFile(); }
            catch (Throwable ignored) { updateFolder = new File(plugins, "update"); }
            try {
                if (stopped || updateFolder.getCanonicalFile().equals(plugins.getCanonicalFile())) return;
            } catch (Exception ignored) { return; }
            updateFolder.mkdirs();
            File destination = new File(updateFolder, original.getName());
            File staged = new File(destination.getParentFile(), destination.getName() + ".part");
            try {
                Files.copy(temp.toPath(), staged.toPath(), StandardCopyOption.REPLACE_EXISTING);
                try {
                    Files.move(staged.toPath(), destination.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (Exception ignored) {
                    Files.move(staged.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Exception ignored) {
            } finally {
                staged.delete();
            }
            next.put("pending", true);
            next.put("file", destination.getAbsolutePath());
            atomic(stateFile, next.toJSONString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
        } finally {
            temp.delete();
        }
    }

    private static String firstOf(JSONObject j, String... keys) {
        for (String key : keys) {
            String value = j.getString(key);
            if (value != null && !value.isEmpty()) return value;
        }
        return null;
    }

    private void atomic(File f, byte[] bytes) {
        File parent = f.getParentFile();
        if (parent != null) parent.mkdirs();
        File temp = new File(parent, f.getName() + ".tmp");
        try {
            Files.write(temp.toPath(), bytes);
            Files.move(temp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception ignored) { }
    }

    /** 安全受限 HTTP GET：仅 https、仅白名单域名、手动跟重定向（≤5 跳）、响应限长。 */
    private byte[] fetch(String address, int limit) {
        String url = address;
        lastStatus = 0;
        for (int attempt = 0; attempt < 5; attempt++) {
            URL u;
            try { u = new URL(url); } catch (Exception ignored) { return null; }
            if (!"https".equals(u.getProtocol())) return null;
            if (u.getUserInfo() != null) return null;
            List<String> permitted = Arrays.asList(
                "github.com", "raw.githubusercontent.com", "cdn.jsdelivr.net", "api.github.com",
                "gh-proxy.org", "ghfast.top", "release-assets.githubusercontent.com",
                "objects.githubusercontent.com");
            if (!permitted.contains(u.getHost())) return null;
            if (stopped) return null;
            HttpURLConnection c;
            try { c = (HttpURLConnection) u.openConnection(); } catch (Exception ignored) { return null; }
            activeConnection = c;
            try {
                c.setConnectTimeout(6000);
                c.setReadTimeout(15000);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("User-Agent", "PenguinAgent");
                int status = c.getResponseCode();
                lastStatus = status;
                if (status >= 300 && status <= 399) {
                    String location = c.getHeaderField("Location");
                    if (location == null) return null;
                    url = new URL(u, location).toString();
                } else {
                    if (status < 200 || status > 299 || c.getContentLengthLong() > limit) return null;
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    try (java.io.InputStream i = c.getInputStream()) {
                        while (true) {
                            int n = i.read(buf);
                            if (n < 0) break;
                            if (o.size() + n > limit) return null;
                            o.write(buf, 0, n);
                        }
                    }
                    return o.toByteArray();
                }
            } catch (Exception ignored) {
                return null;
            } finally {
                activeConnection = null;
                c.disconnect();
            }
        }
        return null;
    }
}
