package agent.spigot.events;

import agent.QClient;
import agent.state.CommandRepositories;
import agent.state.PendingBindingStore;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.ChatColor;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * 强制绑定守卫（原 KT class 语义 1:1）。
 *
 * 开启 binding.force-bind 后，未绑定的玩家进服务器会被立刻踢出，踢出画面
 * 显示标题提示与一个 5 位验证码；玩家在 QQ 群执行 /绑定 <验证码> 完成绑定。
 *
 * 该功能依赖 QQ 机器人可用：若机器人未连接，会自动把开关改回关闭。
 */
public class ForceBindGuard implements Listener {
    private final agent.spigot.HuHoBotSpigot plugin;

    public ForceBindGuard(agent.spigot.HuHoBotSpigot plugin) { this.plugin = plugin; }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (!plugin.isForceBindEnabled()) return;

        org.bukkit.entity.Player player = event.getPlayer();
        // 免验证名单：受限于设备或环境无法使用 QQ 的人，由管理员人工审查后放行
        if (plugin.isVerifyExempt(player.getName())) return;

        // 已绑定（openid 对应的角色名匹配）直接放行
        if (CommandRepositories.bindings.findByPlayerName(player.getName()) != null) return;

        // 机器人不可用时无法完成绑定，不能把玩家挡在门外
        if (QClient.getStarter() == null) {
            plugin.log_warning("QQ 机器人未连接，已临时放行未绑定玩家 " + player.getName());
            return;
        }

        String code = PendingBindingStore.issueForceCode(player.getName());
        List<String> groups = new ArrayList<>();
        for (String group : plugin.getForceBindGroups()) {
            if (!group.isBlank()) groups.add(group);
        }
        String serverName = org.bukkit.ChatColor.translateAlternateColorCodes('&',
            agent.tools.MiniMessageSupport.toLegacy(plugin.getServerName()));

        // 下一 tick 再踢，让入服流程走完；信息全部放在踢出理由里
        agent.spigot.manager.FoliaScheduler.runForEntity(plugin, player, (Runnable) () -> {
            if (player.isOnline()) {
                player.kickPlayer(buildKickMessage(serverName, code, groups));
                plugin.log_info("强制绑定: 已踢出未绑定玩家 " + player.getName() + "，验证码 " + code);
            }
        });
    }

    /** 供 QQ 侧查询某玩家是否已有强制绑定验证码（调试用）。 */
    public boolean hasPendingForceCode(String playerName) {
        return PendingBindingStore.hasForceCodeFor(playerName);
    }

    /**
     * 踢出理由。踢出画面是玩家唯一能看到的地方，用颜色分区：
     * 暗色分隔线 + 红色标题 + 灰色说明 + 绿色高亮验证码与命令。
     */
    private String buildKickMessage(String serverName, String code, List<String> groups) {
        String line = ChatColor.DARK_GRAY.toString() + ChatColor.STRIKETHROUGH + "─".repeat(30);
        StringBuilder sb = new StringBuilder();
        sb.append(line).append('\n');
        sb.append(ChatColor.RED.toString()).append(ChatColor.BOLD).append(serverName).append(" - 需要绑定QQ").append('\n');
        sb.append(line).append('\n');
        sb.append(ChatColor.GRAY).append("此服务器已开启强制绑定，必须绑定QQ号才能够进入游戏。").append('\n');
        sb.append('\n');
        sb.append(ChatColor.GRAY).append("你的绑定验证码：").append(ChatColor.GREEN).append(ChatColor.BOLD).append(code).append('\n');
        sb.append('\n');
        sb.append(buildInstruction(code, groups));
        sb.append('\n');
        sb.append(line).append('\n');
        sb.append(ChatColor.GRAY).append("重新进入服务器将刷新验证码");
        return sb.toString();
    }

    /** 操作指引：群号列表按用户配置展示，未配置则省略群号。 */
    private String buildInstruction(String code, List<String> groups) {
        StringBuilder sb = new StringBuilder();
        sb.append(ChatColor.GRAY).append("该验证码5分钟内有效。");
        if (!groups.isEmpty()) {
            sb.append(ChatColor.GRAY).append("请在QQ群 ");
            sb.append(ChatColor.AQUA).append(String.join(", ", groups));
            sb.append(ChatColor.GRAY).append(" 内执行");
        } else {
            sb.append(ChatColor.GRAY).append("请在QQ群内执行");
        }
        sb.append('\n');
        sb.append("  ").append(ChatColor.GREEN).append(ChatColor.BOLD).append("/绑定 ").append(code);
        sb.append(ChatColor.GRAY).append(" 来绑定QQ并进入游戏");
        return sb.toString();
    }
}
