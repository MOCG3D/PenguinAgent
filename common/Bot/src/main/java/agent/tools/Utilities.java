package agent.tools;

import java.util.List;
/** 原 KT 顶层函数（UtilitiesKt → Utilities 类）。 */
public final class Utilities {
    private Utilities() { }
    public static String getPackID() { return ToolsImpl.getPackID(); }
    public static String stripAnsiEscape(String text) { return ToolsImpl.stripAnsiEscape(text); }
    public static String filterTextByRegex(String text, List<String> patterns) {
        return ToolsImpl.filterTextByRegex(text, patterns, false);
    }
    public static String filterTextByRegex(String text, List<String> patterns, boolean removeAnsiEscape) {
        return ToolsImpl.filterTextByRegex(text, patterns, removeAnsiEscape);
    }
    public static boolean containsRegexMatch(String text, List<String> patterns) {
        return ToolsImpl.containsRegexMatch(text, patterns, false);
    }
    public static boolean containsRegexMatch(String text, List<String> patterns, boolean removeAnsiEscape) {
        return ToolsImpl.containsRegexMatch(text, patterns, removeAnsiEscape);
    }
}
