package agent.velocity.commands;

import agent.velocity.HuHoBotVelocity;
import agent.proxy.commands.WebPanelCommands;
import com.velocitypowered.api.command.CommandSource;
import com.velocitypowered.api.command.SimpleCommand;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/** /huhobot 管理命令（Velocity，Java 手写版）。 */
public class HuHoBotCommand implements SimpleCommand {
    private static final Pattern STRIP_COLOUR = Pattern.compile("§[0-9a-fk-or]", Pattern.CASE_INSENSITIVE);
    private final HuHoBotVelocity plugin;

    public HuHoBotCommand(HuHoBotVelocity plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(Invocation invocation) {
        CommandSource source = invocation.source();
        String[] args = invocation.arguments();
        String first = args.length > 0 ? args[0].toLowerCase() : "";
        switch (first) {
            case "reload": {
                plugin.reloadPluginConfig();
                sendText(source, "已重载配置文件；Redis 已按新配置重新连接。");
                break;
            }
            case "info": {
                sendText(source, "平台: " + plugin.getPlatform());
                sendText(source, "版本: " + plugin.getPluginVersion());
                sendText(source, "Redis: " + redisStatus());
                break;
            }
            case "redis":
                executeRedis(source, args);
                break;
            case "manage":
                agent.remote.RemoteManagement.sendTemporaryLink(plugin,
                    args.length > 1 ? args[1] : "primary",
                    message -> sendAsync(source, message));
                break;
            case "webpanel":
                WebPanelCommands.webpanel(plugin, message -> sendAsync(source, message));
                break;
            case "config": {
                String token = args.length > 1 ? args[1].trim() : "";
                WebPanelCommands.apply(plugin, token, message -> sendAsync(source, message));
                break;
            }
            default:
                showHelp(source);
        }
    }

    private void executeRedis(CommandSource source, String[] args) {
        String sub = args.length > 1 ? args[1].toLowerCase() : "";
        switch (sub) {
            case "":
            case "status": {
                sendText(source, "Redis 状态: " + redisStatus());
                sendText(source, "频道: " + plugin.redisChannel());
                break;
            }
            case "reconnect": {
                sendText(source, plugin.reconnectRedis()
                    ? "Redis 重新连接成功。" : "Redis 重新连接失败或未启用。");
                break;
            }
            case "send": {
                if (args.length < 4) {
                    sendText(source, "用法: /huhobot redis send <服务器名|ALL> <命令>");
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
                sendText(source, sent
                    ? "命令已发送到 " + serverName + ": " + command
                    : "发送命令失败，Redis 未连接。");
                break;
            }
            case "exec": {
                if (args.length < 4) {
                    sendText(source, "用法: /huhobot redis exec <服务器名> <命令>");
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
                    sendText(source, "Redis 未连接或回调管理器未初始化。");
                    return;
                }
                sendText(source, "正在 " + serverName + " 执行命令: " + command);
                callback.executeWithCallback(serverName, command.toString(),
                    output -> sendAsync(source, "[" + serverName + "] " + stripColor(output)),
                    () -> sendAsync(source, "命令执行完成。"),
                    () -> sendAsync(source, "命令执行超时或发送失败，目标服务器可能未响应。"));
                break;
            }
            default:
                sendText(source, "未知的 Redis 子命令。可用: status, reconnect, send, exec");
        }
    }

    @Override
    public List<String> suggest(Invocation invocation) {
        String[] args = invocation.arguments();
        if (args.length <= 1) {
            List<String> base = Arrays.asList("reload", "info", "redis", "webpanel", "config");
            return filterStartsWith(base, args.length > 0 ? args[0] : "");
        }
        if (args.length == 2 && "redis".equalsIgnoreCase(args[0])) {
            return filterStartsWith(Arrays.asList("status", "reconnect", "send", "exec"), args[1]);
        }
        if (args.length == 3 && "redis".equalsIgnoreCase(args[0])
            && ("send".equalsIgnoreCase(args[1]) || "exec".equalsIgnoreCase(args[1]))) {
            List<String> servers = new ArrayList<>();
            plugin.getServer().getAllServers()
                .forEach(registered -> servers.add(registered.getServerInfo().getName()));
            if ("send".equalsIgnoreCase(args[1])) servers.add(0, "ALL");
            return filterStartsWith(servers, args[2]);
        }
        return new ArrayList<>();
    }

    @Override
    public boolean hasPermission(Invocation invocation) {
        return invocation.source().hasPermission("huhobot.command");
    }

    private List<String> filterStartsWith(List<String> options, String prefix) {
        List<String> out = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase().startsWith(prefix.toLowerCase())) out.add(option);
        }
        return out;
    }

    private void showHelp(CommandSource source) {
        sendText(source, "/huhobot reload - 重载配置并重连 Redis");
        sendText(source, "/huhobot info - 查看适配器与 Redis 状态");
        sendText(source, "/huhobot webpanel - 上传配置并生成在线 WebPanel 链接");
        sendText(source, "/huhobot config <面板ID> - 应用 WebPanel 上保存的配置");
        sendText(source, "/huhobot redis status - 查看 Redis 状态");
        sendText(source, "/huhobot redis reconnect - 重新连接 Redis");
        sendText(source, "/huhobot redis send <服务器|ALL> <命令> - 发送命令，不等待结果");
        sendText(source, "/huhobot redis exec <服务器> <命令> - 执行命令并接收输出");
    }

    private String redisStatus() {
        if (!plugin.redisEnabled()) return "未启用";
        if (plugin.getRedisManager() != null && plugin.getRedisManager().isConnected()) return "已连接";
        return "未连接";
    }

    private void sendText(CommandSource source, String message) {
        agent.velocity.HostText.send(source, message);
    }

    private void sendAsync(CommandSource source, String message) {
        plugin.submit(() -> sendText(source, message));
    }

    private String stripColor(String value) {
        return STRIP_COLOUR.matcher(value).replaceAll("");
    }
}
