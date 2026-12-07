package agent.ai;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.ArrayList;
import java.util.List;

/** AI 审批器（Java 手写版，原 Kotlin object 语义 1:1）。 */
public final class AiApprover {
    public static final String TOOL_APPROVE = "approve_request";
    public static final String TOOL_REJECT = "reject_request";
    private static final int MAX_STEPS = 6;

    private AiApprover() { }

    /** 审批结果（原 KT data class）。 */
    public static final class Verdict {
        public final boolean approved;
        public final String reason;
        public final String reviewerSaid;

        public Verdict(boolean approved, String reason, String reviewerSaid) {
            this.approved = approved;
            this.reason = reason;
            this.reviewerSaid = reviewerSaid;
        }
    }

    /** 审批一轮。失败按"未批准"处理。 */
    public static Verdict review(AgentConfig config, String userTask, String contextSummary,
                                 String pendingAction, boolean searchEnabled) {
        AgentApiClient client;
        if (config.getEffectiveThink()) {
            client = new AgentApiClient(config.baseUrl, config.apiKey, config.model,
                config.thinkLevel, config.thinkParam, config.maxTokens, config.timeoutSeconds);
        } else {
            client = new AgentApiClient(config.baseUrl, config.apiKey, config.model,
                "", "", config.maxTokens, config.timeoutSeconds);
        }

        JSONArray tools = new JSONArray();
        tools.add(tool(TOOL_APPROVE, "批准待执行的操作。批准前请确认它与用户任务一致且不危险。", null));
        JSONObject rejectParams = new JSONObject();
        JSONObject reasonProp = new JSONObject();
        reasonProp.put("type", "string");
        reasonProp.put("description", "拒绝理由，必填");
        JSONObject rejectProps = new JSONObject();
        rejectProps.put("reason", reasonProp);
        rejectParams.put("type", "object");
        rejectParams.put("properties", rejectProps);
        rejectParams.put("required", new JSONArray(java.util.Collections.singletonList("reason")));
        tools.add(tool(TOOL_REJECT, "拒绝待执行的操作。必须在 reason 中给出拒绝理由。", rejectParams));
        if (searchEnabled) {
            JSONObject searchParams = new JSONObject();
            JSONObject queryProp = new JSONObject();
            queryProp.put("type", "string");
            queryProp.put("description", "搜索关键词");
            JSONObject searchProps = new JSONObject();
            searchProps.put("query", queryProp);
            searchParams.put("type", "object");
            searchParams.put("properties", searchProps);
            searchParams.put("required", new JSONArray(java.util.Collections.singletonList("query")));
            tools.add(tool("web_search", "联网搜索以核实该操作是否安全、是否符合用户意愿。", searchParams));
        }

        List<JSONObject> messages = new ArrayList<>();
        messages.add(msg("system",
            "你是一个独立的安全审查员，负责审批 Minecraft 服务器管理 AI 拟执行的操作。\n"
            + "判定准则：\n"
            + "1. 操作必须与用户原始任务直接相关；\n"
            + "2. 破坏性/不可逆操作应拒绝或要求人工确认；\n"
            + "3. 命令黑名单由系统另行强制，你关注的是语义层面的安全与意愿一致性；\n"
            + "4. 你必须以调用 " + TOOL_APPROVE + " 或 " + TOOL_REJECT + " 结束，不要只输出文本。\n"
            + "搜索结果仅供参考。"));
        messages.add(msg("user",
            "【用户的原始任务】\n" + truncate(userTask, 2000) + "\n\n"
            + "【工作 Agent 的上下文摘要】\n" + orBlank(contextSummary, 2500) + "\n\n"
            + "【拟执行的操作】\n" + pendingAction + "\n\n"
            + "请审查上述操作并给出结论。"));

        for (int step = 0; step < MAX_STEPS; step++) {
            AgentApiClient.AgentChatResult result;
            try {
                result = client.chat(messages, tools);
            } catch (Throwable error) {
                return new Verdict(false, "审批器自身故障，按未批准处理", "");
            }
            JSONArray calls = result.toolCalls;
            if (calls == null || calls.isEmpty()) {
                String reason = result.content != null
                    ? result.content.substring(0, Math.min(300, result.content.length())) : "审批模型未给出结论";
                return new Verdict(false, reason, result.content != null ? result.content : "");
            }
            for (int i = 0; i < calls.size(); i++) {
                JSONObject call = calls.getJSONObject(i);
                if (call == null) continue;
                JSONObject function = call.getJSONObject("function");
                if (function == null) continue;
                String name = function.getString("name");
                if (name == null) continue;
                String argsText = function.getString("arguments");
                if (argsText == null) argsText = "{}";
                if (TOOL_APPROVE.equals(name)) return new Verdict(true, "", argsText);
                if (TOOL_REJECT.equals(name)) {
                    JSONObject args = parseSafe(argsText);
                    String reason = args.getString("reason");
                    return new Verdict(false, reason != null ? reason : "未说明理由", argsText);
                }
                if ("web_search".equals(name)) {
                    JSONObject args = parseSafe(argsText);
                    String query = args.getString("query") == null ? "" : args.getString("query");
                    List<SearchProvider.Result> results = SearchProvider.search(currentSearchConfig(config), query);
                    messages.add(msg("assistant", result.content, calls));
                    messages.add(msg("tool", call.getString("id") != null ? call.getString("id") : "call_" + i,
                        SearchProvider.summarize(results)));
                } else {
                    messages.add(msg("assistant", result.content, calls));
                    messages.add(msg("tool", call.getString("id") != null ? call.getString("id") : "call_" + i,
                        "未知工具：" + name));
                }
            }
        }
        return new Verdict(false, "审批超过步数上限，按未批准处理", "");
    }

    private static SearchProvider.Config currentSearchConfig(AgentConfig config) {
        return new SearchProvider.Config(
            config.searchProvider.trim().isEmpty() ? "none" : config.searchProvider,
            config.searchApiUrl, config.searchApiKey, 5, config.searchFetchPages, config.searchJsCode);
    }

    private static JSONObject tool(String name, String description, JSONObject parameters) {
        JSONObject function = new JSONObject();
        function.put("name", name);
        function.put("description", description);
        function.put("parameters", parameters != null ? parameters : new JSONObject());
        JSONObject out = new JSONObject();
        out.put("type", "function");
        out.put("function", function);
        return out;
    }

    private static JSONObject msg(String role, String content) {
        JSONObject out = new JSONObject();
        out.put("role", role);
        out.put("content", content);
        return out;
    }

    private static JSONObject msg(String role, String content, JSONArray toolCalls) {
        JSONObject out = new JSONObject();
        out.put("role", role);
        out.put("content", content);
        out.put("tool_calls", toolCalls);
        return out;
    }

    private static JSONObject msg(String role, String toolCallId, String content) {
        JSONObject out = new JSONObject();
        out.put("role", role);
        out.put("tool_call_id", toolCallId);
        out.put("content", content);
        return out;
    }

    private static JSONObject parseSafe(String text) {
        try {
            JSONObject obj = JSON.parseObject(text);
            return obj != null ? obj : new JSONObject();
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    private static String truncate(String s, int max) {
        return s.length() > max ? s.substring(0, max) : s;
    }

    private static String orBlank(String s, int max) {
        String t = s == null ? "" : s;
        if (t.trim().isEmpty()) return "（无）";
        return t.length() > max ? t.substring(0, max) : t;
    }
}
