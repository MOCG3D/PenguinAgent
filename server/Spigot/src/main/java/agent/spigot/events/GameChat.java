package agent.spigot.events;

import agent.QClient;
import java.util.regex.Pattern;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** 游戏聊天/进退服/死亡 → QQ 互通（Spigot 端，原 KT class）。 */
public class GameChat implements Listener {
    private static final Pattern DEATH_COLOUR = Pattern.compile("§[0-9a-fk-or]");

    @EventHandler(ignoreCancelled = true)
    public void onChat(AsyncPlayerChatEvent event) {
        // Public chat history is captured before moderation so an operator sees what players
        // actually typed; the image command never invents or replays anything into the world.
        agent.spigot.onlinelist.NameMeta.Parts meta = agent.spigot.onlinelist.NameMeta.INSTANCE.read(event.getPlayer(), "", "");
        agent.chatlog.ChatLogStore.record(new agent.chatlog.ChatLogStore.Entry(
            event.getPlayer().getName(),
            (meta.getPrefix() + event.getPlayer().getName() + meta.getSuffix()).trim(),
            event.getMessage(),
            System.currentTimeMillis()));
        QClient.broadcastGameMessage(event.getPlayer().getName(), event.getMessage());
        // 代理互通桥：转发到代理端广播其它子服（默认关闭）
        agent.spigot.manager.ProxyBridge.INSTANCE.forwardChat(event.getPlayer(), event.getPlayer().getName(), event.getMessage());
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        QClient.broadcastPlayerJoin(event.getPlayer().getName());
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        QClient.broadcastPlayerQuit(event.getPlayer().getName());
    }

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent event) {
        QClient.broadcastPlayerDeath(
            event.getEntity().getName(),
            agent.spigot.events.DeathMessage.INSTANCE.describe(event),
            agent.spigot.events.DeathMessage.INSTANCE.killerOf(event),
            event.getDeathMessage());
    }
}
