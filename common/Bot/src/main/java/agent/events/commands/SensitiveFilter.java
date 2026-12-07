package agent.events.commands;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 本地一审 + 可选 AI 二审的内容安全过滤（Java 手写版，原 KT object 语义 1:1）。 */
public final class SensitiveFilter {
    private static final List<String> DEFAULTS = listOf("傻逼", "操你", "色情", "反动", "赌博");
    private static final int MAX_REVIEW_CHARS = 2048;

    private SensitiveFilter() { }

    /** 审核方向（QQ→游戏 / 游戏→QQ）。 */
    public enum AuditDirection { QQ_TO_GAME, GAME_TO_QQ }

    /** 审核结果（原 KT data class）。 */
    public static final class SensitiveAuditResult {
        public final String original;
        public final String sanitized;
        public final List<String> matchedWords;
        public final boolean blocked;
        public final boolean aiBlocked;
        public final String aiReason;

        public SensitiveAuditResult(String original, String sanitized, List<String> matchedWords,
                                    boolean blocked, boolean aiBlocked, String aiReason) {
            this.original = original;
            this.sanitized = sanitized;
            this.matchedWords = matchedWords == null ? new ArrayList<>() : matchedWords;
            this.blocked = blocked;
            this.aiBlocked = aiBlocked;
            this.aiReason = aiReason == null ? "" : aiReason;
        }

        public SensitiveAuditResult(String original, String sanitized, List<String> matchedWords, boolean blocked) {
            this(original, sanitized, matchedWords, blocked, false, "");
        }

        public String getOriginal() { return original; }
        public String getSanitized() { return sanitized; }
        public List<String> getMatchedWords() { return matchedWords; }
        public boolean isBlocked() { return blocked; }
        public boolean getAiBlocked() { return aiBlocked; }
        public String getAiReason() { return aiReason; }
    }

    private static final class AiVerdict {
        final boolean blocked;
        final String reason;

        AiVerdict(boolean blocked, String reason) {
            this.blocked = blocked;
            this.reason = reason == null ? "" : reason;
        }
    }

    public static List<String> builtInWords() { return new ArrayList<>(DEFAULTS); }

    public static List<String> effectiveWords(List<String> words, boolean allowNone) {
        Set<String> custom = new LinkedHashSet<>();
        if (words != null) {
            for (String word : words) {
                String trimmed = word == null ? "" : word.trim();
                if (trimmed.length() >= 2) custom.add(trimmed);
            }
        }
        if (allowNone) return new ArrayList<>(custom);
        Set<String> all = new LinkedHashSet<>(DEFAULTS);
        all.addAll(custom);
        return new ArrayList<>(all);
    }

    public static List<String> effectiveWords(List<String> words) { return effectiveWords(words, false); }

    public static SensitiveAuditResult inspect(String value, List<String> words, boolean allowNone,
                                               String baseUrl, String apiKey, String model, boolean aiReview) {
        if (value == null || value.trim().isEmpty()) {
            return new SensitiveAuditResult(value, value, new ArrayList<>(), false);
        }
        List<String> active = effectiveWords(words, allowNone);
        List<String> matches = new ArrayList<>();
        for (String word : active) {
            if (containsCanonical(value, word)) matches.add(word);
        }
        boolean locallyBlocked = !matches.isEmpty();
        AiVerdict ai;
        if (!locallyBlocked && aiReview && baseUrl != null && !baseUrl.trim().isEmpty()
            && apiKey != null && !apiKey.trim().isEmpty()) {
            ai = reviewWithAi(value, baseUrl, apiKey, model);
        } else {
            ai = new AiVerdict(false, "");
        }
        boolean blocked = locallyBlocked || ai.blocked;
        String sanitized;
        if (locallyBlocked) sanitized = maskLiteralMatches(value, matches);
        else if (ai.blocked) sanitized = "【内容已拦截】";
        else sanitized = value;
        return new SensitiveAuditResult(value, sanitized, matches, blocked, ai.blocked, ai.reason);
    }

    public static SensitiveAuditResult inspect(String value, List<String> words, boolean allowNone) {
        return inspect(value, words, allowNone, null, null, null, false);
    }

    public static SensitiveAuditResult inspect(String value) {
        return inspect(value, new ArrayList<>(), false, null, null, null, false);
    }

    /** 公开匹配接口：返回文本中命中的词表。 */
    public static List<String> findMatches(String value, List<String> words, boolean allowNone) {
        if (value == null || value.trim().isEmpty()) return new ArrayList<>();
        List<String> hits = new ArrayList<>();
        for (String word : effectiveWords(words, allowNone)) {
            if (containsCanonical(value, word)) hits.add(word);
        }
        return hits;
    }

    /** 星号包裹掩蔽：违禁词替换为 *原词*（供 AI 上下文使用）。 */
    public static String maskWrapped(String value, List<String> matches) {
        String result = value;
        List<String> sorted = new ArrayList<>(matches);
        sorted.sort((a, b) -> Integer.compare(b.length(), a.length()));
        for (String word : sorted) {
            if (word == null || word.trim().isEmpty()) continue;
            result = replaceIgnoreCase(result, word, "*" + word + "*");
        }
        return result;
    }

    /** 便捷入口：直接返回掩蔽后的文本（*词* 格式）与命中词。 */
    public static kotlin.Pair<String, List<String>> maskForAi(String value, List<String> words, boolean allowNone) {
        List<String> hits = findMatches(value, words, allowNone);
        if (hits.isEmpty()) return new kotlin.Pair<>(value, new ArrayList<>());
        return new kotlin.Pair<>(maskWrapped(value, hits), hits);
    }

