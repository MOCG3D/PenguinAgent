package agent.bungee.commands;

import agent.bungee.HuHoBotBungee;
import agent.provider.HExecution;
import agent.proxy.commands.ProxyConsoleSender;
import java.util.concurrent.CompletableFuture;
import net.md_5.bungee.api.ProxyServer;

/** BungeeCord 控制台命令执行器（原 KT class）。 */
public final class BungeeConsoleSender extends ProxyConsoleSender {

    public BungeeConsoleSender(HuHoBotBungee plugin) { super(plugin); }

    @Override
    protected String platformName() { return "bungeecord"; }

    @Override
    protected boolean isLocalPlatform(String serverName) {
        return super.isLocalPlatform(serverName) || serverName.equalsIgnoreCase("bungee");
    }

    @Override
    protected CompletableFuture<HExecution> executeLocal(String command) {
        CompletableFuture<HExecution> future = new CompletableFuture<>();
        plugin.submit(() -> {
            try {
                String cleaned = command.startsWith("/") ? command.substring(1) : command;
                boolean handled = ProxyServer.getInstance().getPluginManager()
                    .dispatchCommand(ProxyServer.getInstance().getConsole(), cleaned);
                result = handled
                    ? "命令已在 BungeeCord 执行: " + command
                    : "BungeeCord 不存在该命令: " + command;
                future.complete(this);
            } catch (Exception error) {
                result = "执行命令异常: " + error.getMessage();
                future.completeExceptionally(error);
            }
        });
        return future;
    }
}
