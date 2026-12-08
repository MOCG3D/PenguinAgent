package agent.spigot.commands;

import agent.NicknameManager;
import agent.QClient;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import kotlin.Pair;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

/** @ 命令：游戏内向 QQ 群发送 @某人 消息（原 KT class）。 */
public class AtCommand implements TabExecutor {

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage(ChatColor.RED + "此命令仅限游戏内使用");
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage(ChatColor.RED + "用法: /" + label + " <群成员昵称> <消息内容>");
            return true;
        }
        String targetName = args[0];
        StringBuilder messageBuilder = new StringBuilder();
        for (int i = 1; i < args.length; i++) {
            if (i > 1) messageBuilder.append(' ');
            messageBuilder.append(args[i]);
        }
        String message = messageBuilder.toString();
        // 解析 @：找到目标昵称对应的 openid，构造 @格式 消息
        String openId = NicknameManager.getOpenId(targetName);
        String atText = openId != null ? "<@" + openId + ">" : "@" + targetName;
        String fullMessage = atText + " " + message;
        QClient.sendAtToGroups(sender.getName(), fullMessage);
        sender.sendMessage(ChatColor.GREEN + "已发送 @消息 到 QQ 群");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            String prefix = args[0].toLowerCase();
            LinkedHashSet<String> out = new LinkedHashSet<>();
            for (Pair<String, String> entry : NicknameManager.all()) {
                String nick = entry.getFirst();
                String oid = entry.getSecond();
                if (!nick.equals(oid) && (nick.toLowerCase().startsWith(prefix) || oid.startsWith(prefix))) {
                    out.add(nick);
                }
                if (out.size() >= 20) break;
            }
            return new ArrayList<>(out);
        }
        return new ArrayList<>();
    }
}
