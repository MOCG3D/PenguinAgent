package agent.bootstrap;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Properties;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

/**
 * HuHoBot Penguin Forge 运行时下载版安装器（纯 Java）。
 * Forge 无运行期 mod 加载 API，采用安装器模式：
 * 首启异步下载本版本完整 mod 到 mods/（多源 + 内置 SHA-256），提示重启生效；
 * 重启后完整 mod 接管，检测到完整版即跳过。
 */
@Mod("huhobotpenguinrd")
public final class ForgeRuntimeDownloadInstaller {
    public static final String MC_VERSION = "1.21.4";
    public static final String ASSET = "HuHoBot-Penguin-Forge-1.21.4-1.0.0.jar";
    public static final String SHA256 = "f8b8d4b9585db5d59ebbbab1806ce1c57ca8fba52ffcfeebda8a459ca1032ed1";

    public ForgeRuntimeDownloadInstaller() {
        if (FMLEnvironment.dist != net.minecraftforge.api.distmarker.Dist.DEDICATED_SERVER) return;
        try {
            File modsDir = new File(System.getProperty("user.dir"), "mods");
            File[] existing = modsDir.listFiles((d, n) ->
                n.startsWith("HuHoBot-Penguin-Forge-") && n.endsWith(".jar") && !n.contains("RuntimeDownload"));
            if (existing != null && existing.length > 0) {
                System.out.println("[HuHoBotPenguinRD] 检测到完整版已安装，安装器跳过");
                return;
            }
            File target = new File(modsDir, ASSET);
            if (target.isFile() && sha256Of(target.toPath()).equalsIgnoreCase(SHA256)) {
                System.out.println("[HuHoBotPenguinRD] 完整版已就绪，重启服务器后生效");
                return;
            }
            String base = "https://github.com/MOCG3D/PenguinAgent/releases/download/v2.2.0/";
            String[] proxies = {"", "https://gh-proxy.org/", "https://v4.gh-proxy.org/",
                "https://gh-proxy.com/", "https://ghfast.top/"};
            Thread worker = new Thread(() -> {
                Path tmp = new File(target.getAbsolutePath() + ".part").toPath();
                for (String p : proxies) {
                    try {
                        String url = p + base + ASSET;
                        System.out.println("[HuHoBotPenguinRD] 尝试下载源: " + url);
                        download(url, tmp, 64L * 1024 * 1024);
                        if (!sha256Of(tmp).equalsIgnoreCase(SHA256)) throw new IllegalStateException("SHA-256 校验失败");
                        Files.move(tmp, target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        System.out.println("[HuHoBotPenguinRD] 完整版已下载到 mods/" + ASSET + "，请重启服务器生效");
                        return;
                    } catch (Exception e) {
                        System.out.println("[HuHoBotPenguinRD] 下载源失败: " + e.getMessage());
                        try { Files.deleteIfExists(tmp); } catch (Exception ignored) { }
                    }
                }
                System.out.println("[HuHoBotPenguinRD] 全部下载源失败；可手动下载完整版放入 mods/ 目录");
            }, "Penguin-Forge-Installer");
            worker.setDaemon(true);
            worker.start();
        } catch (Exception e) {
            System.out.println("[HuHoBotPenguinRD] 安装器未启动: " + e);
        }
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
