package agent.provider;

/** 聊天格式配置（原 KT data class）。 */
public final class ChatFormat {
    public final String fromGame;
    public final String fromGroup;
    public final boolean postChat;
    /** 游戏消息必须以此前缀开头才会转发；空字符串表示转发全部消息。 */
    public final String startWith;
    /** QQ Markdown 不支持颜色，转发前去掉 §/& 代码。 */
    public final boolean stripColourCodes;

    public ChatFormat(String fromGame, String fromGroup, boolean postChat, String startWith, boolean stripColourCodes) {
        this.fromGame = fromGame;
        this.fromGroup = fromGroup;
        this.postChat = postChat;
        this.startWith = startWith;
        this.stripColourCodes = stripColourCodes;
    }

    public ChatFormat(String fromGame, String fromGroup, boolean postChat, String startWith) {
        this(fromGame, fromGroup, postChat, startWith, true);
    }

    public String getFromGame() { return fromGame; }
    public String getFromGroup() { return fromGroup; }
    public boolean getPostChat() { return postChat; }
    public String getStartWith() { return startWith; }
    public boolean getStripColourCodes() { return stripColourCodes; }
}
