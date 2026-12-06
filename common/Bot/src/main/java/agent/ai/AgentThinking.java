package agent.ai;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 深度思考的请求侧适配（Java 手写版，原 Kotlin object 语义 1:1）。 */
public final class AgentThinking {
    private static final Set<String> OFF_LEVELS = new HashSet<>(Arrays.asList(
        "none", "off", "no", "false", "disabled", "disable", "0", "关闭", "关"));
    private static final List<String> NAMED_LEVELS = Arrays.asList(
        "none", "minimal", "low", "medium", "high", "xhigh", "max");
    private static final Pattern[] THINK_PATTERNS = {
        Pattern.compile("\\[思考\\](.*?)\\[/思考\\]", Pattern.DOTALL),
        Pattern.compile("<thinking>(.*?)</thinking>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL),
        Pattern.compile("<think>(.*?)</think>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL)
    };

    private AgentThinking() { }

    public static String applyRequest(JSONObject body, String level, String param) {
        String raw = level.trim();
        if (raw.isEmpty()) return null;
        String normalized = normalizeLevel(raw);
        boolean isOff = OFF_LEVELS.contains(normalized);
        Integer budget = null;
        try { budget = Integer.parseInt(normalized); } catch (NumberFormatException ignored) { }
        Boolean bool = null;
        switch (normalized) {
            case "true": case "on": case "yes": case "enabled": case "enable": case "开": bool = true; break;
            case "false": case "off": case "no": case "disabled": case "disable": case "关": bool = false; break;
        }
        String named = NAMED_LEVELS.contains(normalized) ? normalized
            : bool != null ? (bool ? "medium" : "none")
            : isOff ? "none" : null;
        String namedHint = String.join("/", NAMED_LEVELS);
        String namedMismatch = "思考程度 " + raw + " 无法用于参数 " + param + "（该参数只接受 " + namedHint + "），已忽略";
        String key = param.trim().toLowerCase().replace("-", "").replace("_", "");
        switch (key) {
            case "reasoningeffort": case "effort":
                if (named == null) return namedMismatch;
                body.put("reasoning_effort", named);
                return null;
            case "thinkinglevel":
                if (named == null) return namedMismatch;
                body.put("thinking_level", named);
                return null;
            case "reasoning.effort":
                if (named == null) return namedMismatch;
                JSONObject reasoning = new JSONObject();
                reasoning.put("effort", named);
                body.put("reasoning", reasoning);
                return null;
            case "thinking.type":
                if (budget != null) {
                    JSONObject thinking = new JSONObject();
                    thinking.put("type", "enabled");
                    thinking.put("budget_tokens", budget);
                    body.put("thinking", thinking);
                    return null;
                }
                if (named != null) {
                    JSONObject thinking = new JSONObject();
                    thinking.put("type", "none".equals(named) ? "disabled" : "enabled");
                    body.put("thinking", thinking);
                    return null;
                }
                return "思考程度 " + raw + " 无法用于参数 " + param + "，请填写档位或整数 token 预算，已忽略";
            case "thinkingbudget":
                if (budget != null) { body.put("thinking_budget", budget); return null; }
                if (isOff) { body.put("thinking_budget", 0); return null; }
                return "思考程度 " + raw + " 无法用于参数 " + param + "（该参数只接受整数 token 预算），已忽略";
            case "enablethinking":
                body.put("enable_thinking", isOff ? false : (bool != null ? bool : true));
                return null;
            default:
                return "未知的思考参数名 " + param + "，本次未附加思考参数";
        }
    }

    public static ThinkResult splitThinkBlocks(String content) {
        if (content == null || content.trim().isEmpty()) return new ThinkResult(null, content == null ? "" : content);
        List<String> blocks = new ArrayList<>();
        String visible = content;
        for (Pattern pattern : THINK_PATTERNS) {
            java.util.regex.Matcher m = pattern.matcher(visible);
            List<String> matches = new ArrayList<>();
            while (m.find()) {
                String g = m.group(1).trim();
                if (!g.isEmpty()) matches.add(g);
            }
            if (matches.isEmpty()) continue;
            blocks.addAll(matches);
            visible = m.replaceAll("").trim();
        }
        String think = String.join("\n\n", blocks);
        return new ThinkResult(think.isEmpty() ? null : think, visible.trim());
    }

    public static List<JSONObject> withGuide(List<JSONObject> messages, String guidePrompt) {
        if (guidePrompt.trim().isEmpty()) return messages;
        List<JSONObject> result = new ArrayList<>(messages.size() + 1);
        boolean injected = false;
        for (JSONObject message : messages) {
            if (!injected && "system".equals(message.getString("role"))) {
                JSONObject copy = JSON.parseObject(message.toJSONString());
                String origin = copy.getString("content") == null ? "" : copy.getString("content");
                copy.put("content", origin.replaceAll("\\s+$", "") + "\n\n" + guidePrompt.trim());
                result.add(copy);
                injected = true;
            } else {
                result.add(message);
            }
        }
        if (!injected) {
            JSONObject system = new JSONObject();
            system.put("role", "system");
            system.put("content", guidePrompt.trim());
            result.add(0, system);
        }
        return result;
    }

    private static String normalizeLevel(String level) {
        String text = level.trim().toLowerCase();
        switch (text) {
            case "开": case "开启": case "启用": return "true";
            case "关": case "关闭": case "禁用": return "false";
            default: return text;
        }
    }

    /** 思考块拆分结果。 */
    public static final class ThinkResult {
        public final String thinking;
        public final String visible;

        public ThinkResult(String thinking, String visible) {
            this.thinking = thinking;
            this.visible = visible;
        }

        public String component1() { return thinking; }
        public String component2() { return visible; }
    }
}
