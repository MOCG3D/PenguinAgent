package agent.spigot.commands;

import agent.provider.HExecution;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;

/** 混合命令执行器：真实控制台 dispatch + 输出捕获（原 KT class）。 */
public class HybridCommandExecutor implements HExecution {
    private static final long COMMAND_OUTPUT_DELAY_TICKS = 40L;

    private final agent.spigot.HuHoBotSpigot plugin;
    private final BukkitConsoleSender sender;
    private final CommandOutputAppender outputAppender;

    public HybridCommandExecutor(agent.spigot.HuHoBotSpigot plugin) {
        this.plugin = plugin;
        this.sender = new BukkitConsoleSender(plugin);
        this.outputAppender = CommandOutputAppender.Companion.getInstance();
    }

    @Override
    public CompletableFuture<HExecution> execute(String command) {
        CompletableFuture<HExecution> result = new CompletableFuture<>();
        sender.clearMessages();
        outputAppender.startCapture();

        plugin.submit(() -> {
            try {
                // 使用服务端真实控制台执行命令：原版命令（如 give）依赖
                // CraftConsoleCommandSender，自定义 CommandSender 会导致
                // VanillaCommandWrapper 强转失败而抛 CommandException。
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
                completeAfterCommandOutput(result);
            } catch (Exception error) {
                outputAppender.stopCapture();
                result.completeExceptionally(error);
            }
        });

        return result;
    }

    @Override
    public String getRawString() { return sender.getRawString(); }

    private void completeAfterCommandOutput(CompletableFuture<HExecution> result) {
        Runnable flush = () -> {
            java.util.List<String> senderMessages = sender.getAndClearMessages();
            java.util.List<String> loggedMessages = outputAppender.stopCapture();

            java.util.LinkedHashSet<String> distinct = new java.util.LinkedHashSet<>();
            distinct.addAll(senderMessages);
            distinct.addAll(loggedMessages);
            for (String message : distinct) sender.sendMessage(message);

            result.complete(sender);
        };
        agent.spigot.manager.FoliaScheduler.runLater(plugin, COMMAND_OUTPUT_DELAY_TICKS, flush);
    }
}
