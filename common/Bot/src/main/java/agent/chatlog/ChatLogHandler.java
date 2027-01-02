package agent.chatlog;

/** 平台注册的聊天记录图片渲染器。 */
public interface ChatLogHandler {
    boolean handle(String groupOpenId, String playerFilter, int page, ChatLogReply reply);

    /**
     * 排除指定玩家后的聊天记录（「/聊天记录排除」）。
     * 默认返回 false 保持旧实现的源码/二进制兼容；未实现时命令会如实回答不支持。
     */
    default boolean handleExclude(String groupOpenId, java.util.List<String> excluded,
                                  int page, ChatLogReply reply) {
        return false;
    }

    /**
     * 正则筛选的聊天记录（「/聊天记录高级」）。
     * pattern 已由命令层校验与变量展开；matchTarget 为 "玩家名: 消息" 拼接文本。
     * 默认返回 false 保持旧实现兼容。
     */
    default boolean handleRegex(String groupOpenId, java.util.regex.Pattern pattern,
                                String patternLabel, int page, ChatLogReply reply) {
        return false;
    }
}
