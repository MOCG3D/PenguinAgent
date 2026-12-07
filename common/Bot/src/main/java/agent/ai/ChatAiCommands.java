package agent.ai;

import agent.HuHoBot;
import agent.events.commands.CommandSupport;
import agent.events.commands.Commands;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import java.util.Map;

/** 聊天 AI 的群管理命令（Java 手写版）。 */
public final class ChatAiCommands extends CommandSupport {

    public ChatAiCommands() { }

    @Commands(command = "聊天清空", describe = "清除本群的聊天 AI 共享记录", onlyAdmin = true)
    public void clearChat(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        ChatAiManager.clear(groupId(event));
        sendMessage(event, "✅ 聊天 AI 记录已清空。");
    }

    @Commands(command = "聊天压缩", describe = "把本群较早的聊天 AI 记录压缩成摘要", onlyAdmin = true)
    public void compressChat(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        if (!plugin.getChatAiEnabled()) {
            reply(plugin, event, statusText(false, plugin.getLanguage(), countOf(event)));
            return;
        }
        reply(plugin, event, "正在压缩聊天记录…");
        plugin.submitAsync(() -> {
            String result = ChatAiManager.compress(plugin, groupId(event));
            agent.QClient.replyMarkdown(event, result, null);
        });
    }

    @Commands(command = "聊天状态", describe = "查看本群聊天 AI 状态")
    public void chatStatus(HuHoBot plugin, GroupMessageEvent event, String params) {
        boolean enabled = plugin.getChatAiEnabled();
        reply(plugin, event, statusText(enabled, plugin.getLanguage(), countOf(event)));
    }

    public static String statusText(boolean enabled, String language, int count) {
        String state = enabled ? "已启用" : "未启用";
        return "聊天 AI 状态：" + state + "（语言：" + language + "，上下文条数：" + count + "）";
    }

    private int countOf(GroupMessageEvent event) {
        return ChatAiManager.sizeOf(groupId(event));
    }
}
