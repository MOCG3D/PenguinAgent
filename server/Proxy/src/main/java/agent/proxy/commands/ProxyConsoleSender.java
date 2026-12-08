package agent.proxy.commands;

import agent.provider.HExecution;
import agent.proxy.HuHoBotProxy;
import agent.proxy.tools.CommandUtils;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/** 支持 `服务器名:命令` Redis 路由语法的 Proxy 命令执行器基类（原 KT abstract class）。 */
public abstract class ProxyConsoleSender implements HExecution {
    protected final HuHoBotProxy plugin;
    protected volatile String result = "";

    protected ProxyConsoleSender(HuHoBotProxy plugin) {
        this.plugin = plugin;
    }

    protected abstract String platformName();

    @Override
    public String getRawString() { return result; }

    @Override
    public CompletableFuture<HExecution> execute(String command) {
        String cleaned = command.startsWith("/") ? command.substring(1) : command;
        CommandUtils.ParsedCommand parsed = CommandUtils.splitCommand(cleaned);
        if (parsed.serverName == null || isLocalPlatform(parsed.serverName)) {
            return executeLocal(parsed.command);
        }
        return executeOnServer(parsed.serverName, parsed.command);
    }

    protected boolean isLocalPlatform(String serverName) {
        return serverName.equalsIgnoreCase(platformName());
    }

    protected abstract CompletableFuture<HExecution> executeLocal(String command);

    public CompletableFuture<HExecution> executeOnServer(String serverName, String command) {
        CompletableFuture<HExecution> future = new CompletableFuture<>();
        List<String> output = new CopyOnWriteArrayList<>();

        plugin.submit(() -> {
            try {
                agent.proxy.redis.RedisManager redis = plugin.getRedisManager();
                if (redis == null || !redis.isConnected()) {
                    result = "Redis 未连接，无法发送命令到子服务器";
                    future.complete(this);
                    return;
                }

                agent.proxy.redis.CommandCallback callback = redis.getCommandCallback();
                if ("ALL".equalsIgnoreCase(serverName) || callback == null) {
                    result = redis.sendCommand(serverName, command)
                        ? "命令已发送到 " + serverName + ": " + command
                        : "发送命令到 " + serverName + " 失败";
                    future.complete(this);
                    return;
                }

                callback.executeWithCallback(
                    serverName, command,
                    output::add,
                    () -> {
                        StringBuilder joined = new StringBuilder();
                        for (String line : output) {
                            if (joined.length() > 0) joined.append('\n');
                            joined.append(line);
                        }
                        result = joined.length() > 0
                            ? joined.toString()
                            : "命令已在 " + serverName + " 执行完成: " + command;
                        future.complete(this);
                    },
                    () -> {
                        StringBuilder joined = new StringBuilder();
                        for (String line : output) {
                            if (joined.length() > 0) joined.append('\n');
                            joined.append(line);
                        }
                        joined.append(output.isEmpty() ? "" : "\n").append("命令执行超时或目标服务器未响应");
                        result = joined.toString();
                        future.complete(this);
                    });
            } catch (Exception error) {
                result = "执行命令异常: " + error.getMessage();
                future.completeExceptionally(error);
            }
        });
        return future;
    }
}
