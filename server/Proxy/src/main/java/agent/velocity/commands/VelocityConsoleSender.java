package agent.velocity.commands;

import agent.provider.HExecution;
import agent.proxy.commands.ProxyConsoleSender;
import agent.velocity.HuHoBotVelocity;
import java.util.concurrent.CompletableFuture;

/** Velocity 控制台命令执行器（原 KT class）。 */
public final class VelocityConsoleSender extends ProxyConsoleSender {
    private final HuHoBotVelocity velocityPlugin;

    public VelocityConsoleSender(HuHoBotVelocity velocityPlugin) {
        super(velocityPlugin);
        this.velocityPlugin = velocityPlugin;
    }

    @Override
    protected String platformName() { return "velocity"; }

    @Override
    protected CompletableFuture<HExecution> executeLocal(String command) {
        CompletableFuture<HExecution> future = new CompletableFuture<>();
        String cleaned = command.startsWith("/") ? command.substring(1) : command;
        velocityPlugin.getServer().getCommandManager().executeAsync(
            velocityPlugin.getServer().getConsoleCommandSource(), cleaned
        ).whenComplete((handled, error) -> {
            if (error != null) {
                result = "执行命令异常: " + error.getMessage();
                future.completeExceptionally(error);
            } else {
                result = Boolean.TRUE.equals(handled)
                    ? "命令已在 Velocity 执行: " + command
                    : "Velocity 不存在该命令: " + command;
                future.complete(this);
            }
        });
        return future;
    }
}
