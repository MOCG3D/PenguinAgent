package agent.ai;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.ArrayList;
import java.util.List;

/**
 * Agent 上下文管理（Java 手写版，原 Kotlin object 语义 1:1）。
 * token 估算、按边界安全裁剪、摘要压缩、删除最早的消息。
 */
public final class AgentContextManager {
    private static final int MESSAGE_OVERHEAD_TOKENS = 4;
    public static final String SUMMARY_MARK = "【以下是此前对话的压缩摘要，接手后请以此为准继续工作】";
    private static final String SUMMARY_PREFIX = SUMMARY_MARK;

    private AgentContextManager() { }

    public static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        int cjk = 0, other = 0;
        for (int i = 0; i < text.length(); i++) {
            int code = text.charAt(i);
            if ((code >= 0x2E80 && code <= 0x9FFF) || (code >= 0xF900 && code <= 0xFAFF) || (code >= 0xFF00 && code <= 0xFFEF)) cjk++;
            else other++;
        }
        return cjk + other / 4;
    }

    public static int estimateTokens(List<JSONObject> messages) {
        int total = 0;
        for (JSONObject msg : messages) {
            total += estimateTokens(msg.getString("content")) + MESSAGE_OVERHEAD_TOKENS;
        }
        return total;
    }

    public static List<JSONObject> dropOrphanToolMessages(List<JSONObject> messages) {
        int index = 0;
        while (index < messages.size() && "tool".equals(messages.get(index).getString("role"))) index++;
        return new ArrayList<>(messages.subList(index, messages.size()));
    }


    public static int tailStartIndex(List<JSONObject> messages, int keep) {
        int index = Math.max(messages.size() - keep, 0);
        while (index > 0 && "tool".equals(messages.get(index).getString("role"))) index--;
        return index;
    }

    /** 按条数裁剪上下文：保留首条 system 与最近的消息，且不拆散 tool 调用组。 */
    public static List<JSONObject> trimByCount(List<JSONObject> messages, int maxMessages) {
        List<JSONObject> cleaned = dropOrphanToolMessages(messages);
        if (cleaned.size() <= maxMessages) return cleaned;
        List<JSONObject> system = new ArrayList<>();
        if (!cleaned.isEmpty() && "system".equals(cleaned.get(0).getString("role"))) system.add(cleaned.get(0));
        List<JSONObject> rest = system.isEmpty() ? cleaned : new ArrayList<>(cleaned.subList(1, cleaned.size()));
        int room = Math.max(maxMessages - system.size(), 1);
        int start = tailStartIndex(rest, room);
        List<JSONObject> result = new ArrayList<>(system);
        result.addAll(rest.subList(start, rest.size()));
        return result;
    }

    private static final int MAX_TRANSCRIPT_CHARS = 4000;

    /** 把消息列表转写成人和模型都读得懂的转写文本。 */
    public static String renderTranscript(List<JSONObject> messages) {
        StringBuilder sb = new StringBuilder();
        for (int index = 0; index < messages.size(); index++) {
            JSONObject message = messages.get(index);
            String role = message.getString("role") == null ? "unknown" : message.getString("role");
            JSONArray toolCalls = message.getJSONArray("tool_calls");
            if ("assistant".equals(role) && toolCalls != null && !toolCalls.isEmpty()) {
                sb.append("[").append(index + 1).append("] assistant 请求调用工具：");
                List<String> names = new ArrayList<>();
                for (int i = 0; i < toolCalls.size(); i++) {
                    JSONObject call = toolCalls.getJSONObject(i);
                    if (call == null) continue;
                    JSONObject function = call.getJSONObject("function");
                    if (function == null) continue;
                    String name = function.getString("name");
                    if (name == null) continue;
                    String arguments = function.getString("arguments") == null ? "" : function.getString("arguments");
                    names.add(name + " " + arguments.substring(0, Math.min(400, arguments.length())));
                }
                sb.append(String.join("；", names)).append("\n");
                continue;
            }
            String label;
            switch (role) {
                case "system": label = "系统设定"; break;
                case "user": label = "用户"; break;
                case "assistant": label = "助手"; break;
                case "tool": label = "工具结果"; break;
                default: label = role;
            }
            String content = message.getString("content") == null ? "" : message.getString("content");
            content = content.substring(0, Math.min(MAX_TRANSCRIPT_CHARS, content.length()));
            sb.append("[").append(index + 1).append("] ").append(label).append("：").append(content).append("\n");
        }
        return sb.toString().trim();
    }

    public static int dropOldest(List<JSONObject> messages, int count) {
        List<JSONObject> safe = dropOrphanToolMessages(messages);
        int actual = Math.min(count, safe.size());
        if (actual <= 0) return 0;
        messages.clear();
        messages.addAll(safe.subList(actual, safe.size()));
        // 把被裁掉的 assistant(tool_calls) + tool 配对完整移除
        while (!messages.isEmpty() && "assistant".equals(messages.get(0).getString("role"))
                && messages.get(0).containsKey("tool_calls")) {
            messages.remove(0);
            if (!messages.isEmpty() && "tool".equals(messages.get(0).getString("role"))) messages.remove(0);
            else break;
        }
        return actual;
    }

    public static String getSummaryMark() { return SUMMARY_MARK; }

    public static String summaryCard(String summary) {
        return block("📄", "上下文压缩摘要", summary);
    }

    public static void compress(agent.HuHoBot plugin, AgentSession session, AgentConfig config,
                                kotlin.jvm.functions.Function1<String, kotlin.Unit> onResult) {
        List<JSONObject> before = new ArrayList<>(session.messages);
        int target = config.context.compressTarget;
        int keep = config.context.compressKeep;
        if (before.size() <= keep + 2) {
            onResult.invoke("上下文太短，无需压缩");
            return;
        }
        List<JSONObject> compressible = dropOrphanToolMessages(before);
        String summarySource = buildSummarySource(compressible, keep);
        String prompt = config.effectiveCompressPrompt().replace("{target}", String.valueOf(target));
        prompt += "\n\n以下是需要压缩的对话：\n" + summarySource;
        List<JSONObject> messages = new ArrayList<>();
        JSONObject userMsg = new JSONObject();
        userMsg.put("role", "user");
        userMsg.put("content", prompt);
        messages.add(userMsg);
        try {
            AgentApiClient client = new AgentApiClient(config.baseUrl, config.apiKey, config.model,
                "", "", config.maxTokens, config.timeoutSeconds, null, config.endpointChain(), null);
            String summary = client.chat(messages, null).content;
            if (summary == null || summary.trim().isEmpty()) {
                onResult.invoke("压缩结果为空");
                return;
            }
            session.messages.clear();
            JSONObject summaryMsg = new JSONObject();
            summaryMsg.put("role", "user");
            summaryMsg.put("content", SUMMARY_MARK + "\n" + summary.trim());
            session.messages.add(summaryMsg);
            onResult.invoke("✅ 压缩完成");
        } catch (Throwable t) {
            onResult.invoke("压缩失败：" + t.getMessage());
        }
    }

    private static String buildSummarySource(List<JSONObject> messages, int keepRecent) {
        StringBuilder sb = new StringBuilder();
        int end = Math.max(0, messages.size() - keepRecent);
        for (int i = 0; i < end; i++) {
            JSONObject msg = messages.get(i);
            String role = msg.getString("role");
            String content = msg.getString("content");
            if (content == null || content.trim().isEmpty()) continue;
            sb.append("[").append(role).append("] ").append(content, 0, Math.min(2000, content.length())).append("\n\n");
        }
        return sb.toString();
    }

    private static String block(String emoji, String tag, String content) {
        return emoji + " **" + tag + "**\n" + content.trim();
    }
}
