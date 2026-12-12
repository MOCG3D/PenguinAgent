package agent.ai;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.net.HttpURLConnection;
import java.net.URL;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** 接口返回的 token 用量；接口不返回 usage 时为 null。 */
final class AgentTokenUsage {
    final int promptTokens;
    final int completionTokens;
    final int totalTokens;

    AgentTokenUsage(int promptTokens, int completionTokens, int totalTokens) {
        this.promptTokens = promptTokens;
        this.completionTokens = completionTokens;
        this.totalTokens = totalTokens;
    }
}

/** 调用 AI 接口失败。 */
class AgentApiException extends RuntimeException {
    AgentApiException(String message) { super(message); }
    AgentApiException(String message, Throwable cause) { super(message, cause); }
}

/**
 * 面向 OpenAI 兼容接口的 Chat Completions 客户端（Java 手写版，原 KT class 语义 1:1）。
 */
public final class AgentApiClient {
    private final AiEndpointChain endpoints;
    private final String thinkLevel;
    private final String thinkParam;
    private final Integer maxTokens;
    private final int timeoutSeconds;
    private final Map<String, String> extraHeaders;
    private final JSONObject requestParams;
    /** 协议路径："chat" → /chat/completions（默认）；"responses" → /responses（OpenAI Responses API）。 */
    private final String wireApi;

    /** 诊断用：最近一次成功请求使用的 endpoint 描述。 */
    public volatile String lastEndpoint = null;
    /** 最近一次调用里"思考参数没能生效"的提示。 */
    public volatile String thinkingWarning = null;
    /** 诊断用：最近一次响应的原始 content。 */
    public volatile String lastRawContent = null;

    /** OpenAI Chat Completions 兼容接口返回的一次对话结果。 */
    public static final class AgentChatResult {
        public final String content;
        public final String reasoning;
        public final JSONArray toolCalls;
        public final AgentTokenUsage usage;

        public AgentChatResult(String content, String reasoning, JSONArray toolCalls, AgentTokenUsage usage) {
            this.content = content;
            this.reasoning = reasoning;
            this.toolCalls = toolCalls;
            this.usage = usage;
        }
    }

    public AgentApiClient(String baseUrl, String apiKey, String model) {
        this(baseUrl, apiKey, model, "", "", null, 120, null, null, null);
    }

    public AgentApiClient(String baseUrl, String apiKey, String model, String thinkLevel, String thinkParam,
                          Integer maxTokens, int timeoutSeconds) {
        this(baseUrl, apiKey, model, thinkLevel, thinkParam, maxTokens, timeoutSeconds, null, null, null);
    }

    public AgentApiClient(String baseUrl, String apiKey, String model, String thinkLevel, String thinkParam,
                          Integer maxTokens, int timeoutSeconds, Map<String, String> extraHeaders,
                          AiEndpointChain chain, JSONObject requestParams) {
        this(baseUrl, apiKey, model, thinkLevel, thinkParam, maxTokens, timeoutSeconds, extraHeaders, chain, requestParams, "chat");
    }

    public AgentApiClient(String baseUrl, String apiKey, String model, String thinkLevel, String thinkParam,
                          Integer maxTokens, int timeoutSeconds, Map<String, String> extraHeaders,
                          AiEndpointChain chain, JSONObject requestParams, String wireApi) {
        this.thinkLevel = thinkLevel == null ? "" : thinkLevel;
        this.thinkParam = thinkParam == null ? "" : thinkParam;
        this.maxTokens = maxTokens;
        this.timeoutSeconds = timeoutSeconds;
        this.extraHeaders = extraHeaders == null ? Collections.emptyMap() : extraHeaders;
        this.requestParams = requestParams;
        this.wireApi = wireApi == null || wireApi.trim().isEmpty() ? "chat" : wireApi.trim();
        this.endpoints = chain != null ? chain : AiEndpointChain.single(baseUrl, apiKey, model);
    }

    /** 当前协议对应的 HTTP 路径：/chat/completions 或 /responses。 */
    public String wirePath() {
        return "responses".equalsIgnoreCase(wireApi) ? "/responses" : "/chat/completions";
    }

    /** 调用 chat/completions，返回模型正文、推理思考与工具调用。 */
    public AgentChatResult chat(List<JSONObject> messages, JSONArray tools) {
        thinkingWarning = null;
        List<kotlin.Triple<String, String, String>> attempts = endpoints.attempts();
        if (attempts.isEmpty()) {
            throw new AgentApiException("AI 接口配置不完整：缺少可用的接入点（base-url/api-key/model）");
        }
        AgentApiException lastError = null;
        for (int index = 0; index < attempts.size(); index++) {
            kotlin.Triple<String, String, String> attempt = attempts.get(index);
            JSONObject body = new JSONObject();
            body.put("model", attempt.getThird());
            body.put("messages", messages);
            if (tools != null) body.put("tools", tools);
            body.put("temperature", requestParams != null && requestParams.getDouble("temperature") != null
                ? requestParams.getDouble("temperature") : 0.3);
            if (requestParams != null) {
                if (requestParams.getDouble("top_p") != null) body.put("top_p", requestParams.getDouble("top_p"));
                if (requestParams.getDouble("frequency_penalty") != null) body.put("frequency_penalty", requestParams.getDouble("frequency_penalty"));
                if (requestParams.getDouble("presence_penalty") != null) body.put("presence_penalty", requestParams.getDouble("presence_penalty"));
                JSONObject custom = requestParams.getJSONObject("custom");
                if (custom != null) for (Map.Entry<String, Object> e : custom.entrySet()) body.put(e.getKey(), e.getValue());
            }
            if (maxTokens != null && maxTokens > 0) body.put("max_tokens", maxTokens);
            if (!thinkLevel.trim().isEmpty() && !thinkParam.trim().isEmpty()) {
                thinkingWarning = AgentThinking.applyRequest(body, thinkLevel, thinkParam);
            }
            try {
                AgentChatResult result = buildResult(attempt.getFirst(), attempt.getSecond(), body);
                lastEndpoint = attempt.getFirst() + " · " + attempt.getThird();
                return result;
            } catch (AgentApiException error) {
                lastError = error;
                if (index == attempts.size() - 1) throw error;
            }
        }
        throw lastError != null ? lastError : new AgentApiException("AI 接口调用失败：无可用尝试");
    }

