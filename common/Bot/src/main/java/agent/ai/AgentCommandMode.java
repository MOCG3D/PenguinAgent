package agent.ai;

/** AI Agent 命令执行模式（原 KT enum 1:1）。 */
public enum AgentCommandMode {
    /** 自动执行：AI 执行命令无需审批，只推送思考/输出/工具调用信息 */
    AUTO("auto"),
    /** 手动审批：AI 执行命令前必须由管理员在 QQ 按钮卡片上点击同意（默认） */
    MANUAL("manual"),
    /**
     * AI 审批：每次执行前用一个"完全干净的对话"做安全审查，审批对话用完即弃。
     */
    AI("ai");

    public final String value;

    AgentCommandMode(String value) { this.value = value; }

    /** 从配置字符串解析，忽略大小写，解析失败返回 null */
    public static AgentCommandMode from(String value) {
        if (value == null) return null;
        for (AgentCommandMode m : values()) {
            if (m.value.equalsIgnoreCase(value)) return m;
        }
        return null;
    }
}
