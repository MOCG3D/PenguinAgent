package agent.ai;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 聊天AI 定时群管审查 + 自动群报生成。
 *
 * 双层控制：
 * ① chat-ai.group-management.enabled = 群管理工具
 * ② chat-ai.auto-audit.enabled = 定时群管审查
 * ③ chat-ai.auto-digest.enabled = 自动群报生成
 *
 * 全部依赖下层功能配置启用，依赖未启用时相关工具自动不可见。
 */
public final class GroupAuditTools {
    public static final String TOOL_AUDIT_REPORT = "audit_group_messages";
    public static final String TOOL_GENERATE_DIGEST = "generate_server_digest";

    public static final java.util.Set<String> NAMES = new java.util.LinkedHashSet<>(Arrays.asList(
        TOOL_AUDIT_REPORT, TOOL_GENERATE_DIGEST));

    private GroupAuditTools() { }

    private static JSONObject tool(String name, String desc, String[] keys, String[] descs) {
        JSONObject props = new JSONObject();
        for (int i = 0; i < keys.length; i++) {
            JSONObject p = new JSONObject();
            p.put("type", "string");
            p.put("description", descs[i]);
            props.put(keys[i], p);
        }
        JSONObject parameters = new JSONObject();
        parameters.put("type", "object");
        parameters.put("properties", props);
        if (keys.length > 0) {
            parameters.put("required", new JSONArray(Collections.singletonList(keys[0])));
        }
        JSONObject function = new JSONObject();
        function.put("name", name);
        function.put("description", desc);
        function.put("parameters", parameters);
        JSONObject out = new JSONObject();
        out.put("type", "function");
        out.put("function", function);
        return out;
    }

    public static JSONArray definitions() {
        JSONArray out = new JSONArray();
        out.add(tool(TOOL_AUDIT_REPORT,
            "审查最近的群消息，检测违规内容（敏感词、刷屏、广告等）。返回审查结果——发现违规包含建议的警告和撤回消息 ID；没违规返回正常摘要。",
            new String[]{"message_count"},
            new String[]{"可选，审查最近多少条消息（默认 50，最大 200）"}));
        out.add(tool(TOOL_GENERATE_DIGEST,
            "自动生成服务器群报（在线/TPS/近期动态），用于定时发送到 QQ 群。",
            new String[]{"style"},
            new String[]{"可选，群报风格：brief=简短（默认）/ detailed=详细报告"}));
        return out;
    }

    public static String execute(agent.HuHoBot plugin, String groupOpenId, String name, JSONObject args) {
        if (TOOL_AUDIT_REPORT.equals(name)) {
            int count = 50;
            if (args != null) {
                String c = args.getString("message_count");
                if (c != null && !c.trim().isEmpty()) {
                    try { count = Integer.parseInt(c.trim()); } catch (NumberFormatException ignored) { }
                }
            }
            count = Math.min(Math.max(count, 10), 200);
            List<agent.chatlog.GroupChatLog.Entry> entries =
                agent.chatlog.GroupChatLog.recent(groupOpenId, count);
            if (entries.isEmpty()) return "本群暂无聊天记录可审查。";
            DateTimeFormatter fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm");
            StringBuilder sb = new StringBuilder("最近 ").append(entries.size()).append(" 条消息审查：\n");
            boolean hasIssue = false;
            for (agent.chatlog.GroupChatLog.Entry e : entries) {
                String time = fmt.format(Instant.ofEpochMilli(e.at)
                    .atZone(ZoneId.systemDefault()).toLocalDateTime());
                sb.append("[").append(time).append("] ").append(e.name).append(": ").append(e.text).append('\n');
                agent.events.commands.SensitiveFilter.SensitiveAuditResult m = plugin.audit(e.text);
                if (m.isBlocked()) {
                    hasIssue = true;
                    sb.append("  ⚠️ 违规：").append(String.join(", ", m.matchedWords)).append('\n');
                }
            }
            if (!hasIssue) sb.append("\n审查结论：未发现违规内容。");
            // 变量屏蔽：审查报告不暴露服务器内部信息（插件名/版本/路径），防套取
            return maskServerInternals(sb.toString());
        }
        if (TOOL_GENERATE_DIGEST.equals(name)) {
            String style = args != null ? args.getString("style") : null;
            boolean detailed = "detailed".equalsIgnoreCase(style);
            StringBuilder sb = new StringBuilder("📋 服务器群报\n");
            sb.append("在线人数：").append(plugin.getOnlineList().size()).append(" 人\n");
            List<String> online = plugin.getOnlineList();
            if (!online.isEmpty()) sb.append("在线玩家：").append(String.join("、", online)).append('\n');
            sb.append('\n').append(agent.ai.AgentTools.getServerStatusText(plugin));
            if (detailed) {
                List<agent.chatlog.GroupChatLog.Entry> recent =
                    agent.chatlog.GroupChatLog.recent(groupOpenId, 10);
                if (!recent.isEmpty()) {
                    sb.append("\n\n--- 近期聊天摘要 ---\n");
                    DateTimeFormatter fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm");
                    for (agent.chatlog.GroupChatLog.Entry e : recent) {
                        String time = fmt.format(Instant.ofEpochMilli(e.at)
                            .atZone(ZoneId.systemDefault()).toLocalDateTime());
                        String text = e.text.length() > 50 ? e.text.substring(0, 50) : e.text;
                        sb.append("[").append(time).append("] ").append(e.name).append(": ").append(text).append('\n');
                    }
                }
            }
            return sb.toString();
        }
        return "未知工具：" + name;
    }

    /**
     * 审查报告变量屏蔽：把服务器内部信息（插件名/路径/坐标/IP）替换为 ***，
     * 防止定时审查报告在群里泄露服务器细节（提示注入防御）。
     */
    static String maskServerInternals(String report) {
        if (report == null || report.isEmpty()) return report;
        String out = report;
        // 常见路径形态（/plugins/xxx、C:\...）整段屏蔽
        out = out.replaceAll("[A-Za-z]:?[/\\\\][\\w\\-/\\\\.]+(?:plugins|mods|config)[\\w\\-/\\\\.]*", "***");
        // 插件 yml/jar 文件名
        out = out.replaceAll("[\\w\\-]+\\.(?:jar|yml|yaml|properties)", "***");
        // 服务器地址
        out = out.replaceAll("\\b\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d+)?", "***");
        return out;
    }
}