    /** Compatibility API used by existing formatting paths. */
    public static String filter(String value, String baseUrl, String apiKey, String model,
                                List<String> words, boolean allowNone, boolean aiReview) {
        return inspect(value, words, allowNone, baseUrl, apiKey, model, aiReview).sanitized;
    }

    public static String filter(String value) {
        return inspect(value, new ArrayList<>(), false, null, null, null, false).sanitized;
    }

    private static AiVerdict reviewWithAi(String value, String baseUrl, String apiKey, String model) {
        if (value.length() > MAX_REVIEW_CHARS) return new AiVerdict(false, "");
        HttpURLConnection connection = null;
        try {
            String base = baseUrl.trim();
            while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            connection = (HttpURLConnection) new URL(base + "/chat/completions").openConnection();
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setConnectTimeout(2500);
            connection.setReadTimeout(4000);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Authorization", "Bearer " + apiKey);
            JSONArray messages = new JSONArray();
            JSONObject systemMsg = new JSONObject();
            systemMsg.put("role", "system");
            systemMsg.put("content", "只做内容安全二审。必须只输出JSON：{\"violation\":true或false,\"reason\":\"简短原因\"}。不要复述原文。");
            messages.add(systemMsg);
            JSONObject userMsg = new JSONObject();
            userMsg.put("role", "user");
            userMsg.put("content", value);
            messages.add(userMsg);
            JSONObject body = new JSONObject();
            body.put("model", model != null && !model.trim().isEmpty() ? model : "gpt-4o-mini");
            body.put("temperature", 0.0);
            body.put("max_tokens", 80);
            body.put("messages", messages);
            OutputStream out = connection.getOutputStream();
            out.write(body.toJSONString().getBytes(StandardCharsets.UTF_8));
            out.close();
            int code = connection.getResponseCode();
            InputStream stream = code >= 200 && code <= 299 ? connection.getInputStream() : connection.getErrorStream();
            String response = "";
            if (stream != null) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int n;
                while ((n = stream.read(b)) > 0) buf.write(b, 0, n);
                stream.close();
                response = new String(buf.toByteArray(), StandardCharsets.UTF_8);
            }
            connection.disconnect();
            String content = "";
            JSONObject root = JSON.parseObject(response);
            if (root != null) {
                JSONArray choices = root.getJSONArray("choices");
                if (choices != null && !choices.isEmpty()) {
                    JSONObject message = choices.getJSONObject(0).getJSONObject("message");
                    if (message != null && message.getString("content") != null) {
                        content = message.getString("content").trim();
                    }
                }
            }
            int start = content.indexOf('{');
            int end = content.lastIndexOf('}');
            String jsonText = (start >= 0 && end > start) ? content.substring(start, end + 1) : "";
            JSONObject verdict = jsonText.isEmpty() ? null : JSON.parseObject(jsonText);
            if (verdict != null && verdict.getBooleanValue("violation")) {
                String reason = verdict.getString("reason");
                return new AiVerdict(true, reason == null ? "" : (reason.length() > 120 ? reason.substring(0, 120) : reason));
            }
            return new AiVerdict(false, "");
        } catch (Exception e) {
            return new AiVerdict(false, "");
        } finally {
            if (connection != null) try { connection.disconnect(); } catch (Exception ignored) { }
        }
    }

    private static boolean containsCanonical(String value, String word) {
        String haystack = canonical(value);
        String needle = canonical(word);
        return needle.length() >= 2 && haystack.contains(needle);
    }

    private static String canonical(String value) {
        String normalized = Normalizer.normalize(value == null ? "" : value, Normalizer.Form.NFKC)
            .toLowerCase();
        StringBuilder sb = new StringBuilder(normalized.length());
        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            if (Character.isWhitespace(ch)) continue;
            if (ch == '\u200B' || ch == '\u200C' || ch == '\u200D' || ch == '\uFEFF') continue;
            int type = Character.getType(ch);
            if (type == Character.CONNECTOR_PUNCTUATION || type == Character.DASH_PUNCTUATION
                || type == Character.START_PUNCTUATION || type == Character.END_PUNCTUATION
                || type == Character.INITIAL_QUOTE_PUNCTUATION || type == Character.FINAL_QUOTE_PUNCTUATION
                || type == Character.OTHER_PUNCTUATION) continue;
            sb.append(ch);
        }
        return sb.toString();
    }

    private static String maskLiteralMatches(String value, List<String> matches) {
        String result = value;
        List<String> sorted = new ArrayList<>(matches);
        sorted.sort((a, b) -> Integer.compare(b.length(), a.length()));
        for (String word : sorted) {
            if (word == null || word.trim().isEmpty()) continue;
            StringBuilder stars = new StringBuilder();
            for (int i = 0; i < word.length(); i++) stars.append('*');
            result = replaceIgnoreCase(result, word, stars.toString());
        }
        // 分隔符绕过时不能把原文漏出去
        if (result.equals(value) && !matches.isEmpty()) return "【内容已拦截】";
        return result;
    }

    private static String replaceIgnoreCase(String text, String target, String replacement) {
        if (text == null || target.isEmpty()) return text;
        StringBuilder sb = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            if (text.regionMatches(true, i, target, 0, target.length())) {
                sb.append(replacement);
                i += target.length();
            } else {
                sb.append(text.charAt(i));
                i++;
            }
        }
        return sb.toString();
    }

    private static List<String> listOf(String... items) {
        List<String> out = new ArrayList<>();
        for (String item : items) out.add(item);
        return out;
    }
}
