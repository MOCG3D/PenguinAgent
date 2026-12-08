package agent.chatlog;

/** 平台注册的聊天记录图片渲染器。 */
public interface ChatLogHandler {
    boolean handle(String groupOpenId, String playerFilter, int page, ChatLogReply reply);
}
