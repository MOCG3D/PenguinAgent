package agent.nukkit;

import agent.provider.HExecution;
import java.util.concurrent.CompletableFuture;
import org.powernukkitx.command.CommandSender;
import org.powernukkitx.command.ConsoleCommandSender;

/** 控制台命令执行器：把 Agent/WebUI 的命令派发给 Nukkit 命令系统（原 KT class）。 */
public final class ConsoleExecution implements HExecution {
    private final HuHoBotNukkit plugin;

    public ConsoleExecution(HuHoBotNukkit plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getRawString() { return ""; }

    @Override
    public CompletableFuture<HExecution> execute(String command) {
        return CompletableFuture.supplyAsync(() -> {
            StringBuilder output = new StringBuilder();
            try {
                CommandSender sender = new ConsoleCommandSender();
                // PNX executeCommand 返回执行计数；输出由控制台日志呈现
                String cleaned = command.startsWith("/") ? command.substring(1) : command;
                int n = plugin.getServer().executeCommand(sender, cleaned);
                output.append(n > 0 ? "已执行（" + n + "）" : "命令未产生效果");
            } catch (Throwable t) {
                output.append("执行异常: ")
                    .append(t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
            }
            return new TextOut(output.toString());
        });
    }

    private static final class TextOut implements HExecution {
        private final String text;

        TextOut(String text) { this.text = text; }

        @Override
        public String getRawString() { return text; }

        @Override
        public CompletableFuture<HExecution> execute(String command) {
            return CompletableFuture.completedFuture(this);
        }
    }
}
