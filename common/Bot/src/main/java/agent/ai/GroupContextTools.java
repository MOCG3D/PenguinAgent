package agent.ai;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

/**
 * 群上下文工具组：让聊天 AI / Agent 能回看群聊历史、转写语音、查看图片。
 *
 * - get_chat_history：翻看群聊记录（含消息里的 [语音 url=…]/[图片 url=…] 标记）
 * - transcribe_voice：对某条语音 URL 识别成文本（media.asr 配置通路；QQ 自带转写已在记录里）
 * - view_image：对某条图片 URL 识别（模型支持原生视觉时直接看，否则 OCR）
 *
 * 全部只读，聊天 AI 与 Agent 共用。
 */
public final class GroupContextTools {
    public static final String TOOL_CHAT_HISTORY = "get_chat_history";
    public static final String TOOL_TRANSCRIBE_VOICE = "transcribe_voice";
    public static final String TOOL_VIEW_IMAGE = "view_image";

    public static final java.util.Set<String> NAMES = new java.util.LinkedHashSet<>(java.util.Arrays.asList(
        TOOL_CHAT_HISTORY, TOOL_TRANSCRIBE_VOICE, TOOL_VIEW_IMAGE));

    private GroupContextTools() { }

    private static JSONObject tool(String name, String description, String[] paramNames, String[] paramDescs, boolean requiredFirst) {
        JSONObject props = new JSONObject();
        for (int i = 0; i < paramNames.length; i++) {
            JSONObject p = new JSONObject();
            p.put("type", "string");
            p.put("description", paramDescs[i]);
            props.put(paramNames[i], p);
        }
        JSONObject parameters = new JSONObject();
        parameters.put("type", "object");
        parameters.put("properties", props);
        if (requiredFirst && paramNames.length > 0) {
            parameters.put("required", new JSONArray(java.util.Collections.singletonList(paramNames[0])));
        }
        JSONObject function = new JSONObject();
        function.put("name", name);
        function.put("description", description);
        function.put("parameters", parameters);
        JSONObject out = new JSONObject();
        out.put("type", "function");
        out.put("function", function);
        return out;
    }

    public static JSONArray definitions() {
        JSONArray out = new JSONArray();
        out.add(tool(TOOL_CHAT_HISTORY,
            "查看本群最近的聊天记录（含发言者、时间、语音/图片标记）。可选 keyword 精确搜索历史。",
            new String[]{"keyword", "limit"},
            new String[]{"可选，搜索关键词（按发言者名或内容过滤）", "可选，返回条数（默认 20，最大 50）"},
            false));
        out.add(tool(TOOL_TRANSCRIBE_VOICE,
            "把一条语音消息转成文字。传入聊天记录里 [语音 url=…] 的 url。QQ 自带转写会直接给结果；魔音/变声等无转写的语音走配置的 ASR。",
            new String[]{"url"},
            new String[]{"语音消息的 URL（从 get_chat_history 的 [语音 url=…] 里取）"},
            true));
        out.add(tool(TOOL_VIEW_IMAGE,
            "查看一张图片的内容并描述。传入聊天记录里 [图片 url=…] 的 url。模型支持原生视觉时直接看图，否则走 OCR。",
            new String[]{"url", "question"},
            new String[]{"图片消息的 URL（从 get_chat_history 的 [图片 url=…] 里取）", "可选，想针对图片了解的问题"},
            true));
        return out;
    }

