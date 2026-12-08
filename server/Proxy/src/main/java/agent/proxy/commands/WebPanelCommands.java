package agent.proxy.commands;

import agent.proxy.HuHoBotProxy;
import agent.web.WebPanelClient;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Consumer;
import org.yaml.snakeyaml.Yaml;

/**
 * Velocity / BungeeCord 共用的 WebPanel 子命令实现（原 KT internal object）。
 *
 * send 由平台端提供，负责把消息切回主线程发给命令发送者。
 */
public final class WebPanelCommands {
    private static final java.util.regex.Pattern TOKEN_RE = java.util.regex.Pattern.compile("^[a-z0-9]{10}$");

    private WebPanelCommands() { }

    public static void webpanel(HuHoBotProxy plugin, Consumer<String> send) {
        send.accept("正在上传 config.yml 并生成 WebPanel 链接…");
        plugin.submitAsync(() -> {
            String message;
            try {
                File file = plugin.getConfigFile();
                if (file == null) {
                    throw new IllegalStateException("找不到 config.yml，请先启动一次代理生成默认配置");
                }
                if (!file.isFile()) {
                    throw new IllegalStateException("找不到 config.yml，请先启动一次代理生成默认配置");
                }
                String content = new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                agent.web.WebPanelClient.UploadResult result = WebPanelClient.upload(file, content, file.getName());
                message = "WebPanel 链接: " + result.url
                    + "\n在网页上修改并保存后，执行 " + result.command + " 即可应用到代理。";
            } catch (Exception error) {
                message = "生成 WebPanel 失败：" + error.getMessage();
            }
            send.accept(message);
        });
    }

    public static void apply(HuHoBotProxy plugin, String token, Consumer<String> send) {
        if (token == null || !TOKEN_RE.matcher(token.trim()).matches()) {
            send.accept("用法: /huhobot config <面板ID>");
            return;
        }
        File file = plugin.getConfigFile();
        if (file == null || !file.isFile()) {
            send.accept("找不到 config.yml，无法应用 WebPanel 配置。");
            return;
        }
        send.accept("正在从 WebPanel 拉取配置并重载…");
        plugin.submitAsync(() -> {
            String message;
            try {
                String text = WebPanelClient.fetchConfig(file, token.trim());
                // 先用 SnakeYAML 校验，坏文件绝不覆盖现有配置。
                Object parsed = new Yaml().load(text);
                if (!(parsed instanceof Map) || !((Map<?, ?>) parsed).containsKey("bot")) {
                    throw new IllegalStateException("配置缺少 bot 段，已拒绝覆盖");
                }
                if (!WebPanelClient.writeConfig(file, text)) {
                    throw new IllegalStateException("写入 config.yml 失败");
                }
                plugin.submit(plugin::reloadPluginConfig);
                message = "已应用 WebPanel 配置，代理正在重载。";
            } catch (Exception error) {
                message = "应用 WebPanel 配置失败：" + error.getMessage();
            }
            send.accept(message);
        });
    }
}
