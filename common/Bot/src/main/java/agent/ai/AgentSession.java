package agent.ai;

import agent.NicknameManager;
import com.alibaba.fastjson.JSONObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 一次 /agent 任务的会话状态（Java 手写版，原 Kotlin class 语义 1:1）。
 *
 * 会话负责保存与 AI 的对话历史、审批挂起状态等，一次 /agent 请求对应一个会话。
 */
public final class AgentSession {
    public final String sessionId;
    public final String groupOpenId;
    public final String requestUserId;
    public final String task;

    /** 与 AI 的多轮对话历史（role/content/tool_calls/tool_call_id）。 */
    public final List<JSONObject> messages = new ArrayList<>();

    /** Unprocessed calls survive asynchronous waits and approval pauses. Owned by runLoop. */
    public final Deque<JSONObject> pendingToolCalls = new ArrayDeque<>();
    public int stepsUsed = 0;
    public volatile boolean waiting = false;
    public volatile ScheduledFuture<?> pendingWait = null;
    public volatile JSONObject waitResult = null;
    public final AtomicBoolean resumeRequested = new AtomicBoolean(false);

    /** 会话是否已结束（AI 已给出最终答复）。 */
    public boolean finished = false;

    /** 紧急停止标记：设置后立即终止所有输出和 AI 处理。 */
    public volatile boolean stopped = false;

    /** 正在等待管理员审批的执行请求；null 表示没有待审批项。 */
    public PendingApproval awaitingApproval = null;

    /** 创建时间戳，用于超时清理。 */
    public final long createdAt = System.currentTimeMillis();

    /** 群成员映射：member_openid → 用户名。给 AI 喂 openid，但 QQ 显示用户名。 */
    public final Map<String, String> memberNames = new HashMap<>();

    /**
     * 最近一次调用时接口报告的上下文 token 数。
     *
     * 比本地估算准，压缩前用它判断上下文到底有多大；接口没返回 usage 时保持 0。
     */
    public volatile int lastPromptTokens = 0;

    /** WebUI 网页指挥会话：输出写入 webOutput 而非 QQ 群；命令执行需审批时直接拒绝。 */
    public final boolean webOnly;
    /** 网页指挥会话的输出缓冲（供 WebUI 轮询读取）。 */
    public final List<String> webOutput = new ArrayList<>();

    private final AtomicBoolean running = new AtomicBoolean(false);

    public AgentSession(String sessionId, String groupOpenId, String requestUserId, String task) {
        this(sessionId, groupOpenId, requestUserId, task, false);
    }

    public AgentSession(String sessionId, String groupOpenId, String requestUserId, String task, boolean webOnly) {
        this.webOnly = webOnly;
        this.sessionId = sessionId;
        this.groupOpenId = groupOpenId;
        this.requestUserId = requestUserId;
        this.task = task;
    }

    /** 根据 member_openid 返回用户名；优先从 NicknameManager 查找，未知时原样返回 openid。 */
    public String displayName(String openId) {
        String name = memberNames.get(openId);
        if (name != null) return name;
        String nick = NicknameManager.getNickname(openId);
        return nick != null ? nick : openId;
    }

    /** 独占本会话；已有 runLoop 在跑时返回 false。 */
    public boolean tryBeginRun() {
        return running.compareAndSet(false, true);
    }

    /** 释放独占，必须与 tryBeginRun 配对（放在 finally 里）。 */
    public void endRun() {
        running.set(false);
    }

    /** 当前是否有 runLoop 在执行。 */
    public boolean isRunning() {
        return running.get();
    }

    public String getSessionId() { return sessionId; }
    public String getGroupOpenId() { return groupOpenId; }
    public String getRequestUserId() { return requestUserId; }
    public String getTask() { return task; }

    /** 一次待管理员审批的执行请求。支持服务器命令和 QQ 群管理工具。 */
    public static final class PendingApproval {
        public final String approvalId;
        public final String toolCallId;
        public final String command;
        public final String toolName;
        public final JSONObject query;

        /** 审批卡片消息 ID，点击或超时后用于立即撤回。 */
        public volatile String messageId = null;

        public PendingApproval(String approvalId, String toolCallId, String command) {
            this(approvalId, toolCallId, command, "", null);
        }

        public PendingApproval(String approvalId, String toolCallId, String command,
                               String toolName, JSONObject query) {
            this.approvalId = approvalId;
            this.toolCallId = toolCallId;
            this.command = command;
            this.toolName = toolName == null ? "" : toolName;
            this.query = query;
        }

        /** 是否为 QQ 群管理工具调用（而非服务器命令）。 */
        public boolean isTool() {
            return !toolName.isEmpty();
        }

        public String getApprovalId() { return approvalId; }
        public String getToolCallId() { return toolCallId; }
        public String getCommand() { return command; }
        public String getToolName() { return toolName; }
        public JSONObject getQuery() { return query; }
    }
}
