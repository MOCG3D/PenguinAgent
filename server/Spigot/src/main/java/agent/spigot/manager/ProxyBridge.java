package agent.spigot.manager;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.nio.charset.StandardCharsets;
import org.bukkit.ChatColor;
import org.bukkit.plugin.messaging.PluginMessageListener;

/**
 * 子服 ↔ 代理互通桥（huhobot:bridge 插件消息通道；原 KT object 语义 1:1）。
 *
 * - proxy-bridge.enabled=false（默认）：完全不注册，零开销；
 * - 开启后：游戏聊天会转发到代理端（由代理广播给其它子服），
 *   代理端下发的消息以广播形式显示给玩家。
 * 通道载体是"任意一个在线玩家"（Minecraft 插件消息协议限制），无人在线时发送静默跳过。
 */
public final class ProxyBridge {
    public static final String CHANNEL = "huhobot:bridge";

    private static volatile boolean enabled = false;
    private static volatile org.bukkit.plugin.Plugin pluginRef;

    private ProxyBridge() { }

    public static void initialize(org.bukkit.plugin.Plugin plugin, boolean enabledFlag) {
        shutdown();
        enabled = enabledFlag;
        pluginRef = plugin;
        if (!enabled) return;
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, CHANNEL);
        plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, CHANNEL, new Incoming());
    }

    public static void shutdown() {
        org.bukkit.plugin.Plugin plugin = pluginRef;
        if (plugin == null) return;
        if (enabled) {
            try {
                plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, CHANNEL);
                plugin.getServer().getMessenger().unregisterIncomingPluginChannel(plugin, CHANNEL);
            } catch (Throwable ignored) { }
        }
        enabled = false;
        pluginRef = null;
    }

    public static boolean isEnabled() { return enabled; }

    /** 子服 → 代理：转发一条游戏聊天。 */
    public static void forwardChat(org.bukkit.entity.Player player, String playerName, String message) {
        if (!enabled) return;
        org.bukkit.plugin.Plugin plugin = pluginRef;
        if (plugin == null) return;
        try {
            JSONObject payload = new JSONObject();
            payload.put("type", "chat");
            payload.put("player", playerName);
            payload.put("message", message);
            byte[] data = payload.toJSONString().getBytes(StandardCharsets.UTF_8);
            FoliaScheduler.forEntity(plugin, player, (Runnable) () ->
                player.sendPluginMessage(plugin, CHANNEL, data));
        } catch (Throwable ignored) { }
    }

    private static final class Incoming implements PluginMessageListener {
        @Override
        public void onPluginMessageReceived(String channel, org.bukkit.entity.Player player, byte[] data) {
            if (!CHANNEL.equals(channel)) return;
            org.bukkit.plugin.Plugin plugin = pluginRef;
            if (plugin == null) return;
            JSONObject json;
            try {
                json = JSON.parseObject(new String(data, StandardCharsets.UTF_8));
            } catch (Throwable ignored) {
                json = null;
            }
            if (json == null) return;
            if (!"chat".equals(json.getString("type"))) return;
            String message = json.getString("message");
            if (message == null) return;
            for (org.bukkit.entity.Player target : plugin.getServer().getOnlinePlayers()) {
                FoliaScheduler.forEntity(plugin, target, (Runnable) () ->
                    target.sendMessage(ChatColor.GRAY.toString() + message));
            }
        }
    }
}
