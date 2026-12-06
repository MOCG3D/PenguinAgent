package agent.ai;

import agent.HuHoBot;
import java.util.ArrayList;
import java.util.List;

/**
 * AI 内容守卫：双向违禁词过滤。
 *
 * - 入站（用户 → AI）：把违禁词替换成 *原词* 后再传给模型，模型能理解语境、
 *   也明确知道这些词已被平台屏蔽，不会在回答里复述。
 * - 出站（AI → 群）：模型返回的正文再做一次同样的检查，命中同样替换成 *原词*
 *   后才发送到 QQ 群。工具调用参数、代码块等追求准确的内容不做替换。
 *
 * 只用本地词表（含内置基础词），不触发 AI 复审，避免每条消息两次模型调用。
 */
public final class AiContentGuard {
    private AiContentGuard() { }

    private static List<String> words(HuHoBot plugin) {
        try {
            return plugin.getSensitiveWords();
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    private static boolean allowNone(HuHoBot plugin) {
        try {
            return plugin.isModerationAllowNone();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 入站掩蔽：返回 *词* 化后的文本。 */
    public static String maskInbound(HuHoBot plugin, String text) {
        if (text.trim().isEmpty()) return text;
        try {
            return agent.events.commands.SensitiveFilter.INSTANCE.maskForAi(text, words(plugin), allowNone(plugin)).getFirst();
        } catch (Throwable t) {
            return text;
        }
    }

    /** 出站过滤结果（原 Kotlin Pair）。 */
    public static final class FilterResult {
        public final String text;
        public final List<String> hits;

        public FilterResult(String text, List<String> hits) {
            this.text = text;
            this.hits = hits;
        }

        /** Kotlin 解构支持。 */
        public String component1() { return text; }

        /** Kotlin 解构支持。 */
        public List<String> component2() { return hits; }
    }

    /**
     * 出站过滤：正文违禁词替换成 *原词*；``` 代码块内不做替换（保持命令/代码准确）。
     */
    public static FilterResult filterOutbound(HuHoBot plugin, String text) {
        if (text.trim().isEmpty()) return new FilterResult(text, new ArrayList<>());
        try {
            List<String> hits = agent.events.commands.SensitiveFilter.INSTANCE.findMatches(text, words(plugin), allowNone(plugin));
            if (hits.isEmpty()) return new FilterResult(text, new ArrayList<>());
            return new FilterResult(maskOutsideCodeBlocks(text, hits), hits);
        } catch (Throwable t) {
            return new FilterResult(text, new ArrayList<>());
        }
    }

    /** 只过滤代码块之外的文本。 */
    private static String maskOutsideCodeBlocks(String text, List<String> hits) {
        String[] parts = text.split("(?s)(```.*?```)");
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part.startsWith("```")) out.append(part);
            else out.append(agent.events.commands.SensitiveFilter.INSTANCE.maskWrapped(part, hits));
        }
        return out.toString();
    }
}
