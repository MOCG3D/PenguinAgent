package agent.spigot.onlinelist;

import agent.text.McTextParser;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import kotlin.Pair;
import org.bukkit.entity.Player;

/** Separate metadata from the final display name: colours alone do not count as titles/suffixes（原 KT object）。 */
public final class NameMeta {
    private static final Pattern PLACEHOLDER = Pattern.compile("%[^%]+%");

    private NameMeta() { }

    /** 解析结果（原 KT data class）。 */
    public static final class Parts {
        public final String prefix;
        public final String suffix;
        public final boolean explicit;

        public Parts(String prefix, String suffix, boolean explicit) {
            this.prefix = prefix;
            this.suffix = suffix;
            this.explicit = explicit;
        }

        public Parts(String prefix, String suffix) {
            this(prefix, suffix, false);
        }

        public String getPrefix() { return prefix; }
        public String getSuffix() { return suffix; }
        public boolean getExplicit() { return explicit; }
    }

    public static Parts read(Player player) { return read(player, "", ""); }

    public static Parts read(Player player, String prefixTemplate, String suffixTemplate) {
        Pair<String, String> lp = LuckPermsBridge.prefixSuffix(player.getUniqueId());
        Pair<String, String> tab = tab(player);
        org.bukkit.scoreboard.Team team = null;
        try { team = player.getScoreboard().getEntryTeam(player.getName()); } catch (Throwable ignored) { }
        String boardPrefix = text(firstNonNull(
            SkinResolver.INSTANCE.call(team, "prefix"),
            SkinResolver.INSTANCE.call(team, "getPrefix")));
        String boardSuffix = text(firstNonNull(
            SkinResolver.INSTANCE.call(team, "suffix"),
            SkinResolver.INSTANCE.call(team, "getSuffix")));
        Pair<String, String> vault = (lp.getFirst().isEmpty() && lp.getSecond().isEmpty() && tab == null)
            ? vault(player) : null;
        String display = NameFormat.resolve(player, "", "");
        String plain = McTextParser.plainText(display);
        int at = plain.indexOf(player.getName());
        String inferredPrefix;
        String inferredSuffix;
        if (at >= 0) {
            inferredPrefix = plain.substring(0, at);
            inferredSuffix = plain.substring(at + player.getName().length());
        } else {
            inferredPrefix = "";
            inferredSuffix = "";
        }
        List<String> prefixCandidates = Arrays.asList(
            tab != null ? tab.getFirst() : null,
            lp.getFirst(), boardPrefix,
            vault != null ? vault.getFirst() : null,
            inferredPrefix);
        String selectedPrefix = firstNonBlank(prefixCandidates);
        String teamColour = stringOrEmpty(SkinResolver.INSTANCE.call(team, "getColor"));
        String prefix = (selectedPrefix.isEmpty() || selectedPrefix.equals(boardPrefix))
            ? selectedPrefix + teamColour : selectedPrefix;
        List<String> suffixCandidates = Arrays.asList(
            tab != null ? tab.getSecond() : null,
            lp.getSecond(), boardSuffix,
            vault != null ? vault.getSecond() : null,
            inferredSuffix);
        String suffix = firstNonBlank(suffixCandidates);
        String explicitPrefix = placeholderOrExplicit(player, prefixTemplate);
        String explicitSuffix = placeholderOrExplicit(player, suffixTemplate);
        return new Parts(
            explicitPrefix != null ? explicitPrefix : prefix,
            explicitSuffix != null ? explicitSuffix : suffix,
            explicitPrefix != null || explicitSuffix != null);
    }

    private static String text(Object value) {
        if (value == null) return "";
        if (value instanceof String) return (String) value;
        String serverComponent = NameFormat.serverComponent(value);
        return serverComponent != null ? serverComponent : "";
    }

