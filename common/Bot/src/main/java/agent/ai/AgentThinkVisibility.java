package agent.ai;

/** 思考过程的展示方式（原 KT enum 1:1）。 */
public enum AgentThinkVisibility {
    /** 只写日志，不在群里发（默认，避免刷屏） */
    LOG("log", "日志"),
    /** 只发到 QQ 群 */
    GROUP("group", "群"),
    /** 日志与群都发 */
    BOTH("both", "都发");

    public final String key;
    public final String label;

    AgentThinkVisibility(String key, String label) {
        this.key = key;
        this.label = label;
    }

    /** 解析配置值或群里的写法；无法识别时返回 null。 */
    public static AgentThinkVisibility from(String value) {
        String text = value == null ? "" : value.trim().toLowerCase();
        if (text.isEmpty()) return null;
        for (AgentThinkVisibility v : values()) {
            if (v.key.equals(text) || v.label.equals(value == null ? "" : value.trim())
                    || v.name().toLowerCase().equals(text)) {
                return v;
            }
        }
        return null;
    }
}
