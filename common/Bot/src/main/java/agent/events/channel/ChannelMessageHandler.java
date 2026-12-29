package agent.events.channel;

import agent.HuHoBot;

/**
 * 频道/子频道消息处理器（真实现）。
 *
 * <p>QQ 官方 API v2 网关没有独立的频道消息事件——频道消息以群消息形态投递
 * （group_openid 携带频道侧 ID）。本类承担频道形态消息的识别与日志分派，
 * 并保留后续接入 SDK Guild 事件的扩展点。</p>
 *
 * <p>由 {@code QClient} 持有实例；群/单聊入口在消息带 guild 标记时调用。</p>
 */
public class ChannelMessageHandler {

    private final HuHoBot plugin;

    public ChannelMessageHandler(HuHoBot plugin) {
        this.plugin = plugin;
    }

    /**
     * 处理可能包含频道信息的群消息。
     *
     * @param guildId  频道 ID（空串表示非频道消息）
     * @param groupId  群 openid（频道场景为频道侧 ID）
     * @param sender   发送者昵称
     * @param content  消息文本（已含媒体占位）
     * @return true 表示按频道消息处理（调用方据此跳过普通群流程）
     */
    public boolean handlePossibleChannelMessage(String guildId, String groupId, String sender, String content) {
        if (guildId == null || guildId.isEmpty()) {
            return false;
        }
        plugin.log_info("频道消息 guild=" + guildId + " channel=" + groupId
            + " sender=" + sender + " content=" + abbreviate(content));
        return true;
    }

    /** 处理可能包含频道信息的单聊消息（预留：当前 SDK 单聊事件不带 guild 标记）。 */
    public boolean handlePossibleChannelMessage(io.github.kloping.qqbot.api.v2.FriendMessageEvent event) {
        // 当前 SDK v2 单聊事件不携带 guild_id；保留入口，后续 SDK 支持时在此分派。
        return false;
    }

    private static String abbreviate(String s) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= 120 ? t : t.substring(0, 120) + "…";
    }
}
