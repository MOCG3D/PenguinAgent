package agent.bungee.commands;

import agent.bungee.HuHoBotBungee;
import agent.proxy.commands.WebPanelCommands;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.chat.TextComponent;
import net.md_5.bungee.api.plugin.Command;
import net.md_5.bungee.api.plugin.TabExecutor;

/** /huhobot 管理命令（BungeeCord，Java 手写版）。 */
public class HuHoBotCommand extends Command implements TabExecutor {
    private static final Pattern STRIP_COLOUR = Pattern.compile("§[0-9a-fk-or]", Pattern.CASE_INSENSITIVE);
    private final HuHoBotBungee plugin;

    public HuHoBotCommand(HuHoBotBungee plugin) {
        super("huhobot", "huhobot.command", "hb");
        this.plugin = plugin;
    }

    @Override
    public void execute(CommandSender sender, String[] args) {
        String first = args.length > 0 ? args[0].toLowerCase() : "";
        switch (first) {
            case "reload": {
                plugin.reloadPluginConfig();
                sendText(sender, "已重载配置文件；Redis 已按新配置重新连接。");
                break;
            }
            case "info": {
                sendText(sender, "平台: " + plugin.getPlatform());
                sendText(sender, "版本: " + plugin.getPluginVersion());
                sendText(sender, "Redis: " + redisStatus());
                break;
            }
            case "redis":
                executeRedis(sender, args);
                break;
            case "manage":
                agent.remote.RemoteManagement.sendTemporaryLink(plugin,
                    args.length > 1 ? args[1] : "primary",
                    message -> sendAsync(sender, message));
                break;
            case "webpanel":
                WebPanelCommands.webpanel(plugin, message -> sendAsync(sender, message));
                break;
            case "config": {
                String token = args.length > 1 ? args[1].trim() : "";
                WebPanelCommands.apply(plugin, token, message -> sendAsync(sender, message));
                break;
            }
            default:
                showHelp(sender);
        }
    }

    private void executeRedis(CommandSender sender, String[] args) {
        String sub = args.length > 1 ? args[1].toLowerCase() : "";
        switch (sub) {
            case "":
            case "status": {
                sendText(sender, "Redis 状态: " + redisStatus());
                sendText(sender, "频道: " + plugin.redisChannel());
                break;
            }
            case "reconnect": {
                sendText(sender, plugin.reconnectRedis()
                    ? "Redis 重新连接成功。" : "Redis 重新连接失败或未启用。");
                break;
            }
            case "send": {
                if (args.length < 4) {
                    sendText(sender, "用法: /huhobot redis send <服务器名|ALL> <命令>");
                    return;
                }
                String serverName = args[2];
                StringBuilder command = new StringBuilder();
                for (int i = 3; i < args.length; i++) {
                    if (command.length() > 0) command.append(' ');
                    command.append(args[i]);
                }
                boolean sent = plugin.getRedisManager() != null
                    && plugin.getRedisManager().sendCommand(serverName, command.toString());
                sendText(sender, sent
                    ? "命令已发送到 " + serverName + ": " + command
                    : "发送命令失败，Redis 未连接。");
                break;
            }
            case "exec": {
                if (args.length < 4) {
                    sendText(sender, "用法: /huhobot redis exec <服务器名> <命令>");
                    return;
                }
                String serverName = args[2];
                StringBuilder command = new StringBuilder();
                for (int i = 3; i < args.length; i++) {
                    if (command.length() > 0) command.append(' ');
                    command.append(args[i]);
                }
                agent.proxy.redis.RedisManager redis = plugin.getRedisManager();
                agent.proxy.redis.CommandCallback callback =
                    redis != null && redis.isConnected() ? redis.getCommandCallback() : null;
                if (callback == null) {
                    sendText(sender, "Redis 未连接或回调管理器未初始化。");
                    return;
                }
                sendText(sender, "正在 " + serverName + " 执行命令: " + command);
                callback.executeWithCallback(serverName, command.toString(),
                    output -> sendAsync(sender, "[" + serverName + "] " + stripColor(output)),
                    () -> sendAsync(sender, "命令执行完成。"),
                    () -> sendAsync(sender, "命令执行超时或发送失败，目标服务器可能未响应。"));
                break;
            }
            default:
                sendText(sender, "未知的 Redis 子命令。可用: status, reconnect, send, exec");
        }
    }

    @Override
    public Iterable<String> onTabComplete(CommandSender sender, String[] args) {
        if (args.length <= 1) {
            List<String> base = Arrays.asList("reload", "info", "redis", "webpanel", "config");
            return filterStartsWith(base, args.length > 0 ? args[0] : "");
        }
        if (args.length == 2 && "redis".equalsIgnoreCase(args[0])) {
            return filterStartsWith(Arrays.asList("status", "reconnect", "send", "exec"), args[1]);
        }
        if (args.length == 3 && "redis".equalsIgnoreCase(args[0])
            && ("send".equalsIgnoreCase(args[1]) || "exec".equalsIgnoreCase(args[1]))) {
            List<String> servers = new ArrayList<>(plugin.getProxy().getServers().keySet());
            if ("send".equalsIgnoreCase(args[1])) servers.add(0, "ALL");
            return filterStartsWith(servers, args[2]);
        }
        return new ArrayList<>();
    }

    private List<String> filterStartsWith(List<String> options, String prefix) {
        List<String> out = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase().startsWith(prefix.toLowerCase())) out.add(option);
        }
        return out;
    }

    private void showHelp(CommandSender sender) {
        sendText(sender, "/huhobot reload - 重载配置并重连 Redis");
        sendText(sender, "/huhobot info - 查看适配器与 Redis 状态");
        sendText(sender, "/huhobot webpanel - 上传配置并生成在线 WebPanel 链接");
        sendText(sender, "/huhobot config <面板ID> - 应用 WebPanel 上保存的配置");
        sendText(sender, "/huhobot redis status - 查看 Redis 状态");
        sendText(sender, "/huhobot redis reconnect - 重新连接 Redis");
        sendText(sender, "/huhobot redis send <服务器|ALL> <命令> - 发送命令，不等待结果");
        sendText(sender, "/huhobot redis exec <服务器> <命令> - 执行命令并接收输出");
    }

    private String redisStatus() {
        if (!plugin.redisEnabled()) return "未启用";
        if (plugin.getRedisManager() != null && plugin.getRedisManager().isConnected()) return "已连接";
        return "未连接";
    }

    private void sendText(CommandSender sender, String message) {
        sender.sendMessage(new TextComponent(message));
    }

    private void sendAsync(CommandSender sender, String message) {
        plugin.submit(() -> sendText(sender, message));
    }

    private String stripColor(String value) {
        return STRIP_COLOUR.matcher(value).replaceAll("");
    }
}
