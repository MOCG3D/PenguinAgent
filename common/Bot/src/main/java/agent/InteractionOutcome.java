package agent;

/** QQ 消息按钮互动的回应结果：只有真正处理成功才回 0，其余情况回非零让客户端静默。 */
public enum InteractionOutcome {
    /** 已处理完成，客户端提示「操作成功」是恰当的 */
    HANDLED(0),

    /** 被拒绝（无权限、群不匹配、已过期等）或不属于本插件，客户端不要弹提示 */
    SILENT(1);

    public final int code;

    InteractionOutcome(int code) { this.code = code; }

    public int getCode() { return code; }

    /** 便于 handler 内部按语义取 code。 */
    public static int codeOf(boolean handled) { return handled ? HANDLED.code : SILENT.code; }
}
