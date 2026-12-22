package agent.bootstrap;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

/**
 * HuHoBot Penguin Allay 运行时下载版安装器（纯 Java）。
 * 首启异步下载完整版插件到 plugins/ 目录（多源 + 内置 SHA-256），提示重启生效；
 * 重启后完整插件接管，检测到完整版即跳过。
 */
public final class AllayRuntimeDownloadInstaller extends org.allaymc.api.plugin.Plugin {
    public static final String ASSET = "HuHoBot-Penguin_Allay-2.2.0-java.jar";
    public static final String SHA256 = "6069b8e987abd686e16e35268e239a0aa407687c5f060d6bd61593bd4c424dd9";

    @Override
    public void onEnable() {
        File pluginsDir = new File("plugins");
        File[] existing = pluginsDir.listFiles((d, n) ->
            n.startsWith("HuHoBot-Penguin-Allay-") && n.endsWith(".jar") && !n.contains("RuntimeDownload"));
        if (existing != null && existing.length > 0) {
            getPluginLogger().info("检测到完整版已安装，安装器跳过");
            return;
        }
        File target = new File(pluginsDir, ASSET);
        if (target.isFile() && sha256Of(target.toPath()).equalsIgnoreCase(SHA256)) {
            getPluginLogger().info("完整版已就绪，重启服务器后生效");
            return;
        }
        Thread worker = new Thread(() -> {
            Path tmp = new File(target.getAbsolutePath() + ".part").toPath();
            String base = "https://github.com/MOCG3D/PenguinAgent/releases/download/v2.2.0/";
            String[] proxies = {"", "https://gh-proxy.org/", "https://v4.gh-proxy.org/",
                "https://gh-proxy.com/", "https://ghfast.top/"};
            for (String p : proxies) {
                try {
                    String url = p + base + ASSET;
                    getPluginLogger().info("尝试下载源: " + url);
                    download(url, tmp, 64L * 1024 * 1024);
                    if (!sha256Of(tmp).equalsIgnoreCase(SHA256)) throw new IllegalStateException("SHA-256 校验失败");
                    Files.move(tmp, target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    getPluginLogger().info("完整版已下载到 plugins/，请重启服务器生效");
                    return;
                } catch (Exception e) {
                    getPluginLogger().warn("下载源失败: " + e.getMessage());
                    try { Files.deleteIfExists(tmp); } catch (Exception ignored) { }
                }
            }
            getPluginLogger().warn("全部下载源失败；可手动下载完整版放入 plugins/ 目录");
        }, "Penguin-Allay-Installer");
        worker.setDaemon(true);
        worker.start();
    }

    private void download(String url, Path to, long max) throws Exception {
        javax.net.ssl.HttpsURLConnection conn =
            (javax.net.ssl.HttpsURLConnection) new java.net.URI(url).toURL().openConnection();
        conn.setConnectTimeout(10_000);
        conn.setReadTimeout(60_000);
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
}
