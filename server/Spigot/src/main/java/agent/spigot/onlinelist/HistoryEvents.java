package agent.spigot.onlinelist;

import agent.monitor.OnlineHistoryStore;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * 加入时注册集合立即变化；退出事件在 Bukkit 移除前触发，所以显式删除，不等待下一个 tick。
 * （原 KT class；回调改为 Consumer 以兼容 Java/KT 双侧调用方。）
 */
public class HistoryEvents implements Listener {
    private final Set<UUID> online = ConcurrentHashMap.newKeySet();
    private final java.util.function.Consumer<org.bukkit.entity.Player> onJoin;
    private final java.util.function.Consumer<org.bukkit.entity.Player> onQuit;

    public HistoryEvents(org.bukkit.Server server,
                         java.util.function.Consumer<org.bukkit.entity.Player> onJoin,
                         java.util.function.Consumer<org.bukkit.entity.Player> onQuit) {
        this.onJoin = onJoin != null ? onJoin : player -> { };
        this.onQuit = onQuit != null ? onQuit : player -> { };
        for (org.bukkit.entity.Player player : server.getOnlinePlayers()) {
            online.add(player.getUniqueId());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void joined(PlayerJoinEvent event) {
        online.add(event.getPlayer().getUniqueId());
        OnlineHistoryStore.record(online.size());
        onJoin.accept(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void left(PlayerQuitEvent event) {
        online.remove(event.getPlayer().getUniqueId());
        OnlineHistoryStore.record(online.size());
        onQuit.accept(event.getPlayer());
    }
}
