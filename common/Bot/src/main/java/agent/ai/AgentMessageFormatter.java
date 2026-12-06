package agent.ai;

/**
 * AI Agent 各类消息的 QQ 群 Markdown 美化（Java 手写版，原 Kotlin object 语义 1:1）。
 *
 * QQ 群自定义 Markdown 支持标题、加粗、行内代码、代码块、引用、列表等语法，
 * 这里统一生成 [获取] / [执行] 两类卡片样式。
 */
public final class AgentMessageFormatter {
    private static final String HEADER = "## 🤖 AI 助手";

    private AgentMessageFormatter() { }

    /** AI 的思考过程。 */
    public static String thinking(String content) { return block("思考", content); }

    /** AI 对用户/工具结果的回复。 */
    public static String reply(String content) { return block("回复", content); }

    /** AI 请求执行命令的审批卡片（带同意/拒绝按钮）。 */
    public static String approvalCard(String command) {
        String safeCommand = escapeCommand(command);
        return (HEADER + "\n\n"
            + "**[执行]** 执行命令：`" + safeCommand + "`\n\n"
            + "> 该操作需要管理员审批，请点击下方按钮确认。").replaceAll("\\s+$", "");
    }

    /** 命令已自动执行/审批通过后的执行结果卡片。 */
    public static String executedCard(String command, String output) {
        String safeCommand = escapeCommand(command);
        StringBuilder sb = new StringBuilder();
        sb.append(HEADER).append("\n\n");
        sb.append("**[执行]** 已执行命令：`").append(safeCommand).append("`\n");
        if (!output.trim().isEmpty()) {
            sb.append("\n**输出：**\n\n").append(codeBlock(output)).append("\n");
        }
        return sb.toString().replaceAll("\\s+$", "");
    }

    /** 获取类操作的详情卡片。 */
    public static String fetchCard(String title, String content) {
        StringBuilder sb = new StringBuilder();
        sb.append(HEADER).append("\n\n");
        sb.append("**[获取]** ").append(title).append("\n");
        if (!content.trim().isEmpty()) {
            sb.append("\n").append(codeBlock(content)).append("\n");
        }
        return sb.toString().replaceAll("\\s+$", "");
    }

    /** 审批结果通知。 */
    public static String approvedNotice(String byWho) {
        return block("审批", "命令已获管理员 **" + byWho + "** 批准，正在执行。");
    }

    /** 审批被拒绝通知。 */
    public static String rejectedNotice(String byWho) {
        return block("审批", "命令被管理员 **" + byWho + "** 拒绝，已停止执行。");
    }

    /** 审批超时自动拒绝通知。 */
    public static String approvalTimeoutNotice() {
        return block("审批", "30 秒内未处理，操作已自动拒绝。");
    }

    /** 无审批权限提示。 */
    public static String noPermissionNotice() {
        return block("审批", "只有本群管理员或群主才能进行审批操作。");
    }

    /** 任务结束提示。 */
    public static String taskFinished() { return block("完成", "本次任务已处理完毕。"); }

    /** AI 接口出错的提示。 */
    public static String error(String message) { return block("错误", "AI 调用失败：" + message); }

    /** 正在加载 SKILL 的提示。 */
    public static String skillLoading(String skillName) {
        return block("SKILL", "正在加载 **" + skillName + "** SKILL…");
    }

    private static String block(String tag, String content) {
        return (HEADER + "\n\n**[" + tag + "]** " + content.trim()).replaceAll("\\s+$", "");
    }

    private static String escapeCommand(String command) {
        String trimmed = command.trim().replace("`", "'");
        return trimmed.length() > 200 ? trimmed.substring(0, 200) : trimmed;
    }

    private static String codeBlock(String content) {
        String escaped = content.trim().replace("```", "` ` `");
        return "```\n" + escaped + "\n```";
    }
}
