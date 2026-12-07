package agent.events.commands;

import agent.HuHoBot;
import agent.chatlog.ChatLogBridge;
import agent.chatlog.ChatLogReply;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import java.util.regex.Pattern;

/** 服务器公共聊天的只读查询命令（图片渲染，可翻页），与「查在线」同一视觉语言。 */
public class ChatLogCommands extends CommandSupport {
    private static final Pattern PLAYER_PATTERN = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    public ChatLogCommands() { }

    @Commands(command = "聊天记录", describe = "查看服务器最近公共聊天（图片，可翻页）")
    public void recentChat(HuHoBot plugin, GroupMessageEvent event, String params) {
        Integer page = pageOrReply(plugin, event, params, "/聊天记录 [页码]");
        if (page == null) return;
        request(plugin, event, null, page);
    }

    @Commands(command = "玩家聊天", describe = "查看指定玩家最近的公共聊天（图片，可翻页）")
    public void playerChat(HuHoBot plugin, GroupMessageEvent event, String params) {
        String[] pieces = WHITESPACE.split(params.trim(), 2);
        String player = pieces.length > 0 ? pieces[0].trim() : "";
        if (!PLAYER_PATTERN.matcher(player).matches()) {
            reply(plugin, event, "用法：/玩家聊天 <玩家名> [页码]");
            return;
        }
        String rawPage = pieces.length > 1 ? pieces[1] : "";
        Integer page = pageOrReply(plugin, event, rawPage, "/玩家聊天 <玩家名> [页码]");
        if (page == null) return;
        request(plugin, event, player, page);
    }

    private Integer pageOrReply(HuHoBot plugin, GroupMessageEvent event, String raw, String usage) {
        String text = raw == null ? "" : raw.trim();
        Integer page = null;
        if (!text.isEmpty()) {
            try { page = Integer.parseInt(text); } catch (NumberFormatException ignored) { }
        } else {
            page = 1;
        }
        if (page == null || page < 1 || page > 999) {
            reply(plugin, event, "用法：" + usage);
            return null;
        }
        return page;
    }

    private void request(HuHoBot plugin, GroupMessageEvent event, String player, int page) {
        if (!ChatLogBridge.INSTANCE.available()) {
            reply(plugin, event, "当前服务端未启用聊天记录图片（platform=spigot 时可用）。");
            return;
        }
        final String filter = player;
        final HuHoBot pl = plugin;
        final GroupMessageEvent ev = event;
        boolean handled = ChatLogBridge.INSTANCE.handle(groupId(event), filter, page, new ChatLogReply() {
            @Override
            public void image(byte[] png, String caption) { replyWithImgBytes(pl, ev, caption, png); }

            @Override
            public void text(String message) { reply(pl, ev, message); }

            @Override
            public void busy() { reply(pl, ev, "查询太频繁，请稍后再试。"); }

            @Override
            public void outOfRange(int pageNo, int totalPages) {
                reply(pl, ev, "页码超出范围：当前共 " + totalPages + " 页。");
            }

            @Override
            public void failed(String message) {
                pl.log_warning("聊天记录图片失败: " + message);
                reply(pl, ev, "聊天记录生成失败，请稍后再试。");
            }
        });
        if (!handled) reply(plugin, event, "聊天记录功能未就绪，请稍后再试。");
    }
}
