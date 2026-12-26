package agent.state;

import agent.provider.BotShared;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 命令映射与切换。
 *
 * - 映射（map）：原名 → 新名，**原名与新名都能用**；
 * - 切换（rename）：原名 → 新名，**只有新名能用，原名彻底停用**。
 *
 * 两者都支持多条；配置文件中命令名一律不带斜杠。
 * 面板显示映射/切换后的名字；被切换掉的原名不再出现在面板。
 */
public final class CommandMappingStore {
    private static volatile Map<String, String> aliasMap = new LinkedHashMap<>();
    private static volatile Map<String, String> renameMap = new LinkedHashMap<>();

    private CommandMappingStore() { }

    /** 从配置刷新缓存（插件启用/重载时调用一次）。 */
    public static void refresh() {
        agent.HuHoBot plugin = BotShared.getPluginOrNull();
        if (plugin == null) return;
        Map<String, String> alias = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : plugin.getCommandAliasMap().entrySet()) {
            String k = e.getKey().trim();
            String v = e.getValue().trim();
            if (!k.isEmpty() && !v.isEmpty() && !k.equals(v)) alias.put(k, v);
        }
        aliasMap = alias;
        Map<String, String> rename = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : plugin.getCommandAliasRename().entrySet()) {
            String k = e.getKey().trim();
            String v = e.getValue().trim();
            if (!k.isEmpty() && !v.isEmpty() && !k.equals(v)) rename.put(k, v);
        }
        renameMap = rename;
    }

    /** 测试专用：直接注入映射表（等价 refresh 的结果）。 */
    public static void loadForTest(Map<String, String> alias, Map<String, String> rename) {
        aliasMap = alias;
        renameMap = rename;
    }

    /**
     * 输入的命令名 → 路由用原名。
     * 返回 null 表示该输入是被切换掉的原名（应提示"已切换为 X"）；
     * 其余情况返回原名（未知命令原样返回，交给原链路处理）。
     */
    public static String resolve(String input) {
        String input0 = input.trim();
        if (input0.isEmpty()) return input0;
        // 输入恰好是某个 rename 的新名 → 路由到原名
        for (Map.Entry<String, String> e : renameMap.entrySet()) {
            if (e.getValue().equals(input0)) return e.getKey();
        }
        // 输入是被切换掉的原名 → 拒绝
        if (renameMap.containsKey(input0)) return null;
        // 输入是映射新名 → 路由到原名
        for (Map.Entry<String, String> e : aliasMap.entrySet()) {
            if (e.getValue().equals(input0)) return e.getKey();
        }
        // 模糊词：输入是某个映射新名的前缀（≥2 字符）且唯一命中 → 路由到该原名；
        // 支持通配符 *（如 "帮*" 匹配所有以"帮"开头的映射新名，唯一命中才路由）
        if (input0.length() >= 2) {
            String fuzzy = null;
            int hits = 0;
            boolean hasStar = input0.contains("*");
            String prefix = hasStar ? input0.replace("*", "") : input0;
            for (Map.Entry<String, String> e : aliasMap.entrySet()) {
                boolean match = hasStar ? e.getValue().startsWith(prefix) : e.getValue().startsWith(input0);
                if (match) {
                    fuzzy = e.getKey();
                    hits++;
                }
            }
            if (hits == 1) return fuzzy;
        }
        return input0;
    }

    /** 原名是否已被切换掉（不再可用）。 */
    public static boolean isDisabled(String originalName) {
        return renameMap.containsKey(originalName);
    }

    /** 被切换掉的原名对应的新名（用于提示）。 */
    public static String aliasOf(String disabledName) {
        return renameMap.get(disabledName);
    }

    /** 面板显示名：映射/切换后的名字；同一原名同时配置时切换（rename）优先。 */
    public static String displayName(String originalName) {
        String r = renameMap.get(originalName);
        if (r != null) return r;
        String a = aliasMap.get(originalName);
        return a != null ? a : originalName;
    }

    /** 原名是否应从面板隐藏（被切换后只显示新名）。 */
    public static boolean isHidden(String originalName) {
        String r = renameMap.get(originalName);
        return renameMap.containsKey(originalName) && !r.equals(originalName);
    }
}
