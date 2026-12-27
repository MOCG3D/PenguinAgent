package agent.ai;

import agent.provider.BotShared;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 群员聊天 AI（Java 手写版，原 Kotlin object 语义 1:1）。 */
public final class ChatAiManager {
    private static final String DEFAULT_PROMPT =
        "你是一个 Minecraft 服务器 QQ 群里的聊天助手，回答要简洁友好，默认使用中文。"
        + "服务器相关问题（在线情况、玩法）可以用提供的工具查询；其余话题正常闲聊。"
        + "如果用户要求你用语音说话、朗读内容，或你想以口播形式回答，可以调用 speak_tts 工具发送语音消息；"
        + "调用语音工具后不要再重复发一遍文字。";

    private static final Map<String, List<JSONObject>> SESSIONS = new ConcurrentHashMap<>();
    private static final Set<String> RUNNING = ConcurrentHashMap.newKeySet();

    private ChatAiManager() { }

    public static boolean handle(agent.HuHoBot plugin, String groupOpenId, String senderOpenId,
                                 String senderName, String content,
                                 kotlin.jvm.functions.Function1<String, kotlin.Unit> reply) {
        AgentConfig config = config();
        if (config == null) {
            plugin.log_warning("聊天 AI 已收到消息但配置不完整（chat-ai.enabled/base-url/api-key 检查）");
            return false;
        }
        plugin.log_info("聊天 AI 开始处理: " + content);
        if (!AiAccess.allow(plugin.getChatAiWhitelist(), plugin.getChatAiBlacklist(), senderOpenId, groupOpenId)) {
            return false;
        }
        TtsManager.beginTurn(groupOpenId);
        String text = content.trim();
        String trigger = plugin.getChatAiTrigger() == null ? "" : plugin.getChatAiTrigger().trim();
        if (!trigger.isEmpty() && text.toLowerCase().startsWith(trigger.toLowerCase())) {
            text = text.substring(trigger.length()).trim();
        }
        if (text.isEmpty()) text = "你好";
        text = AiContentGuard.maskInbound(plugin, text);
        if (!RUNNING.add(groupOpenId)) {
            reply.invoke("上一条还在思考中，稍等一下再问我…");
            return true;
        }
        try {
            List<JSONObject> messages = SESSIONS.computeIfAbsent(groupOpenId, k -> new ArrayList<>());
            messages.add(msg("user", senderName + "：" + text));
            trimByCount(messages, Math.min(Math.max(plugin.getChatAiMaxContext(), 4), 100));
            AgentApiClient client = buildClient(config);
            JSONArray tools = buildTools(plugin, config);
            String reply0 = null;
            for (int step = 0; step < 5; step++) {
                AgentApiClient.AgentChatResult result;
                // 网络抖动重试：连接被掐（proot 沙盒常见）时自动重试最多 2 次，间隔 3s
                AgentApiClient.AgentChatResult okResult = null;
                Throwable lastError = null;
                for (int retry = 0; retry < 3; retry++) {
                    try {
                        okResult = client.chat(prepare(messages, plugin), tools);
                        lastError = null;
                        break;
                    } catch (Throwable error) {
                        lastError = error;
                        if (retry < 2) {
                            plugin.log_info("聊天 AI 请求网络失败，3s 后重试(" + (retry + 1) + "/2): " + error.getMessage());
                            try { Thread.sleep(3000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                        }
                    }
                }
                if (lastError != null || okResult == null) {
                    plugin.log_error("聊天 AI 调用失败（已重试）: " + (lastError != null ? lastError.getMessage() : "空结果"));
                    reply0 = null;
                    break;
                }
                result = okResult;
                JSONArray calls = result.toolCalls;
                if (calls == null || calls.isEmpty()) {
                    reply0 = result.content != null && !result.content.trim().isEmpty() ? result.content.trim() : null;
                    break;
                }
                messages.add(assistantMsg(result.content, calls));
                for (int i = 0; i < calls.size(); i++) {
                    JSONObject call = calls.getJSONObject(i);
                    if (call == null) continue;
                    JSONObject function = call.getJSONObject("function");
                    if (function == null) continue;
                    String name = function.getString("name");
                    if (name == null) continue;
                    if ("speak_tts".equals(name)) {
                        // 语音工具执行成功即结束本轮（防止 AI 连续再调 TTS 造成重复语音）
                        JSONObject spArgs = AgentTools.parseArguments(function.getString("arguments"));
                        String output = executeChatTool(plugin, config, name, spArgs, groupOpenId);
                        messages.add(toolMsg(call.getString("id") != null ? call.getString("id") : "call_" + i, output));
                        if (output.startsWith("语音已发送")) {
                            reply0 = null; // 语音已直接送达，不再补文字
                            break;
                        }
                        continue;
                    }
                    JSONObject args = AgentTools.parseArguments(function.getString("arguments"));
                    String output = executeChatTool(plugin, config, name, args, groupOpenId);
                    messages.add(toolMsg(call.getString("id") != null ? call.getString("id") : "call_" + i, output));
                }
            }
            if (reply0 == null) {
                reply.invoke("AI 没有给出有效回复");
                return true;
            }
            AiContentGuard.FilterResult guard = AiContentGuard.filterOutbound(plugin, reply0);
            String safe = guard.text;
            if (safe.length() > 2000) safe = safe.substring(0, 2000);
            reply.invoke(safe);
            return true;
        } catch (Throwable t) {
            reply.invoke("处理失败：" + t.getMessage());
            return true;
        } finally {
            RUNNING.remove(groupOpenId);
        }
    }

    public static void clear(String groupOpenId) {
        List<JSONObject> list = SESSIONS.remove(groupOpenId);
        if (list != null) list.clear();
    }

    public static int sizeOf(String groupOpenId) {
        List<JSONObject> list = SESSIONS.get(groupOpenId);
        return list != null ? list.size() : 0;
    }

    public static String compress(agent.HuHoBot plugin, String groupOpenId) {
        List<JSONObject> messages = SESSIONS.get(groupOpenId);
        if (messages == null || messages.size() < 4) return "上下文太短，无需压缩";
        AgentConfig config = agentConfig();
        if (config == null) return "AI Agent 未配置，无法使用压缩功能";
        AgentApiClient client = new AgentApiClient(config.baseUrl, config.apiKey, config.model,
            "", "", config.maxTokens, config.timeoutSeconds, null, config.endpointChain(), null);
        String transcript = AgentContextManager.renderTranscript(messages);
        // 结构化压缩模板（与 Agent 上下文压缩同源）：实体对照/关键事实逐字保留，防压缩丢信息
        String prompt = config.effectiveCompressPrompt() + "\n\n【待压缩的群聊记录】\n" + transcript;
        List<JSONObject> msgs = new ArrayList<>();
        msgs.add(msg("user", prompt));
        try {
            AgentApiClient.AgentChatResult result = client.chat(msgs, null);
            String summary = result.content;
            messages.clear();
            JSONObject summaryMsg = new JSONObject();
            summaryMsg.put("role", "user");
            summaryMsg.put("content", "[上下文摘要] " + (summary != null ? summary : ""));
            messages.add(summaryMsg);
            return "✅ 已压缩 " + (messages.size() + 1) + " 条消息为摘要";
        } catch (Throwable t) {
            return "压缩失败：" + t.getMessage();
        }
    }

    private static AgentConfig agentConfig() {
        try {
            agent.HuHoBot plugin = BotShared.getPluginOrNull();
            return plugin != null ? plugin.getAgentConfig() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static AgentConfig config() {
        try {
            agent.HuHoBot plugin = BotShared.getPluginOrNull();
            if (plugin == null || !plugin.getChatAiEnabled()) return null;
            String baseUrl = plugin.getChatAiBaseUrl();
            String apiKey = plugin.getChatAiApiKey();
            if (baseUrl == null || baseUrl.trim().isEmpty() || apiKey == null || apiKey.trim().isEmpty()) return null;
            String model = plugin.getChatAiModel();
            String m = model != null && !model.trim().isEmpty() ? model.trim() : "gpt-4o-mini";
            AgentCommandMode mode = AgentCommandMode.AUTO;
            return new AgentConfig(true, baseUrl.trim(), apiKey.trim(), m, mode,
                false, "", "", AgentThinkVisibility.LOG, false, "",
                new AgentContextConfig(4000, 20, "", 10),
                null, 45, 15, 300, "", null, "", "", "", false, "",
                plugin.getAgentExtraHeaders(), null, null, null, null, null, null, "chat",
                false, "default", 0);
        } catch (Throwable t) {
            return null;
        }
    }

    private static AgentApiClient buildClient(AgentConfig config) {
        if (config.isThink()) {
            return new AgentApiClient(config.baseUrl, config.apiKey, config.model,
                config.thinkLevel, config.thinkParam, null, 120, null, config.endpointChain(), null);
        }
        return new AgentApiClient(config.baseUrl, config.apiKey, config.model,
            "", "", null, 120, null, config.endpointChain(), null);
    }

    private static JSONArray buildTools(agent.HuHoBot plugin, AgentConfig config) {
        JSONArray tools = new JSONArray();
        // TTS 语音回复工具：配置可用即注册（AI 可选择用语音回答）
        if (TtsManager.anyModelAvailable()) {
            tools.add(TtsManager.speakTool(
                "用语音消息回复用户。当用户要求语音/朗读，或内容适合口播时调用。mode: preset=预置音色, natural=按 description 描述生成音色, clone=克隆音色"));
        }
        // 群上下文工具：看聊天历史/转写语音/查看图片（只读，聊天 AI 与 Agent 共用）
        tools.addAll(GroupContextTools.definitions());
        // 创作工具：函数绘图/SVG 生成（生成后自检并发送）
        tools.addAll(CreativeTools.definitions());
        // 定时群管审查+自动群报（chat-ai.auto-audit/auto-digest 启用时）
        if (plugin.getChatAiAutoAuditEnabled() || plugin.getChatAiAutoDigestEnabled()) {
            tools.addAll(GroupAuditTools.definitions());
        }
        // 群管理工具（聊天AI 默认不含；仅当 chat-ai.group-management.enabled 时开放，
        // 且仍受下层配置启用限制——双层控制）
        if (plugin.getChatAiGroupManagementEnabled()) {
            tools.addAll(GroupManagementTools.definitions());
        }
        String provider = config.searchProvider.trim();
        if (!provider.isEmpty() && !"none".equals(provider)) {
            JSONObject parameters = new JSONObject();
            JSONObject props = new JSONObject();
            JSONObject queryProp = new JSONObject();
            queryProp.put("type", "string");
            props.put("query", queryProp);
            parameters.put("type", "object");
            parameters.put("properties", props);
            parameters.put("required", new JSONArray(java.util.Collections.singletonList("query")));
            JSONObject function = new JSONObject();
            function.put("name", "web_search");
            function.put("description", "联网搜索获取最新信息。");
            function.put("parameters", parameters);
            JSONObject tool = new JSONObject();
            tool.put("type", "function");
            tool.put("function", function);
            tools.add(tool);
        }
        if (config.isMemoryGraphEnabled()) {
            tools.addAll(MemoryTools.definitions());
        }
        return tools.isEmpty() ? null : tools;
    }

    private static List<JSONObject> prepare(List<JSONObject> messages, agent.HuHoBot plugin) {
        List<JSONObject> out = new ArrayList<>();
        String systemPrompt = DEFAULT_PROMPT;
        try {
            String custom = plugin.getAgentSystemPrompt();
            if (custom != null && !custom.trim().isEmpty()) systemPrompt = custom.trim();
        } catch (Throwable ignored) { }
        out.add(msg("system", systemPrompt));
        out.addAll(messages);
        return out;
    }

    private static String executeChatTool(agent.HuHoBot plugin, AgentConfig config,
                                          String name, JSONObject args, String groupOpenId) {
        switch (name) {
            case "web_search": {
                String query = args.getString("query");
                if (query == null || query.trim().isEmpty()) return "搜索关键词不能为空";
                SearchProvider.Config sc = new SearchProvider.Config(
                    config.searchProvider.trim().isEmpty() ? "none" : config.searchProvider,
                    config.searchApiUrl, config.searchApiKey, 5, config.searchFetchPages, config.searchJsCode);
                List<SearchProvider.Result> results = SearchProvider.search(sc, query);
                return SearchProvider.summarize(results);
            }
            case "memory_search": case "memory_read": case "memory_write": case "memory_link": {
                if (!config.isMemoryGraphEnabled()) return "记忆库未启用。";
                return MemoryTools.execute(plugin, config.memoryGraphBank, name, args).getAiText();
            }
            case GroupAuditTools.TOOL_AUDIT_REPORT:
            case GroupAuditTools.TOOL_GENERATE_DIGEST: {
                return GroupAuditTools.execute(plugin, groupOpenId, name, args);
            }
            case CreativeTools.TOOL_PLOT_FUNCTION:
            case CreativeTools.TOOL_GENERATE_SVG: {
                return CreativeTools.execute(plugin, groupOpenId, name, args);
            }
            case GroupContextTools.TOOL_CHAT_HISTORY:
            case GroupContextTools.TOOL_TRANSCRIBE_VOICE:
            case GroupContextTools.TOOL_VIEW_IMAGE: {
                return GroupContextTools.execute(plugin, groupOpenId, name, args);
            }
            case "speak_tts": {
                if (!TtsManager.anyModelAvailable()) return "语音合成未配置。";
                TtsManager.TtsResult r = TtsManager.speak(groupOpenId,
                    args.getString("mode") == null ? "" : args.getString("mode"),
                    args.getString("text") == null ? "" : args.getString("text"),
                    args.getString("voice"), args.getString("description"),
                    args.getString("voice_file"), args.getString("style"));
                return r.isOk() ? "语音已发送。" : r.message;
            }
            default:
                return "未知工具：" + name;
        }
    }

    private static void trimByCount(List<JSONObject> messages, int maxMessages) {
        List<JSONObject> trimmed = AgentContextManager.trimByCount(messages, maxMessages);
        messages.clear();
        messages.addAll(trimmed);
    }

    private static JSONObject msg(String role, String content) {
        JSONObject out = new JSONObject();
        out.put("role", role);
        out.put("content", content);
        return out;
    }

    private static JSONObject assistantMsg(String content, JSONArray toolCalls) {
        JSONObject out = new JSONObject();
        out.put("role", "assistant");
        out.put("content", content);
        out.put("tool_calls", toolCalls);
        return out;
    }

    private static JSONObject toolMsg(String toolCallId, String content) {
        JSONObject out = new JSONObject();
        out.put("role", "tool");
        out.put("tool_call_id", toolCallId);
        out.put("content", content);
        return out;
    }
}
