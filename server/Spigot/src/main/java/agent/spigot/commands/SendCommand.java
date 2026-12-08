package agent.spigot.commands;

import agent.spigot.HuHoBotSpigot;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;

/** /send 命令：向配置的 QQ 群发送消息（原 KT class）。 */
public class SendCommand implements TabExecutor {
    private final HuHoBotSpigot plugin;

    public SendCommand(HuHoBotSpigot plugin) { this.plugin = plugin; }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage("用法: /" + label + " <消息内容>");
            return true;
        }
        StringBuilder message = new StringBuilder();
        for (int i = 0; i < args.length; i++) {
            if (i > 0) message.append(' ');
            message.append(args[i]);
        }
        plugin.sendText(message.toString());
        sender.sendMessage(ChatColor.GREEN.toString() + "已发送到 QQ 群。");
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return new ArrayList<>();
    }
}
