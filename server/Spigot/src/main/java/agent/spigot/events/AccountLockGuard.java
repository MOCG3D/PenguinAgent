package agent.spigot.events;

import agent.state.CommandRepositories;
import java.lang.StringBuilder;
import org.bukkit.ChatColor;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * 账号锁定守卫（原 KT class）。
 *
 * 玩家在 QQ 群执行 /锁定 后，对应游戏账号被标记为锁定；每次进服立即踢出。
 * 与强制绑定相互独立：强制绑定拦「没有绑定 QQ」的玩家，这里拦「绑定者主动锁起来」的玩家。
 */
public class AccountLockGuard implements Listener {
    private final agent.spigot.HuHoBotSpigot plugin;

    public AccountLockGuard(agent.spigot.HuHoBotSpigot plugin) { this.plugin = plugin; }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerJoin(PlayerJoinEvent event) {
        org.bukkit.entity.Player player = event.getPlayer();
        if (!CommandRepositories.bindings.isLocked(player.getName())) return;

        // 下一 tick 再踢，让入服流程走完；理由整段放进踢出画面
        agent.spigot.manager.FoliaScheduler.runForEntity(plugin, player, (Runnable) () -> {
            if (player.isOnline()) {
                player.kickPlayer(buildKickMessage());
                plugin.log_info("账号锁定: 已拒绝 " + player.getName() + " 进入服务器");
            }
        });
    }

    /** 踢出理由（与强制绑定提示同样式：暗色分隔线 + 红色标题 + 灰色说明）。 */
    private String buildKickMessage() {
        String line = ChatColor.DARK_GRAY.toString() + ChatColor.STRIKETHROUGH + "─".repeat(30);
        StringBuilder sb = new StringBuilder();
        sb.append(line).append('\n');
        sb.append(ChatColor.RED.toString()).append(ChatColor.BOLD).append("账号已被锁定").append('\n');
        sb.append(line).append('\n');
        sb.append(ChatColor.GRAY).append("该游戏账号已被绑定者锁定，暂时无法进入服务器。").append('\n');
        sb.append('\n');
        sb.append(ChatColor.GRAY).append("如需恢复，请在 QQ 群执行 ")
            .append(ChatColor.GREEN).append("/解除锁定").append(ChatColor.GRAY)
            .append(" 后再重新连接。").append('\n');
        sb.append(line);
        return sb.toString();
    }
}
