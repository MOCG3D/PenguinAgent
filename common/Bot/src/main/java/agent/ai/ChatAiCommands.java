package agent.ai;

import agent.HuHoBot;
import agent.events.commands.CommandSupport;
import agent.events.commands.Commands;
import agent.messages.Messages;
import agent.tools.QqBotConsoleOutputFilter;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import java.util.Map;

/** 聊天 AI 的群管理命令（Java 手写版，原 Kotlin class 语义 1:1）。 */
public final class ChatAiCommands extends CommandSupport {

    public ChatAiCommands() { }

    @Commands(command = "聊天清空", describe = "清除本群的聊天 AI 共享记录", onlyAdmin = true)
    public void clearChat(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        ChatAiManager.INSTANCE.clear(groupId(event));
        sendMessage(event, Messages.INSTANCE.t("chat-ai.cleared"));
    }

    @Commands(command = "聊天压缩", describe = "把本群较早的聊天 AI 记录压缩成摘要", onlyAdmin = true)
    public void compressChat(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        if (!plugin.getChatAiEnabled()) {
            reply(plugin, event, statusText(false, plugin.getLanguage(), countOf(event)));
            return;
        }
        reply(plugin, event, Messages.INSTANCE.t("chat-ai.compressed") + "…");
        plugin.submitAsync(() -> {
            String result = ChatAiManager.INSTANCE.compress(plugin, groupId(event));
            agent.QClient.replyMarkdown(event, result, null);
        });
    }

    @Commands(command = "聊天状态", describe = "查看本群聊天 AI 状态")
    public void chatStatus(HuHoBot plugin, GroupMessageEvent event, String params) {
        boolean enabled = plugin.getChatAiEnabled();
        reply(plugin, event, statusText(enabled, plugin.getLanguage(), countOf(event)));
    }

    public static String statusText(boolean enabled, String language, int count) {
        String state = Messages.INSTANCE.t(enabled ? "chat-ai.enabled-on" : "chat-ai.enabled-off");
        // Accept both bundled named placeholders and older custom numbered translations.
        Map<String, Object> params = new java.util.LinkedHashMap<>();
        params.put("enabled", state);
        params.put("language", language);
        params.put("count", count);
        params.put("0", state);
        params.put("1", language);
        params.put("2", count);
        return Messages.INSTANCE.named("chat-ai.status", params);
    }

    private int countOf(GroupMessageEvent event) {
        return ChatAiManager.INSTANCE.sizeOf(groupId(event));
    }
}
