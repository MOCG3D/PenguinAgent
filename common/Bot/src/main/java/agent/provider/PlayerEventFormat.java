package agent.provider;

/** 玩家进退服/死亡播报格式（原 KT data class）。 */
public final class PlayerEventFormat {
    public final boolean joinEnabled;
    public final String joinFormat;
    public final boolean quitEnabled;
    public final String quitFormat;
    /** 是否忽略平台事件的隐藏、取消或登录状态判断，始终转发进退服事件。 */
    public final boolean alwaysForward;
    /** 是否把玩家死亡播报到 QQ 群。 */
    public final boolean deathEnabled;
    /** 死亡播报格式，可用 {name}、{player}、{server}、{platform}、{killer}、{message}。 */
    public final String deathFormat;
    /** 采用其它死亡信息插件写入事件的文本；关闭时使用内置中文描述。 */
    public final boolean usePluginMessage;
    /** 进退服/死亡播报聚合窗口秒数；<=0 表示关闭聚合，逐条即时发送。 */
    public final int broadcastAggregateWindowSeconds;
    /** 聚合单条消息最多合并的播报行数，超出立即冲刷。 */
    public final int broadcastAggregateMaxLines;

    public PlayerEventFormat(boolean joinEnabled, String joinFormat, boolean quitEnabled, String quitFormat,
                             boolean alwaysForward, boolean deathEnabled, String deathFormat, boolean usePluginMessage) {
        this(joinEnabled, joinFormat, quitEnabled, quitFormat, alwaysForward, deathEnabled, deathFormat,
            usePluginMessage, 5, 10);
    }

    public PlayerEventFormat(boolean joinEnabled, String joinFormat, boolean quitEnabled, String quitFormat,
                             boolean alwaysForward, boolean deathEnabled, String deathFormat, boolean usePluginMessage,
                             int broadcastAggregateWindowSeconds, int broadcastAggregateMaxLines) {
        this.joinEnabled = joinEnabled;
        this.joinFormat = joinFormat;
        this.quitEnabled = quitEnabled;
        this.quitFormat = quitFormat;
        this.alwaysForward = alwaysForward;
        this.deathEnabled = deathEnabled;
        this.deathFormat = deathFormat;
        this.usePluginMessage = usePluginMessage;
        this.broadcastAggregateWindowSeconds = broadcastAggregateWindowSeconds;
        this.broadcastAggregateMaxLines = broadcastAggregateMaxLines;
    }

    public PlayerEventFormat(boolean joinEnabled, String joinFormat, boolean quitEnabled, String quitFormat) {
        this(joinEnabled, joinFormat, quitEnabled, quitFormat, false, false, "[游戏] {name} {message}", false);
    }

    public PlayerEventFormat(boolean joinEnabled, String joinFormat, boolean quitEnabled, String quitFormat,
                             boolean alwaysForward, boolean deathEnabled, String deathFormat) {
        this(joinEnabled, joinFormat, quitEnabled, quitFormat, alwaysForward, deathEnabled, deathFormat, false);
    }

    public boolean getJoinEnabled() { return joinEnabled; }
    public String getJoinFormat() { return joinFormat; }
    public boolean getQuitEnabled() { return quitEnabled; }
    public String getQuitFormat() { return quitFormat; }
    public boolean getAlwaysForward() { return alwaysForward; }
    public boolean getDeathEnabled() { return deathEnabled; }
    public String getDeathFormat() { return deathFormat; }
    public boolean getUsePluginMessage() { return usePluginMessage; }
    public int getBroadcastAggregateWindowSeconds() { return broadcastAggregateWindowSeconds; }
    public int getBroadcastAggregateMaxLines() { return broadcastAggregateMaxLines; }
}
