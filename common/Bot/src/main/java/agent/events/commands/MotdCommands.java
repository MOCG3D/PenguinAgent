package agent.events.commands;

import agent.HuHoBot;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import kotlin.Pair;

/** /motd 查询 MC 服务器状态（状态 JSON + 图片）。 */
public class MotdCommands extends CommandSupport {
    /** MOTD 查询服务（状态 JSON + app_img 图片）。 */
    private static final String MOTD_API_BASE = "https://motd.txssb.cn/api";
    private static final String MOTD_API_REFERER = "https://motd.txssb.cn/";

    public MotdCommands() { }

    /** 根据 /motd 参数生成状态 JSON 接口与图片接口地址。 */
    static Pair<String, String> buildApiUrls(String input) {
        Target target = parseTarget(input);
        StringBuilder query = new StringBuilder();
        try {
            query.append("ip=").append(URLEncoder.encode(target.host, "UTF-8"));
        } catch (Exception e) {
            query.append("ip=").append(target.host);
        }
        // 显式给了端口才传 port；否则交给 stype=auto 解析 SRV 记录
        if (target.port != null) query.append("&port=").append(target.port);
        query.append("&stype=auto&lang=zh-CN");
        return new Pair<>(MOTD_API_BASE + "/status?" + query, MOTD_API_BASE + "/app_img?" + query);
    }

    private static final class Target {
        final String host;
        final Integer port;

        Target(String host, Integer port) {
            this.host = host;
            this.port = port;
        }
    }

    /** 解析 /motd 的地址参数（host[:port] / [IPv6]:port / 裸 IPv6）。 */
    private static Target parseTarget(String input) {
        String trimmed = input.trim();
        if (trimmed.startsWith("[")) {
            int end = trimmed.indexOf(']');
            if (end > 0) {
                String host = trimmed.substring(1, end);
                String rest = trimmed.substring(end + 1);
                if (rest.startsWith(":")) rest = rest.substring(1);
                Integer port = parseIntOrNull(rest);
                return new Target(host, port != null ? Math.min(Math.max(port, 1), 65535) : null);
            }
        }
        // 仅当只有一个冒号时才按 host:port 切分，避免破坏不带方括号的 IPv6
        int colon = trimmed.lastIndexOf(':');
        int first = trimmed.indexOf(':');
        if (colon > 0 && first == colon) {
            Integer port = parseIntOrNull(trimmed.substring(colon + 1));
            if (port != null) {
                return new Target(trimmed.substring(0, colon), Math.min(Math.max(port, 1), 65535));
            }
        }
        return new Target(trimmed, null);
    }

    private static Integer parseIntOrNull(String s) {
        if (s == null || s.isEmpty()) return null;
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return null; }
    }

    @Commands(command = "motd", describe = "查询 MC 服务器状态")
    public void motd(HuHoBot plugin, GroupMessageEvent event, String params) {
        String input = params.trim();
        if (input.isEmpty()) {
            reply(plugin, event, "用法: /motd <服务器地址[:端口]>\n示例: /motd mc.hypixel.net\n示例: /motd mc.hypixel.net:25566");
            return;
        }
        Pair<String, String> urls = buildApiUrls(input);
        String apiUrl = urls.getFirst();
        String imgUrl = urls.getSecond();
        try {
            JSONObject response = fetchJson(apiUrl);
            if (response == null) {
                reply(plugin, event, "查询失败，请检查服务器地址是否正确");
                return;
            }
            String status = response.getString("status") != null ? response.getString("status") : "unknown";
            if (!"online".equals(status)) {
                String error = response.getString("error") != null ? response.getString("error") : "服务器离线或无法连接";
                reply(plugin, event, "服务器 " + input + " 当前离线\n" + error);
                return;
            }
            String serverType = response.getString("type") != null ? response.getString("type") : "Java";
            String version = response.getString("version") != null ? response.getString("version") : "未知";
            int protocol = response.getIntValue("protocol");
            int delay = response.getIntValue("delay");
            String motdText = response.getString("pureMotd");
            if (motdText == null && response.getJSONObject("motd") != null) {
                motdText = response.getJSONObject("motd").getString("pureMotd");
            }
            if (motdText == null) motdText = "未知";
            JSONObject playersObj = response.getJSONObject("players");
            int playersOnline = playersObj != null ? playersObj.getIntValue("online") : 0;
            int playersMax = playersObj != null ? playersObj.getIntValue("max") : 0;
            String sampleStr = playersObj != null && playersObj.getString("sample") != null
                ? playersObj.getString("sample") : "";
            StringBuilder markdown = new StringBuilder();
            markdown.append("**MC 服务器状态查询**\n\n");
            markdown.append("类型: ").append(serverType).append('\n');
            markdown.append("状态: 在线\n");
            markdown.append("MOTD: ").append(motdText).append('\n');
            markdown.append("版本: ").append(version).append('\n');
            if (protocol > 0) markdown.append("协议: ").append(protocol).append('\n');
            markdown.append("在线人数: ").append(playersOnline).append('/').append(playersMax).append('\n');
            markdown.append("延迟: ").append(delay).append("ms\n");
            if (!sampleStr.isEmpty() && !"无".equals(sampleStr)) {
                markdown.append('\n').append("**在线玩家:**\n");
                for (String name : sampleStr.split(",")) {
                    String trimmedName = name.trim();
                    if (!trimmedName.isEmpty()) markdown.append("- ").append(trimmedName).append('\n');
                }
            }
            String groupOpenId = groupId(event);
            plugin.replyWithImg(event, "", imgUrl);
            plugin.sendMarkdownToGroup(groupOpenId, markdown.toString(), null);
        } catch (Exception e) {
            plugin.log_error("MOTD 查询异常: " + e.getMessage());
            reply(plugin, event, "查询出错: " + e.getMessage());
        }
    }

    private JSONObject fetchJson(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");
            conn.setRequestProperty("Referer", MOTD_API_REFERER);
            conn.setRequestProperty("Accept", "application/json, text/plain, */*");
            if (conn.getResponseCode() != 200) return null;
            InputStream stream = conn.getInputStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = stream.read(b)) > 0) buf.write(b, 0, n);
            stream.close();
            return JSON.parseObject(new String(buf.toByteArray(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) try { conn.disconnect(); } catch (Exception ignored) { }
        }
    }
}
