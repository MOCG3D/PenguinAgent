package agent.ai;

/**
 * Agent 上下文（对话历史）的管理配置（原 KT data class 1:1）。
 *
 * 对话历史默认只按条数裁剪，一条服务器日志就可能上万字符，实际体积很容易撑爆模型上下文窗口，
 * 因此这里改成按 token 数管理：压缩把中间的历史换成一份摘要，截断直接丢掉最早的消息。
 */
public final class AgentContextConfig {
    /** 压缩后的目标 token 数，同时作为压缩结果的校验上限 */
    public final int compressTarget;
    /** 压缩时原样保留的最近消息条数 */
    public final int compressKeep;
    /** 压缩用的提示词，留空则用 AgentPrompts.CONTEXT_COMPRESS */
    public final String compressPrompt;
    /** /删除信息 默认删除的条数 */
    public final int truncateDrop;

    public AgentContextConfig(int compressTarget, int compressKeep, String compressPrompt, int truncateDrop) {
        this.compressTarget = compressTarget;
        this.compressKeep = compressKeep;
        this.compressPrompt = compressPrompt;
        this.truncateDrop = truncateDrop;
    }

    public int getCompressTarget() { return compressTarget; }
    public int getCompressKeep() { return compressKeep; }
    public String getCompressPrompt() { return compressPrompt; }
    public int getTruncateDrop() { return truncateDrop; }
}
