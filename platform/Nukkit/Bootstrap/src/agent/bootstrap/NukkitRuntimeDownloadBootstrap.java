package agent.bootstrap;

import org.powernukkitx.plugin.Plugin;
import org.powernukkitx.plugin.PluginBase;
import org.powernukkitx.plugin.PluginManager;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * HuHoBot Penguin Nukkit 运行时下载版引导器（纯 Java）。
 * 首次启动异步下载完整插件 jar（多源 + SHA-256 内置校验），
 * 经 Nukkit PluginManager.loadPlugin + enablePlugin 加载。
 */
public final class NukkitRuntimeDownloadBootstrap extends PluginBase {
    private final AtomicBoolean stopped = new AtomicBoolean();
    private volatile Thread worker;
    private volatile Plugin installed;

    @Override
    public void onEnable() {
        if (getServer().getPluginManager().getPlugin("HuHoBotPenguin") != null) {
            getLogger().info("完整插件已由服务器加载；运行时下载版不再重复加载");
            return;
        }
        final Properties target = new Properties();
        try (InputStream in = getResource("runtime-target.properties")) {
            if (in == null) throw new IllegalStateException("缺少 runtime-target.properties");
            target.load(in);
        } catch (Exception e) {
            getLogger().critical("运行时下载版未启动：" + e.getMessage());
            return;
        }
        final String assetName = target.getProperty("asset", "");
        final String sha256 = target.getProperty("sha256", "").toLowerCase();
        if (!assetName.matches("[A-Za-z0-9._-]+") || !sha256.matches("[0-9a-f]{64}")) {
            getLogger().critical("内置下载目标无效（资产名或 SHA-256 格式错误）");
            return;
        }
        final File cache = new File(getDataFolder(), "runtime" + File.separator + assetName);
        if (cache.isFile() && sha256Of(cache.toPath()).equalsIgnoreCase(sha256)) {
            getLogger().info("运行库缓存校验通过：" + assetName);
            activate(cache);
            return;
        }
        final List<String> sources = new ArrayList<>();
        for (String s : target.getProperty("sources", "").split("[,\\s]+"))
            if (!s.isEmpty()) sources.add(s.replace("{asset}", assetName));
        if (sources.isEmpty()) { getLogger().critical("未配置任何下载源"); return; }
        worker = new Thread(() -> downloadAndActivate(sources, cache, sha256, 64L * 1024 * 1024),
            "Penguin-RuntimeDownloader");
        worker.setDaemon(true);
        worker.start();
        getLogger().info("已异步开始下载完整运行库（" + sources.size() + " 个源）");
    }

    private void downloadAndActivate(List<String> sources, File cache, String sha256, long max) {
        Path tmp = new File(cache.getAbsolutePath() + ".part").toPath();
        Exception last = null;
        for (String url : sources) {
            if (stopped.get()) return;
            try {
                getLogger().info("尝试下载源: " + url);
                download(url, tmp, max);
                if (!sha256Of(tmp).equalsIgnoreCase(sha256)) throw new IllegalStateException("SHA-256 校验失败");
                Files.createDirectories(cache.toPath().getParent());
                Files.move(tmp, cache.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                getLogger().info("完整运行库已就绪：" + cache.getName());
                getServer().getScheduler().scheduleTask(this, () -> activate(cache), false);
                return;
            } catch (Exception e) {
                last = e;
                getLogger().warning("下载源失败: " + e.getMessage());
                try { Files.deleteIfExists(tmp); } catch (Exception ignored) { }
            }
        }
        if (!stopped.get()) getLogger().alert("全部下载源失败：" + (last == null ? "未知" : String.valueOf(last.getMessage())));
    }

    private void download(String url, Path to, long max) throws Exception {
        javax.net.ssl.HttpsURLConnection conn =
            (javax.net.ssl.HttpsURLConnection) new java.net.URI(url).toURL().openConnection();
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(30_000);
        conn.setInstanceFollowRedirects(true);
        int code = conn.getResponseCode();
        if (code / 100 != 2) throw new IllegalStateException("HTTP " + code);
        if (conn.getContentLengthLong() > max) throw new IllegalStateException("文件超过上限");
        try (InputStream in = conn.getInputStream()) {
            Files.copy(in, to, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private String sha256Of(Path file) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            }
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    private void activate(File runtimeJar) {
        if (stopped.get()) return;
        PluginManager manager = getServer().getPluginManager();
        try {
            Plugin runtime = manager.loadPlugin(runtimeJar);
            if (runtime == null || !"HuHoBotPenguin".equals(runtime.getDescription().getName()))
                throw new IllegalStateException("平台未加载完整插件或身份不匹配");
            manager.enablePlugin(runtime);
            installed = runtime;
            getLogger().info("完整插件已加载并启用：" + runtime.getDescription().getVersion());
        } catch (Exception e) {
            getLogger().alert("运行库已校验但平台加载失败：" + e);
        }
    }

    @Override
    public void onDisable() {
        stopped.set(true);
        Thread w = worker;
        if (w != null) w.interrupt();
        Plugin runtime = installed;
        installed = null;
        if (runtime != null && runtime.isEnabled()) getServer().getPluginManager().disablePlugin(runtime);
    }
}
