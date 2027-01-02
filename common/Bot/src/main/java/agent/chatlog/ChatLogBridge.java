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

    /** 「/聊天记录排除」：排除多名玩家（旧实现返回 false，命令层会如实提示）。 */
    public static boolean handleExclude(String groupOpenId, java.util.List<String> excluded,
                                        int page, ChatLogReply reply) {
        ChatLogHandler active = handler;
        if (active == null) return false;
        try {
            return active.handleExclude(groupOpenId, excluded, page, reply);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 「/聊天记录高级」：正则筛选（旧实现返回 false）。 */
    public static boolean handleRegex(String groupOpenId, java.util.regex.Pattern pattern,
                                      String patternLabel, int page, ChatLogReply reply) {
        ChatLogHandler active = handler;
        if (active == null) return false;
        try {
            return active.handleRegex(groupOpenId, pattern, patternLabel, page, reply);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
