package agent.chatlog;

/** 聊天记录图片回调。实现方负责发送消息。 */
public interface ChatLogReply {
    void image(byte[] png, String caption);

    void text(String message);

    void busy();

    void outOfRange(int page, int totalPages);

    void failed(String message);
}
