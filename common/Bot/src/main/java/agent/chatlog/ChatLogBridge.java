package agent.chatlog;

/** Platform bridge for recent public-chat images; absent handlers make commands answer honestly. */
public final class ChatLogBridge {
    public static volatile ChatLogHandler handler;

    private ChatLogBridge() { }

    public static ChatLogHandler getHandler() { return handler; }

    public static void setHandler(ChatLogHandler value) { handler = value; }

    public static boolean available() { return handler != null; }

    public static boolean handle(String groupOpenId, String playerFilter, int page, ChatLogReply reply) {
        ChatLogHandler active = handler;
        if (active == null) return false;
        try {
            return active.handle(groupOpenId, playerFilter, page, reply);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
