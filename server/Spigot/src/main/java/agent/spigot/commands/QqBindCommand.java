package agent.spigot.commands;

import agent.events.commands.BindingCommands;
import agent.state.BindResult;
import agent.state.PendingBindingStore;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** /qqbind 命令：游戏内验证码完成绑定（原 KT class）。 */
public class QqBindCommand implements CommandExecutor {

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage(ChatColor.RED + "此命令仅限游戏内使用");
            return true;
        }
        Player player = (Player) sender;

        if (args.length == 0) {
            sender.sendMessage(ChatColor.RED + "用法: /" + label + " <验证码>");
            sender.sendMessage(ChatColor.GRAY + "验证码由 QQ 群内 /绑定 命令生成");
            return true;
        }

        String code = args[0].trim();
        // 防爆破：连续输错验证码会临时锁定该玩家
        if (PendingBindingStore.isBlocked(player.getName())) {
            long left = PendingBindingStore.lockRemainingSeconds(player.getName());
            sender.sendMessage(ChatColor.RED + "验证码错误次数过多，请 " + (left / 60 + 1) + " 分钟后再试");
            return true;
        }
        PendingBindingStore.PendingBinding pending = PendingBindingStore.consume(code);
        if (pending == null) {
            PendingBindingStore.recordFailure(player.getName());
            sender.sendMessage(ChatColor.RED + "验证码无效或已过期，请在 QQ 群中重新使用 /绑定 命令");
            return true;
        }
        PendingBindingStore.clearFailures(player.getName());

        String playerName = player.getName();

        // 验证请求中的游戏ID与当前玩家是否一致
        if (!pending.playerName.equalsIgnoreCase(playerName)) {
            sender.sendMessage(ChatColor.RED + "此验证码绑定的游戏ID为「" + pending.playerName
                + "」，与你当前账号不匹配");
            return true;
        }

        agent.spigot.HuHoBotSpigot plugin = agent.spigot.HuHoBotSpigot.Companion.getInstance();
        if (plugin == null) return true;

        BindResult result = BindingCommands.completeBind(
            pending.groupId,
            pending.openId,
            playerName,
            pending.qqUsername,
            plugin.getMaxBindings());

        if (result == BindResult.SUCCESS) {
            sender.sendMessage(ChatColor.GREEN + "已绑定QQ账号：" + ChatColor.WHITE + pending.qqUsername);
            // 绑定成功后自动添加白名单
            agent.provider.WhiteList whitelist = plugin.getWhiteList();
            if (whitelist != null && whitelist.getAddCommand() != null && !whitelist.getAddCommand().isBlank()) {
                String cmd = whitelist.getAddCommand().replace("{name}", playerName);
                agent.spigot.manager.FoliaScheduler.runNow(plugin, (Runnable) () ->
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd));
            }
        } else {
            String reason;
            switch (result) {
                case PLAYER_TAKEN: reason = "游戏ID「" + playerName + "」已被其他账号绑定"; break;
                case ALREADY_BOUND: reason = "你的 QQ 已经绑定过角色「" + playerName + "」"; break;
                case LIMIT_REACHED: reason = "你的 QQ 已达到绑定上限（" + plugin.getMaxBindings() + " 个角色）"; break;
                case INVALID_NAME: reason = "游戏ID格式不正确"; break;
                default: reason = "";
            }
            sender.sendMessage(ChatColor.RED + "绑定失败：" + reason);
        }
        return true;
    }
}