    /** 执行工具，返回给模型的文本结果。groupOpenId 用于定位聊天记录。 */
    public static String execute(agent.HuHoBot plugin, String groupOpenId, String name, JSONObject args) {
        switch (name) {
            case TOOL_CHAT_HISTORY: {
                String keyword = args != null ? args.getString("keyword") : null;
                int limit = 20;
                try {
                    String l = args != null ? args.getString("limit") : null;
                    if (l != null && !l.trim().isEmpty()) limit = Integer.parseInt(l.trim());
                } catch (Throwable ignored) { }
                java.util.List<agent.chatlog.GroupChatLog.Entry> entries =
                    (keyword != null && !keyword.trim().isEmpty())
                        ? agent.chatlog.GroupChatLog.search(groupOpenId, keyword.trim(), limit)
                        : agent.chatlog.GroupChatLog.recent(groupOpenId, limit);
                if (entries.isEmpty()) {
                    return keyword != null && !keyword.trim().isEmpty()
                        ? "没有找到匹配「" + keyword + "」的聊天记录。"
                        : "本群暂无聊天记录。";
                }
                StringBuilder sb = new StringBuilder("本群最近聊天记录（新→旧）：\n");
                java.time.format.DateTimeFormatter fmt =
                    java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm");
                for (agent.chatlog.GroupChatLog.Entry e : entries) {
                    String time = fmt.format(java.time.Instant.ofEpochMilli(e.at)
                        .atZone(java.time.ZoneId.systemDefault()).toLocalDateTime());
                    sb.append("[").append(time).append("] ").append(e.name).append(": ").append(e.text).append('\n');
                }
                sb.append("提示：[语音 url=…] 可用 transcribe_voice 识别；[图片 url=…] 可用 view_image 查看。");
                return sb.toString();
            }
            case TOOL_TRANSCRIBE_VOICE: {
                String url = args != null ? args.getString("url") : null;
                if (url == null || url.trim().isEmpty()) return "缺少 url 参数（从聊天记录的 [语音 url=…] 取）";
                // 1) 聊天记录里已带 QQ 转写的语音：直接返回转写，不再耗 ASR 额度
                for (agent.chatlog.GroupChatLog.Entry e : agent.chatlog.GroupChatLog.recent(groupOpenId, 50)) {
                    if (e.text == null || !e.text.contains(url)) continue;
                    java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("转写:([^\\]]+)\\]").matcher(e.text);
                    if (m.find() && !m.group(1).trim().isEmpty()) {
                        return "语音转写结果（QQ 自带转写）：" + m.group(1).trim();
                    }
                }
                // 2) 走配置的 ASR；配置缺失与识别失败分开报
                agent.provider.ConfigProvider p = agent.provider.BotShared.getPluginOrNull();
                agent.ai.MediaPipeline.Config cfg = p != null
                    ? agent.ai.MediaPipeline.fromProvider(p)
                    : new agent.ai.MediaPipeline.Config();
                if (!cfg.getAsrReady()) {
                    return "ASR 未配置：请在 ai.yml media.asr 填 base-url/api-key/model（当前该语音无 QQ 自带转写，必须走 ASR）。";
                }
                String text = agent.ai.MediaPipeline.transcribe(cfg, url.trim());
                if (text == null || text.trim().isEmpty()) {
                    return "语音识别失败：ASR 已配置但该 URL 识别为空（可能 URL 过期或音频格式不支持）。";
                }
                return "语音转写结果：" + text.trim();
            }
            case TOOL_VIEW_IMAGE: {
                String url = args != null ? args.getString("url") : null;
                if (url == null || url.trim().isEmpty()) return "缺少 url 参数（从聊天记录的 [图片 url=…] 取）";
                String question = args != null ? args.getString("question") : null;
                agent.provider.ConfigProvider p = agent.provider.BotShared.getPluginOrNull();
                agent.ai.MediaPipeline.Config cfg = p != null
                    ? agent.ai.MediaPipeline.fromProvider(p)
                    : new agent.ai.MediaPipeline.Config();
                // 优先带问题的视觉识别（原生视觉模型），失败回退 OCR
                String prompt = (question != null && !question.trim().isEmpty())
                    ? "请用中文回答关于这张图片的问题：" + question.trim()
                    : "请用中文描述这张图片的内容。";
                String text = agent.ai.MediaPipeline.ocr(cfg, url.trim(), prompt);
                if (text == null || text.trim().isEmpty()) {
                    text = agent.ai.MediaPipeline.ocr(cfg, url.trim());
                }
                if (text == null || text.trim().isEmpty()) {
                    if (!cfg.getOcrReady()) {
                        return "视觉识别未配置：请在 ai.yml media.ocr 填 base-url/api-key/model（如 GLM-4V-Flash）。";
                    }
                    return "图片识别失败：视觉模型已配置但该 URL 识别为空（可能 URL 过期、图片格式不支持或下载失败）。";
                }
                return "图片识别结果：" + text.trim();
            }
            default:
                return "未知工具：" + name;
        }
    }
}
