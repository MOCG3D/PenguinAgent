package agent.spigot.integration;

import java.lang.reflect.Method;
import org.bukkit.Bukkit;

/**
 * PlaceholderAPI 反射接入（原 KT object 语义 1:1）。
 *
 * 其它插件通过 PlaceholderAPI 注册的 %占位符% 会由本类代为解析；
 * 未安装或未启用 PlaceholderAPI 时文本原样返回，不引入编译期依赖。
 */
public final class PlaceholderApiSupport {
    private static final String PLUGIN_NAME = "PlaceholderAPI";
    private static final String CLASS_NAME = "me.clip.placeholderapi.PlaceholderAPI";

    private static volatile Method setPlaceholders;

    private PlaceholderApiSupport() { }

    public static boolean isAvailable() { return setPlaceholders != null; }

    /** 插件启动与 /hb reload 后调用，重新探测 PlaceholderAPI。 */
    public static void setup(agent.spigot.HuHoBotSpigot plugin) {
        if (!plugin.isPlaceholderApiEnabled()) {
            setPlaceholders = null;
            return;
        }
        org.bukkit.plugin.Plugin dependency = Bukkit.getPluginManager().getPlugin(PLUGIN_NAME);
        if (dependency == null || !dependency.isEnabled()) {
            setPlaceholders = null;
            plugin.getLogger().info("未检测到 PlaceholderAPI，占位符将原样保留");
            return;
        }
        try {
            Class<?> type = Class.forName(CLASS_NAME);
            Class<?> playerClass = Class.forName("org.bukkit.OfflinePlayer");
            setPlaceholders = type.getMethod("setPlaceholders", playerClass, String.class);
            plugin.getLogger().info("已接入 PlaceholderAPI（" + PLUGIN_NAME + "）");
        } catch (Throwable error) {
            setPlaceholders = null;
            plugin.getLogger().warning("PlaceholderAPI 接入失败: " + error.getMessage());
        }
    }

    /**
     * 解析文本中的 PlaceholderAPI 占位符。
     *
     * @param playerName 玩家名；为空时按无玩家上下文解析（只支持全局占位符）
     */
    public static String apply(String playerName, String text) {
        Method method = setPlaceholders;
        if (method == null) return text;
        if (text.isEmpty() || !text.contains("%")) return text;
        try {
            org.bukkit.OfflinePlayer player = null;
            if (playerName != null && !playerName.trim().isEmpty()) {
                org.bukkit.entity.Player online = Bukkit.getPlayerExact(playerName);
                if (online != null) player = online;
                else player = Bukkit.getOfflinePlayer(playerName);
            }
            Object result = method.invoke(null, player, text);
            return result instanceof String ? (String) result : text;
        } catch (Throwable ignored) {
            return text;
        }
    }
}