    private AgentChatResult buildResult(String baseUrl, String apiKey, JSONObject body) {
        String responseText = post(baseUrl, apiKey, body.toJSONString());
        JSONObject response = JSON.parseObject(responseText);
        JSONArray choices = response.getJSONArray("choices");
        if (choices == null) {
            throw new AgentApiException("AI 接口响应缺少 choices 字段: "
                + responseText.substring(0, Math.min(500, responseText.length())));
        }
        JSONObject message = choices.isEmpty() ? null : choices.getJSONObject(0).getJSONObject("message");
        if (message == null) {
            throw new AgentApiException("AI 接口响应缺少 message 字段");
        }
        lastRawContent = message.getString("content");
        AgentThinking.ThinkResult think = AgentThinking.splitThinkBlocks(message.getString("content"));
        List<String> reasoningParts = new ArrayList<>();
        String reasoningContent = extractReasoning(message);
        if (reasoningContent != null && !reasoningContent.trim().isEmpty()) reasoningParts.add(reasoningContent);
        if (think.thinking != null && !think.thinking.trim().isEmpty()) reasoningParts.add(think.thinking);
        String reasoning = String.join("\n\n", reasoningParts).trim().isEmpty() ? null : String.join("\n\n", reasoningParts);

        return new AgentChatResult(
            think.visible.trim().isEmpty() ? null : think.visible,
            reasoning,
            message.getJSONArray("tool_calls"),
            extractUsage(response));
    }

    private AgentTokenUsage extractUsage(JSONObject response) {
        JSONObject usage = response.getJSONObject("usage");
        if (usage == null) return null;
        Integer prompt = usage.getInteger("prompt_tokens");
        if (prompt == null) return null;
        int completion = usage.getInteger("completion_tokens") != null ? usage.getInteger("completion_tokens") : 0;
        Integer total = usage.getInteger("total_tokens");
        return new AgentTokenUsage(prompt, completion, total != null ? total : prompt + completion);
    }

    private String extractReasoning(JSONObject message) {
        Object reasoningContent = message.get("reasoning_content");
        if (reasoningContent instanceof String && !((String) reasoningContent).trim().isEmpty()) {
            return (String) reasoningContent;
        }
        Object reasoning = message.get("reasoning");
        if (reasoning == null) return null;
        if (reasoning instanceof String) {
            String s = (String) reasoning;
            return !s.trim().isEmpty() ? s : null;
        }
        if (reasoning instanceof JSONArray) {
            StringBuilder sb = new StringBuilder();
            for (Object element : (JSONArray) reasoning) {
                if (sb.length() > 0) sb.append('\n');
                if (element instanceof JSONObject) {
                    String content = ((JSONObject) element).getString("content");
                    sb.append(content != null ? content : String.valueOf(element));
                } else {
                    sb.append(String.valueOf(element));
                }
            }
            return !sb.toString().trim().isEmpty() ? sb.toString() : null;
        }
        if (reasoning instanceof JSONObject) {
            String content = ((JSONObject) reasoning).getString("content");
            return content != null && !content.trim().isEmpty() ? content : ((JSONObject) reasoning).toJSONString();
        }
        return String.valueOf(reasoning);
    }

    private String post(String baseUrl, String apiKey, String json) {
        String url = baseUrl.replaceAll("/+$", "") + wirePath();
        int timeoutMillis = Math.min(Math.max(timeoutSeconds, 30), 600) * 1000;
        HttpURLConnection connection;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection(ProxySupport.currentProxy());
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(15_000);
            c.setReadTimeout(timeoutMillis);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Authorization", "Bearer " + apiKey);
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                try { c.setRequestProperty(e.getKey(), e.getValue()); } catch (Throwable ignored) { }
            }
            connection = c;
        } catch (Exception error) {
            throw new AgentApiException("无法连接 AI 接口 " + url + ": " + error.getMessage(), error);
        }
        try {
            connection.getOutputStream().write(json.getBytes(StandardCharsets.UTF_8));
            int code = connection.getResponseCode();
            String errorBody = connection.getErrorStream() != null ? readStream(connection.getErrorStream()) : "";
            if (code < 200 || code > 299) {
                throw new AgentApiException("AI 接口返回 HTTP " + code + ": "
                    + errorBody.substring(0, Math.min(500, errorBody.length())));
            }
            return readStream(connection.getInputStream());
        } catch (AgentApiException e) {
            throw e;
        } catch (Exception error) {
            throw new AgentApiException("请求 AI 接口失败: " + error.getMessage(), error);
        } finally {
            try { connection.disconnect(); } catch (Exception ignored) { }
        }
    }

    private static String readStream(java.io.InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
