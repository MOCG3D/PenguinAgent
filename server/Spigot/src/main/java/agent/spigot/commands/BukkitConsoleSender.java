package agent.spigot.commands;

import agent.provider.HExecution;
import agent.spigot.HuHoBotSpigot;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import net.md_5.bungee.api.chat.BaseComponent;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.conversations.Conversation;
import org.bukkit.conversations.ConversationAbandonedEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.Plugin;

public class BukkitConsoleSender implements ConsoleCommandSender, HExecution {
    private static final long COMMAND_OUTPUT_DELAY_TICKS = 40L;

    private final HuHoBotSpigot plugin;
    private final CopyOnWriteArrayList<String> messages = new CopyOnWriteArrayList<>();
    private final CommandOutputAppender outputAppender = CommandOutputAppender.getInstance();

    private final CommandSender.Spigot spigotSender = new CommandSender.Spigot() {
        @Override
        public void sendMessage(BaseComponent component) {
            messages.add(component.toLegacyText());
        }

        @Override
        public void sendMessage(BaseComponent... components) {
            for (BaseComponent component : components) {
                messages.add(component.toLegacyText());
            }
        }
    };

    public BukkitConsoleSender(HuHoBotSpigot plugin) { this.plugin = plugin; }

    public void clearMessages() { messages.clear(); }

    public List<String> getAndClearMessages() {
        List<String> result = new ArrayList<>(messages);
        messages.clear();
        return result;
    }

    @Override public boolean isOp() { return true; }
    @Override public void setOp(boolean value) { }
    @Override public boolean isPermissionSet(String name) { return false; }
    @Override public boolean isPermissionSet(Permission permission) { return false; }
    @Override public boolean hasPermission(String name) { return true; }
    @Override public boolean hasPermission(Permission permission) { return true; }

    @Override public PermissionAttachment addAttachment(Plugin plugin, String name, boolean value) {
        throw new UnsupportedOperationException();
    }

    @Override public PermissionAttachment addAttachment(Plugin plugin) {
        throw new UnsupportedOperationException();
    }

    @Override public PermissionAttachment addAttachment(Plugin plugin, String name, boolean value, int ticks) {
        throw new UnsupportedOperationException();
    }

    @Override public PermissionAttachment addAttachment(Plugin plugin, int ticks) {
        throw new UnsupportedOperationException();
    }

    @Override public void removeAttachment(PermissionAttachment attachment) { }
    @Override public void recalculatePermissions() { }

    @Override public Set<PermissionAttachmentInfo> getEffectivePermissions() {
        return java.util.Collections.emptySet();
    }

    @Override public void sendMessage(String message) { messages.add(message); }

    @Override public void sendMessage(String... messagesArg) {
        for (String message : messagesArg) {
            if (message != null) messages.add(message);
        }
    }

    @Override public void sendMessage(UUID sender, String message) { messages.add(message); }

    @Override public void sendMessage(UUID sender, String... messagesArg) {
        for (String message : messagesArg) {
            if (message != null) messages.add(message);
        }
    }

    @Override public Server getServer() { return Bukkit.getServer(); }
    @Override public String getName() { return "CONSOLE"; }
    @Override public CommandSender.Spigot spigot() { return spigotSender; }
    @Override public boolean isConversing() { return false; }
    @Override public void acceptConversationInput(String input) { }
    @Override public boolean beginConversation(Conversation conversation) { return false; }
    @Override public void abandonConversation(Conversation conversation) { }
    @Override public void abandonConversation(Conversation conversation, ConversationAbandonedEvent details) { }
    @Override public void sendRawMessage(String message) { messages.add(message); }
    @Override public void sendRawMessage(UUID sender, String message) { messages.add(message); }

    @Override
    public String getRawString() {
        List<String> captured = outputAppender.getCaptured();
        if (!captured.isEmpty()) return String.join("\n", captured);
        return String.join("\n", messages);
    }

    @Override
    public CompletableFuture<HExecution> execute(String command) {
        CompletableFuture<HExecution> result = new CompletableFuture<>();
        clearMessages();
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

    private void completeAfterCommandOutput(CompletableFuture<HExecution> result) {
        Runnable flush = () -> result.complete(this);
        agent.spigot.manager.FoliaScheduler.runLater(plugin, COMMAND_OUTPUT_DELAY_TICKS, flush);
    }
}