    private static String placeholderOrExplicit(Player player, String input) {
        if (input == null || input.trim().isEmpty()) return null;
        String expanded = placeholders(player, input);
        // 含未解析占位符的显式模板视为未生效，交给自动探测
        return PLACEHOLDER.matcher(expanded).find() ? null : expanded;
    }

    private static String placeholders(Player player, String input) {
        int ping = -1;
        try {
            Object value = SkinResolver.INSTANCE.call(player, "getPing");
            if (value instanceof Number) ping = ((Number) value).intValue();
        } catch (Throwable ignored) { }
        // Proxies and test doubles may not expose a world/server; placeholders degrade, never throw.
        String world = "";
        try { world = player.getWorld().getName(); } catch (Throwable ignored) { }
        org.bukkit.Server server = null;
        try { server = player.getServer(); } catch (Throwable ignored) { }
        String serverName = "";
        int online = 0;
        int max = 0;
        try { serverName = String.valueOf(server.getName()); } catch (Throwable ignored) { }
        try { online = server.getOnlinePlayers().size(); } catch (Throwable ignored) { }
        try { max = server.getMaxPlayers(); } catch (Throwable ignored) { }
        String display = player.getName();
        try { display = McTextParser.plainText(player.getDisplayName()); } catch (Throwable ignored) { }
        String builtin = PlaceholderText.expand(input, player.getName(), display, world, ping,
            serverName, online, max);
        // Unknown PlaceholderAPI expansions stay visible so the owner can see a typo instead of silence.
        try {
            Class<?> c = Class.forName("me.clip.placeholderapi.PlaceholderAPI");
            for (java.lang.reflect.Method method : c.getMethods()) {
                if (method.getName().equals("setPlaceholders") && method.getParameterCount() == 2
                    && method.getParameterTypes()[0].isAssignableFrom(player.getClass())) {
                    Object result = method.invoke(null, player, builtin);
                    return result instanceof String ? (String) result : builtin;
                }
            }
            return builtin;
        } catch (Throwable ignored) {
            return builtin;
        }
    }

    private static Pair<String, String> tab(Player player) {
        try {
            Object api = Class.forName("me.neznamy.tab.api.TabAPI").getMethod("getInstance").invoke(null);
            Object p = SkinResolver.INSTANCE.call(api, "getPlayer", player.getUniqueId());
            if (p == null) return null;
            Object m = SkinResolver.INSTANCE.call(api, "getTabListFormatManager");
            if (m == null) return null;
            Object pre = firstNonNull(SkinResolver.INSTANCE.call(m, "getOriginalReplacedPrefix", p),
                SkinResolver.INSTANCE.call(m, "getOriginalPrefix", p));
            Object suf = firstNonNull(SkinResolver.INSTANCE.call(m, "getOriginalReplacedSuffix", p),
                SkinResolver.INSTANCE.call(m, "getOriginalSuffix", p));
            return new Pair<>(pre != null ? pre.toString() : "", suf != null ? suf.toString() : "");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Pair<String, String> vault(Player player) {
        try {
            Class<?> type = Class.forName("net.milkbowl.vault.chat.Chat");
            Object provider = player.getServer().getServicesManager().load(type);
            if (provider == null) return null;
            java.util.function.Function<String, String> get = name -> {
                Object direct = SkinResolver.INSTANCE.call(provider, name, player);
                if (direct != null) return direct.toString();
                Object withWorld = SkinResolver.INSTANCE.call(provider, name, player.getWorld().getName(), player);
                return withWorld != null ? withWorld.toString() : "";
            };
            return new Pair<>(get.apply("getPlayerPrefix"), get.apply("getPlayerSuffix"));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object firstNonNull(Object... values) {
        for (Object value : values) {
            if (value != null) return value;
        }
        return null;
    }

    private static String firstNonBlank(List<String> values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) return value;
        }
        return "";
    }

    private static String stringOrEmpty(Object value) {
        return value != null ? value.toString() : "";
    }
}
