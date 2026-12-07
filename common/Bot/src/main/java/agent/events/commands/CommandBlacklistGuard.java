package agent.events.commands;

import agent.provider.ConfigProvider;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 命令黑名单匹配：与服务器相同的规范化规则（去斜杠、去命名空间、取第一个词、小写），
 * 防止加前缀绕过；同时检查 execute...run 包装命令与服务器解析出的别名主名。
 */
public final class CommandBlacklistGuard {
    private static final int MAX_DEPTH = 4;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private CommandBlacklistGuard() { }

    /** 把一条命令规范化成命令名：去斜杠、去命名空间、取第一个词、转小写。 */
    public static String normalize(String command) {
        if (command == null) return "";
        String token = command.trim();
        String[] parts = WHITESPACE.split(token, 2);
        String first = parts.length > 0 ? parts[0] : "";
        while (first.startsWith("/")) first = first.substring(1);
        first = first.toLowerCase();
        if (first.isEmpty()) return "";
        int colon = first.lastIndexOf(':');
        return colon >= 0 && colon < first.length() - 1 ? first.substring(colon + 1) : first;
    }

    /** 命令是否命中黑名单。 */
    public static boolean isBlocked(ConfigProvider plugin, String command) {
        java.util.List<String> blacklist = plugin.getCommandBlacklist();
        if (blacklist == null || blacklist.isEmpty()) return false;
        Set<String> entries = new LinkedHashSet<>();
        for (String blocked : blacklist) {
            String normalized = normalize(blocked);
            if (!normalized.isEmpty()) entries.add(normalized);
        }
        if (entries.isEmpty()) return false;
        Set<String> candidates = collectCandidates(plugin, command, 0);
        for (String entry : entries) {
            if (candidates.contains(entry)) return true;
        }
        return false;
    }

    /** 收集一条命令里所有可能的命令名（含别名主名与 execute run 后面的真实命令）。 */
    private static Set<String> collectCandidates(ConfigProvider plugin, String command, int depth) {
        Set<String> candidates = new LinkedHashSet<>();
        String name = normalize(command);
        if (name.isEmpty()) return candidates;
        candidates.add(name);
        try {
            String resolved = plugin.resolveCommandName(name);
            if (resolved != null && !resolved.isEmpty()) {
                String normalized = normalize(resolved);
                if (!normalized.isEmpty()) candidates.add(normalized);
            }
        } catch (Throwable ignored) { }
        if (depth >= MAX_DEPTH) return candidates;

        String trimmed = command == null ? "" : command.trim();
        while (trimmed.startsWith("/")) trimmed = trimmed.substring(1);
        if ("execute".equals(name)) {
            int runIndex = indexOfIgnoreCase(trimmed, " run ");
            if (runIndex >= 0) {
                candidates.addAll(collectCandidates(plugin, trimmed.substring(runIndex + 5), depth + 1));
            }
        }
        return candidates;
    }

    private static int indexOfIgnoreCase(String text, String pattern) {
        int limit = text.length() - pattern.length();
        for (int i = 0; i <= limit; i++) {
            if (text.regionMatches(true, i, pattern, 0, pattern.length())) return i;
        }
        return -1;
    }
}
