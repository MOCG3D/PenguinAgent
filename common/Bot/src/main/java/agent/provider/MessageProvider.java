package agent.provider;

import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import io.github.kloping.qqbot.entities.ex.Keyboard;

/** 平台消息通道接口（原 KT interface 语义 1:1）。 */
public interface MessageProvider {

    void broadcastMessage(String msg);

    /** 广播消息，同时对 highlightedPlayers 中的在线玩家播放提示音。 */
    default void broadcastMessage(String msg, java.util.List<String> highlightedPlayers) {
        broadcastMessage(msg);
    }

    /** QQ 群消息收到后的平台回调，返回 true 表示阻止后续全量聊天转发。 */
    default boolean onBotReceivedGroupMessage(GroupMessageEvent event, int messageSequence) {
        return false;
    }

    /** 命中平台注册的自定义命令时回调，返回 true 表示阻止后续全量聊天转发。 */
    default boolean onBotCommand(GroupMessageEvent event, int messageSequence) {
        return false;
    }

    /** 向配置中的所有 QQ 群发送普通文本。 */
    void sendText(String text);

    /** 向配置中的所有 QQ 群发送自定义 Markdown，可选附带消息键盘。 */
    default void sendMarkdown(String markdownContent, Keyboard keyboard) {
        throw new UnsupportedOperationException();
    }

    default void sendMarkdown(String markdownContent) {
        sendMarkdown(markdownContent, null);
    }

    /** 向指定 QQ 群发送自定义 Markdown；返回消息 ID，失败时为 null。 */
    default String sendMarkdownToGroup(String groupOpenId, String markdownContent, Keyboard keyboard) {
        throw new UnsupportedOperationException();
    }

    default String sendMarkdownToGroup(String groupOpenId, String markdownContent) {
        return sendMarkdownToGroup(groupOpenId, markdownContent, null);
    }

    /** 回复指定的 QQ 群消息，发送普通文本。 */
    boolean replyText(GroupMessageEvent event, String text);

    /** 回复指定的 QQ 群消息，发送自定义 Markdown，可选附带消息键盘。 */
    default boolean replyMarkdown(GroupMessageEvent event, String markdownContent, Keyboard keyboard) {
        throw new UnsupportedOperationException();
    }

    default boolean replyMarkdown(GroupMessageEvent event, String markdownContent) {
        return replyMarkdown(event, markdownContent, null);
    }

    /** 回复指定的 QQ 群消息，同时发送文本和网络图片。 */
    boolean replyWithImg(GroupMessageEvent event, String text, String imgUrl);
}
