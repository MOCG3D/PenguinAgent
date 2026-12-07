package agent.ai;

import agent.HuHoBot;
import agent.events.commands.CommandSupport;
import agent.events.commands.Commands;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;

/** AI Agent 指令：仅管理员可用，触发 AI 处理服务器管理任务（Java 手写版 1:1）。 */
public final class AgentCommands extends CommandSupport {

    public AgentCommands() { }

    @Commands(command = "agent", describe = "AI Agent 管理任务", onlyAdmin = true)
    public void agent(HuHoBot plugin, GroupMessageEvent event, String params) {
        AgentManager.INSTANCE.startAgent(plugin, event, params.trim());
    }

    @Commands(command = "newsession", describe = "清除 AI 会话上下文", onlyAdmin = true)
    public void newsession(HuHoBot plugin, GroupMessageEvent event, String params) {
        String groupOpenId = getGroupOpenId(event);
        String userId = getUserId(event);
        AgentManager.INSTANCE.clearSession(plugin, groupOpenId, userId);
        sendMessage(event, "✅ 会话上下文已清除，下次 /agent 将开始全新对话。");
    }

    @Commands(command = "stop", describe = "紧急停止 AI 任务", onlyAdmin = true)
    public void stopAgent(HuHoBot plugin, GroupMessageEvent event, String params) {
        String groupOpenId = getGroupOpenId(event);
        String userId = getUserId(event);
        AgentManager.INSTANCE.stopAgent(plugin, groupOpenId, userId);
        sendMessage(event, "⏹️ 已紧急停止所有 AI 任务");
    }

    // ------------------------------------------------------------ 上下文压缩

    @Commands(command = "压缩", describe = "把较早的 AI 对话压缩成摘要，保留最近若干条", onlyAdmin = true)
    public void compress(HuHoBot plugin, GroupMessageEvent event, String params) {
        AgentConfig config = plugin.getAgentConfig();
        if (config == null || !config.getUsable()) {
            reply(plugin, event, "AI Agent 未启用或未配置，无法压缩上下文");
            return;
        }
        AgentSession session = AgentManager.INSTANCE.findSession(groupId(event), userId(event));
        if (session == null) {
            reply(plugin, event, "你当前没有会话上下文，先用 /agent 发个任务再来压缩");
            return;
        }
        if (session.awaitingApproval != null) {
            reply(plugin, event, "当前会话正在等待审批，先处理完再压缩");
            return;
        }
        long beforeTokens = Math.max(session.lastPromptTokens,
            AgentContextManager.INSTANCE.estimateTokens(session.messages));
        reply(plugin, event, "⏳ 正在压缩上下文（当前约 " + beforeTokens + " token）…");
        plugin.submitAsync(() -> {
            AgentContextManager.INSTANCE.compress(plugin, session, config, message -> {
                plugin.replyMarkdown(event, message.startsWith("✅") ? message : "⚠️ " + message, null);
                return kotlin.Unit.INSTANCE;
            });
            int index = !session.messages.isEmpty() && "system".equals(session.messages.get(0).getString("role")) ? 1 : 0;
            String summary = index < session.messages.size() && session.messages.get(index).getString("content") != null
                ? session.messages.get(index).getString("content") : "";
            if (summary.startsWith(AgentContextManager.SUMMARY_MARK)) {
                plugin.replyMarkdown(event, AgentContextManager.INSTANCE.summaryCard(summary), null);
            }
        });
    }

    @Commands(command = "压缩token", describe = "查看或设置上下文压缩的目标 token 数", onlyAdmin = true)
    public void compressToken(HuHoBot plugin, GroupMessageEvent event, String params) {
        String argument = params.trim();
        if (argument.isEmpty()) {
            reply(plugin, event, "当前压缩目标：" + plugin.getAgentCompressTarget() + " token\n用法：/压缩token <数值>");
            return;
        }
        Integer value = parseIntOrNull(argument);
        if (value == null || value < 200) {
            reply(plugin, event, "请填写不小于 200 的整数");
            return;
        }
        if (!plugin.setAgentCompressTarget(value)) {
            reply(plugin, event, "写入配置失败，请查看控制台日志");
            return;
        }
        reply(plugin, event, "压缩目标已设为 " + value + " token");
        plugin.log_info("管理员 " + userId(event) + " 设置压缩目标为 " + value + " token");
    }

    @Commands(command = "压缩保留", describe = "查看或设置压缩时保留的最近消息条数", onlyAdmin = true)
    public void compressKeep(HuHoBot plugin, GroupMessageEvent event, String params) {
        String argument = params.trim();
        if (argument.isEmpty()) {
            reply(plugin, event, "当前压缩保留：" + plugin.getAgentCompressKeep() + " 条\n用法：/压缩保留 <条数>");
            return;
        }
        Integer value = parseIntOrNull(argument);
        if (value == null || value < 1) {
            reply(plugin, event, "请填写不小于 1 的整数");
            return;
        }
        if (!plugin.setAgentCompressKeep(value)) {
            reply(plugin, event, "写入配置失败，请查看控制台日志");
            return;
        }
        reply(plugin, event, "压缩时将保留最近 " + value + " 条消息");
        plugin.log_info("管理员 " + userId(event) + " 设置压缩保留 " + value + " 条");
    }

    @Commands(command = "删除信息", describe = "删除 AI 上下文中最早的消息", onlyAdmin = true)
    public void deleteMessages(HuHoBot plugin, GroupMessageEvent event, String params) {
        AgentSession session = AgentManager.INSTANCE.findSession(groupId(event), userId(event));
        if (session == null) {
            reply(plugin, event, "你当前没有会话上下文");
            return;
        }
        Integer count = parseIntOrNull(params.trim());
        int drop = count != null ? count : plugin.getAgentTruncateDrop();
        if (drop < 1) {
            reply(plugin, event, "请填写不小于 1 的整数");
            return;
        }
        int before = session.messages.size();
        long beforeTokens = Math.max(session.lastPromptTokens,
            AgentContextManager.INSTANCE.estimateTokens(session.messages));
        int removed = AgentContextManager.INSTANCE.dropOldest(session.messages, drop);
        if (removed <= 0) {
            reply(plugin, event, "上下文里已经没有可删除的消息了");
            return;
        }
        session.lastPromptTokens = 0;
        long afterTokens = AgentContextManager.INSTANCE.estimateTokens(session.messages);
        reply(plugin, event, "🗑️ 已删除最早的 " + removed + " 条消息\n"
            + "- 消息条数：" + before + " → " + session.messages.size() + "\n"
            + "- 估算 token：" + beforeTokens + " → " + afterTokens);
        plugin.log_info("管理员 " + userId(event) + " 删除上下文消息：messages=" + before
            + "->" + session.messages.size() + ", tokens≈" + beforeTokens + "->" + afterTokens);
    }

    private static String getGroupOpenId(GroupMessageEvent event) {
        if (event.getMetadata() != null) {
            String oid = event.getMetadata().getString("group_openid");
            if (oid != null) return oid;
        }
        if (event.getGroupOpenId() != null) return event.getGroupOpenId();
        return event.getGroupId();
    }

    private static String getUserId(GroupMessageEvent event) {
        if (event.getSender() != null && event.getSender().getOpenid() != null) return event.getSender().getOpenid();
        if (event.getSender() != null && event.getSender().getId() != null) return event.getSender().getId();
        return "";
    }

    private static Integer parseIntOrNull(String s) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return null; }
    }
}
