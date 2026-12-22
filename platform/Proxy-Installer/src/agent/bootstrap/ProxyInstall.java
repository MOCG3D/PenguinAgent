package agent.bootstrap;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

/** 代理端安装器共享逻辑：下载完整 Proxy jar 到 plugins/ 目录，提示重启生效。 */
public final class ProxyInstall {
    public static final String ASSET = "HuHoBot-Penguin_Proxy-2.2.0-java.jar";
    public static final String SHA256 = "aa74489adf3422bb13683899dc327a202676ab29a782ba9dc788790c2818c6c6";

    public static boolean fullPresent() {
        File f = new File("plugins", ASSET);
        return f.isFile() && sha256Of(f.toPath()).equalsIgnoreCase(SHA256);
    }

    public static void install(Runnable onStarted) {
        if (fullPresent()) {
            System.out.println("[HuHoBotPenguinRD] 完整版已就绪，重启代理端后生效");
            return;
        }
        Thread worker = new Thread(() -> {
            Path tmp = new File("plugins", ASSET + ".part").toPath();
            String base = "https://github.com/MOCG3D/PenguinAgent/releases/download/v2.2.0/";
            String[] proxies = {"", "https://gh-proxy.org/", "https://v4.gh-proxy.org/",
                "https://gh-proxy.com/", "https://ghfast.top/"};
            for (String p : proxies) {
                try {
                    String url = p + base + ASSET;
                    System.out.println("[HuHoBotPenguinRD] 尝试下载源: " + url);
                    download(url, tmp, 64L * 1024 * 1024);
                    if (!sha256Of(tmp).equalsIgnoreCase(SHA256)) throw new IllegalStateException("SHA-256 校验失败");
                    Files.move(tmp, new File("plugins", ASSET).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    System.out.println("[HuHoBotPenguinRD] 完整版已下载到 plugins/，请重启代理端生效");
                    return;
                } catch (Exception e) {
                    System.out.println("[HuHoBotPenguinRD] 下载源失败: " + e.getMessage());
                    try { Files.deleteIfExists(tmp); } catch (Exception ignored) { }
                }
            }
            System.out.println("[HuHoBotPenguinRD] 全部下载源失败；可手动下载完整版放入 plugins/ 目录");
        }, "Penguin-Proxy-Installer");
        worker.setDaemon(true);
        worker.start();
        if (onStarted != null) onStarted.run();
    }

    static void download(String url, Path to, long max) throws Exception {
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

    static String sha256Of(Path file) {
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
