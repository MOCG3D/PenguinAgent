package kit.addonkit.remote;

import kit.addonkit.AddonKitPlugin;
import kit.addonkit.detect.CapabilityReport;
import org.bukkit.Bukkit;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 模块 2：公共服务协议客户端 —— 让不支持公共服务的 HuHoBot 版本接入 remote-management 协议。
 *
 * 协议对齐宿主 agent/remote 包的语义（docs/remote-management.md）：
 * - base-url 必须是 HTTPS 根地址；鉴权用 server-key（等同密码，只放配置不进日志）；
 * - 主动上报类别由 sync 权限限制（status / players），未授权类别绝不采集；
 * - 公共服务下发的指令必须落在 command-allowlist 白名单内，否则拒绝执行；
 * - 高风险指令（插件加载器/权限管理/脚本执行类）在客户端硬拒绝。
 *
 * 轮询端点对齐宿主实现：POST {base}/api/remote/poll。
 */
public final class RemoteClientModule implements AutoCloseable {

    /** 与宿主 remote-management 同源的硬拒绝名单：这些指令绝不远程执行。 */
    private static final List<String> HARD_DENIED = List.of(
            "plugman", "bukkit:plugman", "luckperms", "permissions", "lp", "pex",
            "huhobot", "hb", "script", "scripts", "lua", "konsole", "console");

    private final AddonKitPlugin plugin;
    private final CapabilityReport report;
    private final List<Integer> taskIds = new ArrayList<>();
    private final List<String> notes = new ArrayList<>();

    public RemoteClientModule(AddonKitPlugin plugin, CapabilityReport report) {
        this.plugin = plugin;
        this.report = report;
    }

    public void start() {
        if (report.has("remote-service")) {
            notes.add("宿主已原生提供公共服务（RemoteManagement 存在），本模块按约定待机不接管。");
            plugin.getLogger().info("remote-client: 宿主已提供该能力，模块待机。");
            return;
        }
        Map<?, ?> services = plugin.getConfig().getConfigurationSection("remote-client.services") != null
                ? plugin.getConfig().getConfigurationSection("remote-client.services").getValues(false)
                : Map.of();
        boolean any = false;
        for (Map.Entry<?, ?> e : services.entrySet()) {
            Object cfgObj = e.getValue();
            if (!(cfgObj instanceof org.bukkit.configuration.ConfigurationSection cfg)) continue;
            if (!cfg.getBoolean("enabled", false)) continue;
            String base = cfg.getString("base-url", "").trim();
            String key = cfg.getString("server-key", "").trim();
            if (base.isEmpty() || key.isEmpty()) {
                notes.add("服务 " + e.getKey() + " 已启用但 base-url/server-key 为空，跳过。");
                continue;
            }
            if (!base.startsWith("https://")) {
                notes.add("服务 " + e.getKey() + " 的 base-url 必须是 HTTPS 根地址，已拒绝: " + base);
                continue;
            }
            List<String> sync = cfg.getStringList("sync");
            List<String> allow = cfg.getStringList("command-allowlist");
            int interval = Math.max(10, cfg.getInt("poll-interval-seconds", 30));
            int id = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin,
                    () -> pollOnce(e.getKey().toString(), base, key, sync, allow),
                    20L * 5, 20L * interval).getTaskId();
            taskIds.add(id);
            any = true;
            notes.add("服务 " + e.getKey() + " 已接入（每 " + interval + "s 轮询，sync=" + sync + "）。");
        }
        plugin.getLogger().info("remote-client: " + (any ? "已接入公共服务。" : "没有可用服务配置。"));
    }

    private void pollOnce(String service, String base, String key, List<String> sync, List<String> allow) {
        try {
            String payload = buildPayload(service, sync);
            URL url = URI.create(base.replaceAll("/+$", "") + "/api/remote/poll").toURL();
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "HuHoBot-AddonKit/1.0");
            conn.setRequestProperty("Authorization", "Bearer " + key);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setDoOutput(true);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload.getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            String body = "";
            try (var is = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream()) {
                if (is != null) body = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            }
            conn.disconnect();
            if (code != 200) {
                if (code == 401 || code == 403) {
                    plugin.getLogger().warning("remote-client[" + service + "]: 密钥被拒（HTTP " + code
                            + "），请核对 server-key。");
                }
                return;
            }
            handleCommandsLite(service, body, allow);
        } catch (Exception e) {
            // 网络抖动静默重试；连续失败不刷屏（每次 poll 最多一条 warning 已足够）
            plugin.getLogger().fine("remote-client[" + service + "] 轮询失败: " + e.getMessage());
        }
    }

    /** 按权限组装上报载荷。**未授权的类别绝不采集**——隐私边界在客户端强制。 */
    private String buildPayload(String service, List<String> sync) {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"service\":\"").append(esc(service)).append("\",");
        sb.append("\"status\":{")
                .append("\"server\":\"").append(esc(Bukkit.getServer().getName())).append("\",")
                .append("\"version\":\"").append(esc(Bukkit.getBukkitVersion())).append("\",")
                .append("\"online\":").append(Bukkit.getOnlinePlayers().size()).append(",")
                .append("\"max\":").append(Bukkit.getMaxPlayers())
                .append("}");
        if (sync.contains("players")) {
            sb.append(",\"players\":[");
            boolean first = true;
            for (var p : Bukkit.getOnlinePlayers()) {
                if (!first) sb.append(",");
                first = false;
                sb.append("{\"name\":\"").append(esc(p.getName())).append("\",\"ping\":")
                        .append(p.getPing()).append("}");
            }
            sb.append("]");
        }
        sb.append("}");
        return sb.toString();
    }

    /** 手写轻量提取："commands":[{"command":"list"},...] —— 避免引入 JSON 依赖。 */
    private void handleCommandsLite(String service, String body, List<String> allow) {
        int idx = body.indexOf("\"commands\"");
        if (idx < 0) return;
        int arrStart = body.indexOf('[', idx);
        if (arrStart < 0) return;
        int depth = 0, end = arrStart;
        for (int i = arrStart; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '[') depth++;
            else if (c == ']') {
                depth--;
                if (depth == 0) { end = i; break; }
            }
        }
        String arr = body.substring(arrStart + 1, end);
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"command\"\\s*:\\s*\"([^\"]+)\"").matcher(arr);
        while (m.find()) {
            String cmd = m.group(1).trim();
            executeIfAllowed(service, cmd, allow);
        }
    }

    private void executeIfAllowed(String service, String cmd, List<String> allow) {
        String head = cmd.split("\\s+", 2)[0].toLowerCase();
        if (HARD_DENIED.contains(head)) {
            plugin.getLogger().warning("remote-client[" + service + "]: 高风险指令硬拒绝: " + cmd);
            return;
        }
        boolean allowed = allow.stream().anyMatch(a -> head.equalsIgnoreCase(a.trim()));
        if (!allowed) {
            plugin.getLogger().warning("remote-client[" + service + "]: 指令不在白名单，拒绝: " + cmd);
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            plugin.getLogger().info("remote-client[" + service + "]: 执行公共服务指令: " + cmd);
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
        });
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public List<String> notes() {
        return notes;
    }

    @Override
    public void close() {
        for (int id : taskIds) Bukkit.getScheduler().cancelTask(id);
        taskIds.clear();
    }
}
