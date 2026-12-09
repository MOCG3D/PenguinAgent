package agent.spigot.onlinelist;

import agent.text.McTextParser;
import java.awt.Color;
import java.util.Arrays;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.entity.Player;

/** 展示名顺序：TAB 完整格式 -> 服务端 tab/display 组件 -> LP 前缀+原名+后缀。不另配颜色（原 KT object）。 */
public final class NameFormat {
    private NameFormat() { }

    public static String resolve(Player player, String prefix, String suffix) {
        String tab = tab(player);
        if (tab != null && meaningfulDisplayOverride(tab, player.getName())) return tab;
        for (String getter : Arrays.asList("playerListName", "getPlayerListName", "displayName", "getDisplayName")) {
            Object raw = SkinResolver.INSTANCE.call(player, getter);
            if (raw == null) continue;
            String formatted;
            if (raw instanceof Component) {
                formatted = MiniMessage.miniMessage().serialize((Component) raw);
            } else if (raw instanceof String) {
                formatted = (String) raw;
            } else {
                String serverComp = serverComponent(raw);
                if (serverComp == null) continue;
                formatted = serverComp;
            }
            if (meaningfulDisplayOverride(formatted, player.getName())) return formatted;
        }
        // 不在 prefix 与 name 中间插入 reset：&7 会自然延续到玩家名。
        return prefix + player.getName() + suffix;
    }

    /** 宿主 Adventure 与插件内重定位 Adventure 不同类加载器时，经 JSON 无损转换。 */
    static String serverComponent(Object raw) {
        try {
            if (raw instanceof Component) return MiniMessage.miniMessage().serialize((Component) raw);
            ClassLoader hostLoader = raw.getClass().getClassLoader();
            // Split the host namespace so Shadow cannot rewrite reflection's host class names.
            String namespace = String.join(".", "net", "kyori", "adventure", "text") + ".";
            Class<?> hostComponent = Class.forName(namespace + "Component", true, hostLoader);
            if (!hostComponent.isInstance(raw)) return null;
            Class<?> hostGson = Class.forName(namespace + "serializer.gson.GsonComponentSerializer", true, hostLoader);
            Object sourceSerializer = hostGson.getMethod("gson").invoke(null);
            Object json = hostGson.getMethod("serialize", hostComponent).invoke(sourceSerializer, raw);
            if (!(json instanceof String)) return null;
            Component component = net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                .deserialize((String) json);
            return MiniMessage.miniMessage().serialize(component);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean meaningfulDisplayOverride(String formatted, String name) {
        if (formatted == null || formatted.trim().isEmpty()) return false;
        List<agent.text.TextSegment> parts = McTextParser.parse(formatted);
        StringBuilder plainBuilder = new StringBuilder();
        for (agent.text.TextSegment part : parts) plainBuilder.append(part.text);
        String plain = plainBuilder.toString().trim();
        if (plain.isEmpty()) return false;
        if (!plain.equals(name)) return true;
        // Bukkit's default tab-name component is commonly just an unstyled name.
        // Do not let it hide a LuckPerms prefix. Honour deliberate name-only colours/styles.
        Color base = new Color(35, 47, 65);
        for (agent.text.TextSegment part : parts) {
            if (!base.equals(part.color) || part.bold || part.italic || part.underline || part.strike) {
                return true;
            }
        }
        return false;
    }

    private static String tab(Player player) {
        try {
            Object api = Class.forName("me.neznamy.tab.api.TabAPI").getMethod("getInstance").invoke(null);
            Object p = SkinResolver.INSTANCE.call(api, "getPlayer", player.getUniqueId());
            if (p == null) return null;
            Object manager = SkinResolver.INSTANCE.call(api, "getTabListFormatManager");
            if (manager == null) return null;
            String prefix = asString(SkinResolver.INSTANCE.call(manager, "getOriginalReplacedPrefix", p));
            if (prefix == null) prefix = asString(SkinResolver.INSTANCE.call(manager, "getOriginalPrefix", p));
            if (prefix == null) prefix = "";
            String suffix = asString(SkinResolver.INSTANCE.call(manager, "getOriginalReplacedSuffix", p));
            if (suffix == null) suffix = asString(SkinResolver.INSTANCE.call(manager, "getOriginalSuffix", p));
            if (suffix == null) suffix = "";
            String name = asString(SkinResolver.INSTANCE.call(manager, "getOriginalReplacedName", p));
            if (name == null) name = asString(SkinResolver.INSTANCE.call(manager, "getOriginalName", p));
            if (name == null) name = player.getName();
            String combined = prefix + name + suffix;
            return !McTextParser.plainText(combined).trim().isEmpty() ? combined : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String asString(Object value) {
        return value instanceof String ? (String) value : null;
    }
}
