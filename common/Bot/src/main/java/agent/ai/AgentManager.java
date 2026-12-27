package agent.ai;

import agent.HuHoBot;
import agent.provider.BotShared;
import agent.InteractionOutcome;
import agent.QClient;
import agent.storage.WebUIConfigStore;
import agent.events.commands.CommandBlacklistGuard;
import agent.state.CommandRepositories;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import io.github.kloping.qqbot.entities.ex.Keyboard;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * AI Agent 编排器：管理 /agent 会话、驱动 AI function calling 循环，
 * 并在手动审批模式下通过 QQ 按钮卡片请求管理员审批命令执行。
 * （Java 手写版，原 Kotlin object 语义 1:1）
 */
public final class AgentManager {

    private static final String ACTION_PREFIX = "huhobot:agent:";
    private static final long EXECUTE_TIMEOUT_SECONDS = 15L;
    private static final long APPROVAL_TIMEOUT_SECONDS = 30L;

    private static final java.util.concurrent.ScheduledExecutorService APPROVAL_SCHEDULER =
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread t = new Thread(runnable, "Penguin-Agent-Approval");
            t.setDaemon(true);
            return t;
        });

    /** 对话上下文窗口：始终保留首条 system 与最近 39 条消息。 */
    private static final int MAX_CONTEXT_MESSAGES = 40;

    /** QQ 群 Markdown 单条消息的安全长度上限。 */
    private static final int MAX_MESSAGE_CHARS = 3000;

    /** 深度思考等级可选值。 */
    private static final String[] THINK_LEVELS = {"none", "minimal", "low", "medium", "high", "xhigh", "max"};

    private static final Map<String, AgentSession> SESSIONS = new ConcurrentHashMap<>();

    /** WebUI 网页指挥会话（独立于 QQ 群会话；输出写 session.webOutput）。 */
    private static final Map<String, AgentSession> WEB_SESSIONS = new ConcurrentHashMap<>();

    private static volatile boolean PLATFORM_ROLE_API_DISABLED = false;

    private static final Pattern FORMAT_SECTION = Pattern.compile("§.");
    private static final Pattern FORMAT_AMP = Pattern.compile("&[0-9a-fk-orA-FK-OR]");
    private static final Pattern FORMAT_ANSI = Pattern.compile("\u001b\\[[0-9;]*m");

    private AgentManager() { }

    // ---------------------------------------------------------------- 命令入口

    /** 处理 /agent 命令，启动一个 AI 会话。 */
    public static void startAgent(HuHoBot plugin, GroupMessageEvent event, String task) {
        AgentConfig config = plugin.getAgentConfig();
        if (config == null || !config.getUsable()) {
            sendGroupMessage(event, "AI Agent 未启用或未配置，请检查配置中的 agent 部分（enabled、base-url、api-key、model）");
            return;
        }
        if (task == null || task.trim().isEmpty()) {
            sendGroupMessage(event, "用法：/agent <任务描述>");
            return;
        }

        String groupOpenId = groupIdOf(event);
        String requestUserId = senderOpenIdOf(event);
        if (!AiAccess.allow(plugin.getAgentWhitelist(), plugin.getAgentBlacklist(), requestUserId, groupOpenId)) {
            return;
        }
        TtsManager.beginTurn(groupOpenId);

        String mentionMap = buildMentionMap(event);
        String fullTask;
        if (!mentionMap.isEmpty()) {
            fullTask = ("[提及用户映射 - 直接使用下面的 member_openid 调用工具，不要调用 get_group_members]\n"
                + mentionMap + "\n任务：" + task).trim();
        } else {
            fullTask = task.trim();
        }

        String enrichedTask = fullTask;
        if (config.memoryGraphEnabled && config.memoryGraphInject > 0) {
            try {
                List<MemoryGraph.Node> related = MemoryTools.graph(plugin, config.memoryGraphBank)
                    .relevant(fullTask, Math.min(Math.max(config.memoryGraphInject, 1), 20));
                if (!related.isEmpty()) {
                    StringBuilder sb = new StringBuilder("[相关记忆]\n");
                    for (MemoryGraph.Node item : related) {
                        String body = item.body != null && item.body.length() > 200 ? item.body.substring(0, 200) : item.body;
                        sb.append("- (").append(item.id).append(") ").append(item.title).append("：").append(body).append("\n");
                    }
                    enrichedTask = sb.append("\n任务：").append(fullTask).toString();
                }
            } catch (Throwable ignored) { }
        }

        AgentSession existing = null;
        for (AgentSession s : SESSIONS.values()) {
            if (s.requestUserId.equals(requestUserId) && s.groupOpenId.equals(groupOpenId) && s.awaitingApproval == null) {
                existing = s;
                break;
            }
        }
        if (existing != null && (existing.isRunning() || existing.waiting)) {
            sendGroupMessage(event, "上一个任务还在执行中，请等它结束，或用 /stop 停止后再发起新任务");
            return;
        }

        AgentSession session;
        boolean isNewSession;
        if (existing != null) {
            session = existing;
            isNewSession = false;
            session.finished = false;
            session.stepsUsed = 0;
            session.stopped = false;
            session.memberNames.putAll(mentionMapValues(event));
            session.messages.add(userMessage("请帮我：" + AiContentGuard.maskInbound(plugin, enrichedTask)));
        } else {
            session = new AgentSession(UUID.randomUUID().toString(), groupOpenId, requestUserId, enrichedTask);
            session.memberNames.putAll(mentionMapValues(event));
            SESSIONS.put(session.sessionId, session);
            isNewSession = true;
            if (isNewSession) {
                String guide = loadCommandGuide();
                String base = config.systemPrompt != null && !config.systemPrompt.trim().isEmpty()
                    ? config.systemPrompt
                    : "你是部署在 Minecraft 服务器管理机器人中的 AI 助手。你通过调用工具帮助管理员完成服务器管理任务。";
                StringBuilder sys = new StringBuilder(base).append("\n服务器信息：\n")
                    .append("- 平台：").append(plugin.getPlatform()).append("\n")
                    .append("- 服务器版本：").append(plugin.getServerVersion()).append("\n")
                    .append("- 机器人插件版本：").append(plugin.getPluginVersion()).append("\n")
                    .append("规则：\n")
                    .append("1. 只调用与当前任务相关的工具，不要滥用工具。\n")
                    .append("2. read_server_logs 仅在排查错误时调用。\n")
                    .append("3. 执行服务器命令必须用 run_command 工具。\n")
                    .append("4. 生成涉及物品数据的命令前必须先 load_skill。\n")
                    .append("5. 命令帮助中的权限名仅用于说明。\n")
                    .append("6. 所有回复使用中文。\n")
                    .append("7. QQ 群管理操作已自动绑定当前群 group_openid。")
                    .append("禁止询问 group_openid 或 member_openid。\n")
                    .append(AGENT_SELF_GUARD_PROMPT);
                if (AgentProTools.available(plugin)) sys.append(AgentProTools.promptLine());
                if (!guide.isEmpty()) sys.append("\n\n以下是 Minecraft 命令语法速查：\n").append(guide);
                session.messages.add(systemMessage(sys.toString()));
                session.messages.add(userMessage("请帮我：" + AiContentGuard.maskInbound(plugin, enrichedTask)));
            }
        }

        sendGroupMessage(event, "已收到任务，AI 助手开始处理…");
        final AgentSession fs = session;
        final AgentConfig fc = config;
        plugin.submitAsync(() -> runLoop(plugin, fs, fc));
    }

    private static String groupIdOf(GroupMessageEvent event) {
        try {
            if (event.getMetadata() != null && event.getMetadata().getString("group_openid") != null) {
                return event.getMetadata().getString("group_openid");
            }
        } catch (Throwable ignored) { }
        try {
            if (event.getGroupOpenId() != null) return event.getGroupOpenId();
        } catch (Throwable ignored) { }
        try { return event.getGroupId(); } catch (Throwable ignored) { }
        return "";
    }

    private static String senderOpenIdOf(GroupMessageEvent event) {
        try {
            if (event.getSender() != null) {
                if (event.getSender().getOpenid() != null) return event.getSender().getOpenid();
                if (event.getSender().getId() != null) return event.getSender().getId();
            }
        } catch (Throwable ignored) { }
        return "";
    }

    /** 从事件原始 JSON 提取 @提及的 openid→用户名 映射（跳过机器人自己）。 */
    private static String buildMentionMap(GroupMessageEvent event) {
        StringBuilder sb = new StringBuilder();
        JSONArray mentions = metadataMentions(event);
        if (mentions == null) return "";
        for (int i = 0; i < mentions.size(); i++) {
            JSONObject m = mentions.getJSONObject(i);
            if (m == null) continue;
            if (m.getBoolean("is_you") == Boolean.TRUE) continue;
            String name = m.getString("username");
            String openId = m.getString("member_openid");
            if (name == null || openId == null) continue;
            sb.append(name).append(" → member_openid: ").append(openId).append("\n");
        }
        return sb.toString().trim();
    }

    private static Map<String, String> mentionMapValues(GroupMessageEvent event) {
        Map<String, String> result = new java.util.HashMap<>();
        JSONArray mentions = metadataMentions(event);
        if (mentions == null) return result;
        for (int i = 0; i < mentions.size(); i++) {
            JSONObject m = mentions.getJSONObject(i);
            if (m == null) continue;
            if (m.getBoolean("is_you") == Boolean.TRUE) continue;
            String name = m.getString("username");
            String openId = m.getString("member_openid");
            if (name != null && openId != null) result.put(openId, name);
        }
        return result;
    }

    private static JSONArray metadataMentions(GroupMessageEvent event) {
        try {
            JSONObject metadata = event.getMetadata();
            return metadata != null ? metadata.getJSONArray("mentions") : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // ---------------------------------------------------------------- AI 循环

    private static void runLoop(HuHoBot plugin, AgentSession session, AgentConfig config) {
        if (session.finished) return;
        if (!session.tryBeginRun()) {
            plugin.log_warning("Agent 会话已在执行中，忽略重复的 runLoop：" + session.sessionId);
            return;
        }
        try {
            session.waiting = false;
            if (session.waitResult != null) {
                session.messages.add(session.waitResult);
                session.waitResult = null;
            }
            runLoopBody(plugin, session, config);
        } finally {
            if (session.stopped) cancelOutstandingCalls(session);
            session.endRun();
            drainResume(plugin, session, config);
        }
    }

    private static void drainResume(HuHoBot plugin, AgentSession session, AgentConfig config) {
        if (session.isRunning() || session.stopped || session.finished) return;
        if (session.resumeRequested.compareAndSet(true, false)) {
            plugin.submitAsync(() -> runLoop(plugin, session, config));
        }
    }

    private static void runLoopBody(HuHoBot plugin, AgentSession session, AgentConfig config) {
        AgentApiClient client;
        if (config.getEffectiveThink()) {
            client = new AgentApiClient(config.baseUrl, config.apiKey, config.model, config.thinkLevel, config.thinkParam,
                config.maxTokens, config.timeoutSeconds, config.extraHeaders, config.endpointChain(), null, config.getWireApi());
        } else {
            client = new AgentApiClient(config.baseUrl, config.apiKey, config.model, "", "",
                config.maxTokens, config.timeoutSeconds, config.extraHeaders, config.endpointChain(), null, config.getWireApi());
        }
        MediaPipeline.Config mediaConfig = MediaPipeline.fromProvider(plugin);
        JSONArray allTools = AgentTools.buildTools();
        if (config.memoryGraphEnabled) allTools.addAll(MemoryTools.definitions());
        if (mediaConfig.getImageReady() || mediaConfig.getOcrReady()) allTools.addAll(MediaTools.definitions());
        // 群上下文工具：聊天历史/语音转写/图片查看（只读，Agent 与聊天 AI 共用）
        allTools.addAll(agent.ai.GroupContextTools.definitions());
        // 创作工具：函数绘图/SVG（Agent 也有）
        allTools.addAll(agent.ai.CreativeTools.definitions());
        // 群管审查+自动群报（Agent 总是有）
        allTools.addAll(agent.ai.GroupAuditTools.definitions());
        agent.ai.AgentProTools.HuHoBotLike proLike = agent.ai.AgentProTools.like(plugin);
        boolean agentPro = agent.ai.AgentProTools.available(proLike);
        agent.ai.ExtensionBridge proBridge = agentPro ? proLike.getExtensionBridge() : null;
        if (agentPro) allTools.addAll(agent.ai.AgentProTools.definitions());
        JSONArray tools = filterAllowedTools(allTools, config.allowedTools);

        while (true) {
            if (session.stopped) {
                sendToGroup(plugin, session, "⏹️ 任务已紧急停止");
                finish(session);
                return;
            }
            if (session.pendingToolCalls.isEmpty()) {
                session.stepsUsed++;
                if (session.stepsUsed > config.maxSteps) {
                    sendToGroup(plugin, session, AgentMessageFormatter.error("已达到本次任务的 " + config.maxSteps + " 步上限，任务已中止"));
                    finish(session);
                    return;
                }
                AgentApiClient.AgentChatResult result;
                // 网络抖动重试：proot 沙盒连接易被掐，自动重试最多 2 次
                Throwable lastErr = null;
                result = null;
                for (int retry = 0; retry < 3; retry++) {
                    try {
                        result = client.chat(prepareMessages(session, config), tools);
                        lastErr = null;
                        break;
                    } catch (Throwable error) {
                        lastErr = error;
                        if (retry < 2) {
                            plugin.log_info("Agent AI 请求网络失败，3s 后重试(" + (retry + 1) + "/2): " + error.getMessage());
                            try { Thread.sleep(3000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                        }
                    }
                }
                if (lastErr != null || result == null) {
                    plugin.log_error("Agent AI 调用失败（已重试）: " + (lastErr != null ? lastErr.getMessage() : "空结果"));
                    sendToGroup(plugin, session, AgentMessageFormatter.error(lastErr != null && lastErr.getMessage() != null ? lastErr.getMessage() : "未知错误"));
                    finish(session);
                    return;
                }
                if (client.thinkingWarning != null) plugin.log_info("Agent 思考参数提示：" + client.thinkingWarning);
                if (result.usage != null) session.lastPromptTokens = result.usage.promptTokens;
                plugin.log_info("Agent 诊断: think=" + config.think + " guide=" + config.thinkGuide
                    + " vis=" + config.thinkVisibility + " tools=" + (result.toolCalls != null ? result.toolCalls.size() : 0));

                String reasoning = result.reasoning != null ? result.reasoning.trim() : "";
                if (!reasoning.isEmpty()) {
                    if (config.thinkVisibility == AgentThinkVisibility.LOG) {
                        plugin.log_info("Agent 思考过程（仅日志）：\n" + reasoning);
                    } else if (config.thinkVisibility == AgentThinkVisibility.GROUP) {
                        sendToGroup(plugin, session, AgentMessageFormatter.thinking(reasoning));
                    } else {
                        plugin.log_info("Agent 思考过程（仅日志）：\n" + reasoning);
                        sendToGroup(plugin, session, AgentMessageFormatter.thinking(reasoning));
                    }
                }

                JSONArray toolCalls = result.toolCalls;
                if (toolCalls == null || toolCalls.isEmpty()) {
                    String content = result.content != null ? result.content.trim() : "";
                    if (!content.isEmpty()) sendToGroup(plugin, session, AgentMessageFormatter.reply(content));
                    finish(session);
                    return;
                }
                session.messages.add(assistantMessage(result.content, toolCalls));
                for (int index = 0; index < toolCalls.size(); index++) {
                    JSONObject call = toolCalls.getJSONObject(index);
                    if (call != null) session.pendingToolCalls.addLast(call);
                }
            }

            while (!session.pendingToolCalls.isEmpty()) {
                if (session.stopped) return;
                JSONObject toolCall = session.pendingToolCalls.removeFirst();
                String toolCallId = toolCall.getString("id") != null ? toolCall.getString("id") : "call_" + UUID.randomUUID();
                JSONObject function = toolCall.getJSONObject("function");
                if (function == null) continue;
                String functionName = function.getString("name");
                if (functionName == null) continue;
                JSONObject query = AgentTools.parseArguments(function.getString("arguments"));

                // 同参重复调用死循环检测（StackOverflowError 根因之一）
                String fingerprint = functionName + "?" + (function.getString("arguments") == null ? "" : function.getString("arguments"));
                if (fingerprint.equals(lastToolFingerprint)) {
                    sameToolRepeatCount++;
                } else {
                    lastToolFingerprint = fingerprint;
                    sameToolRepeatCount = 1;
                }
                if (sameToolRepeatCount >= TOOL_LOOP_LIMIT) {
                    plugin.log_error("Agent 检测到工具死循环: " + functionName + " 连续 " + sameToolRepeatCount + " 次同参调用，强制中止");
                    session.messages.add(toolMessage(toolCallId,
                        "系统检测到重复调用 " + functionName + " 已达 " + sameToolRepeatCount + " 次（疑似死循环），任务已强制中止。请换一种方式或向管理员反馈。"));
                    sendToGroup(plugin, session, AgentMessageFormatter.error("检测到工具死循环（" + functionName + "），任务已中止"));
                    finish(session);
                    return;
                }

                if (!config.allowedTools.isEmpty() && !config.allowedTools.contains(functionName)) {
                    session.messages.add(toolMessage(toolCallId, "此工具不在管理员配置的 agent.tools 允许列表内。"));
                    continue;
                }

                switch (functionName) {
                    case AgentTools.TOOL_CALCULATE:
                        session.messages.add(toolMessage(toolCallId, AgentTools.calculate(query).aiText));
                        break;
                    case AgentTools.TOOL_RANDOM_CHOICE:
                        session.messages.add(toolMessage(toolCallId, AgentTools.randomChoice(query).aiText));
                        break;
                    case AgentTools.TOOL_WAIT: {
                        int seconds;
                        try {
                            seconds = AgentTools.waitSeconds(query, config.maxWaitSeconds);
                        } catch (IllegalArgumentException error) {
                            session.messages.add(toolMessage(toolCallId, "等待参数无效：" + error.getMessage()));
                            continue;
                        }
                        session.waiting = true;
                        final int fs2 = seconds;
                        session.pendingWait = APPROVAL_SCHEDULER.schedule(() -> {
                            session.pendingWait = null;
                            if (!session.stopped && !session.finished) {
                                session.waitResult = toolMessage(toolCallId, "已异步等待 " + fs2 + " 秒，继续处理。");
                                session.resumeRequested.set(true);
                                drainResume(plugin, session, config);
                            }
                        }, seconds, TimeUnit.SECONDS);
                        return;
                    }
                    case AgentProTools.TOOL_LIST:
                    case AgentProTools.TOOL_READ:
                    case AgentProTools.TOOL_WRITE:
                    case AgentProTools.TOOL_RELOAD:
                    case AgentProTools.TOOL_UNLOAD:
                    case AgentProTools.TOOL_DELETE:
                    case AgentProTools.TOOL_STATUS: {
                        // Agent Pro：AI 实时编写/热加载/热卸载扩展（agent-pro.enabled + 平台扩展桥）
                        String proOutput = AgentProTools.execute(functionName, query, proBridge);
                        session.messages.add(toolMessage(toolCallId, proOutput));
                        break;
                    }
                    case AgentTools.TOOL_GET_PLUGIN_LIST: {
                        AgentTools.ToolResult r = AgentTools.getPluginList(plugin);
                        session.messages.add(toolMessage(toolCallId, r.aiText));
                        showFetchResult(plugin, session, r);
                        break;
                    }
                    case AgentTools.TOOL_GET_COMMAND_HELP: {
                        AgentTools.ToolResult r = AgentTools.getCommandHelp(plugin, query);
                        session.messages.add(toolMessage(toolCallId, r.aiText));
                        showFetchResult(plugin, session, r);
                        break;
                    }
                    case AgentTools.TOOL_READ_SERVER_LOGS: {
                        AgentTools.ToolResult r = AgentTools.getServerLogs(plugin, query);
                        session.messages.add(toolMessage(toolCallId, r.aiText));
                        showFetchResult(plugin, session, r);
                        break;
                    }
                    case AgentTools.TOOL_RUN_COMMAND: {
                        String command = orEmpty(query.getString("command")).trim();
                        if (command.isEmpty()) {
                            session.messages.add(toolMessage(toolCallId, "命令为空，无法执行。"));
                            continue;
                        }
                        if (CommandBlacklistGuard.isBlocked(plugin, command)) {
                            session.messages.add(toolMessage(toolCallId, "此命令已被管理员禁止执行（黑名单）：" + command));
                            sendToGroup(plugin, session, AgentMessageFormatter.error("命令 " + command + " 在黑名单中，无法执行"));
                            continue;
                        }
                        String modeResult = executeWithMode(plugin, session, config, toolCallId, command);
                        if ("awaiting".equals(modeResult)) return;
                        break;
                    }
                    case AgentTools.TOOL_LOAD_SKILL: {
                        String skillName = orEmpty(query.getString("skill")).trim();
                        sendToGroup(plugin, session, AgentMessageFormatter.skillLoading(skillName));
                        AgentTools.ToolResult r = AgentTools.loadSkill(query);
                        session.messages.add(toolMessage(toolCallId, r.aiText));
                        break;
                    }
                    case AgentTools.TOOL_GET_SERVER_STATUS: {
                        String text = AgentTools.getServerStatusText(plugin);
                        session.messages.add(toolMessage(toolCallId, text));
                        showFetchResult(plugin, session, new AgentTools.ToolResult("服务器实时状态", text));
                        break;
                    }
                    case AgentTools.TOOL_GET_ONLINE_LIST: {
                        List<String> online = plugin.getOnlineList();
                        StringBuilder text = new StringBuilder("在线 " + online.size() + " 人：");
                        text.append(online.isEmpty() ? "无" : String.join("、", online));
                        session.messages.add(toolMessage(toolCallId, text.toString()));
                        showFetchResult(plugin, session, new AgentTools.ToolResult("在线玩家", text.toString()));
                        break;
                    }
                    case AgentTools.TOOL_GET_PLAYER_INFO: {
                        String player = orEmpty(query.getString("player")).trim();
                        String text;
                        if (player.isEmpty()) text = "缺少 player 参数";
                        else {
                            String stats = plugin.getPlayerStatsText(player);
                            text = stats != null ? stats : "玩家 " + player + " 不在线或平台未支持";
                        }
                        session.messages.add(toolMessage(toolCallId, text));
                        showFetchResult(plugin, session, new AgentTools.ToolResult("玩家数据", text));
                        break;
                    }
                    case AgentTools.TOOL_GET_PLAYER_INVENTORY: {
                        String player = orEmpty(query.getString("player")).trim();
                        String text;
                        if (player.isEmpty()) text = "缺少 player 参数";
                        else {
                            String inv = plugin.getPlayerInventory(player);
                            text = inv != null ? inv : "暂无 " + player + " 的背包数据";
                        }
                        session.messages.add(toolMessage(toolCallId, text));
                        showFetchResult(plugin, session, new AgentTools.ToolResult("背包内容(文本)", text));
                        break;
                    }
                    case AgentTools.TOOL_CREATE_TIMED_TASK:
                    case AgentTools.TOOL_DELETE_TIMED_TASK: {
                        String commandArg = orEmpty(query.getString("command")).trim();
                        if (AgentTools.TOOL_CREATE_TIMED_TASK.equals(functionName) && !commandArg.isEmpty()
                            && config.commandMode == AgentCommandMode.MANUAL) {
                            requestToolApproval(plugin, session, toolCallId, functionName, query);
                            return;
                        }
                        String text = AgentTools.executeTimedTaskTool(functionName, query);
                        session.messages.add(toolMessage(toolCallId, text));
                        showFetchResult(plugin, session, new AgentTools.ToolResult("定时任务", text));
                        break;
                    }
                    case AgentTools.TOOL_WEB_SEARCH: {
                        String q = orEmpty(query.getString("query")).trim();
                        String text;
                        if (config.searchProvider == null || config.searchProvider.trim().isEmpty() || "none".equals(config.searchProvider)) {
                            text = "未启用搜索：请在配置中设置 agent.search.provider";
                        } else {
                            SearchProvider.Config sc = new SearchProvider.Config(config.searchProvider,
                                config.searchApiUrl, config.searchApiKey, 5, config.searchFetchPages, config.searchJsCode);
                            text = SearchProvider.summarize(SearchProvider.search(sc, q));
                        }
                        session.messages.add(toolMessage(toolCallId, text));
                        break;
                    }
                    case AgentTools.TOOL_SAVE_MEMORY: {
                        String content0 = orEmpty(query.getString("content")).trim();
                        boolean ok = !content0.isEmpty() && MemoryStore.add(session.groupOpenId, content0);
                        session.messages.add(toolMessage(toolCallId, ok ? "已保存到本群长期记忆" : "保存失败（内容为空或已存在）"));
                        break;
                    }
                    case AgentTools.TOOL_RECALL_MEMORY: {
                        String kw = orEmpty(query.getString("keyword")).trim();
                        List<MemoryStore.Entry> items;
                        if (kw.isEmpty()) {
                            items = lastN(MemoryStore.list(session.groupOpenId), 20);
                        } else {
                            items = lastN(MemoryStore.search(session.groupOpenId, kw), 20);
                        }
                        session.messages.add(toolMessage(toolCallId, formatMemoryList(items, "没有匹配的长期记忆")));
                        break;
                    }
                    case AgentTools.TOOL_LIST_MEMORY: {
                        List<MemoryStore.Entry> items = lastN(MemoryStore.list(session.groupOpenId), 30);
                        session.messages.add(toolMessage(toolCallId, formatMemoryList(items, "本群暂无长期记忆")));
                        break;
                    }
                    case agent.ai.GroupAuditTools.TOOL_AUDIT_REPORT:
                    case agent.ai.GroupAuditTools.TOOL_GENERATE_DIGEST: {
                        String auditOut = agent.ai.GroupAuditTools.execute(plugin, session.groupOpenId, functionName, query);
                        session.messages.add(toolMessage(toolCallId, auditOut));
                        showFetchResult(plugin, session, new AgentTools.ToolResult("群管审查", auditOut));
                        break;
                    }
                    case agent.ai.CreativeTools.TOOL_PLOT_FUNCTION:
                    case agent.ai.CreativeTools.TOOL_GENERATE_SVG: {
                        String output = agent.ai.CreativeTools.execute(plugin, session.groupOpenId, functionName, query);
                        session.messages.add(toolMessage(toolCallId, output));
                        showFetchResult(plugin, session, new AgentTools.ToolResult("创作", output));
                        break;
                    }
                    case agent.ai.GroupContextTools.TOOL_CHAT_HISTORY:
                    case agent.ai.GroupContextTools.TOOL_TRANSCRIBE_VOICE:
                    case agent.ai.GroupContextTools.TOOL_VIEW_IMAGE: {
                        String output = agent.ai.GroupContextTools.execute(plugin, session.groupOpenId, functionName, query);
                        session.messages.add(toolMessage(toolCallId, output));
                        showFetchResult(plugin, session, new AgentTools.ToolResult("群上下文", output));
                        break;
                    }
                    case TtsManager.TOOL_SPEAK_TTS: {
                        TtsManager.TtsResult r = TtsManager.speak(session.groupOpenId,
                            orEmpty(query.getString("mode")), orEmpty(query.getString("text")),
                            query.getString("voice"), query.getString("description"),
                            query.getString("voice_file"), query.getString("style"));
                        String text;
                        if (!r.isOk()) text = r.message;
                        else text = QClient.sendGroupVoice(session.groupOpenId, r.url)
                            ? "语音已发送到 QQ 群" : "语音已合成但发送失败";
                        session.messages.add(toolMessage(toolCallId, text));
                        showFetchResult(plugin, session, new AgentTools.ToolResult("语音消息", text));
                        break;
                    }
                    case AgentTools.TOOL_GET_GROUP_INFO:
                    case AgentTools.TOOL_GET_BOT_STATE:
                    case AgentTools.TOOL_GET_GROUP_ANNOUNCES:
                    case AgentTools.TOOL_GET_USER_INFO:
                    case AgentTools.TOOL_AT_ALL_MEMBERS:
                    case AgentTools.TOOL_GET_JOIN_REQUESTS:
                    case AgentTools.TOOL_APPROVE_JOIN_REQUEST:
                    case AgentTools.TOOL_GET_MUTE_STATUS:
                    case AgentTools.TOOL_SET_MEMBER_MUTE:
                    case AgentTools.TOOL_LIST_AUTO_APPROVE_POLICIES:
                    case AgentTools.TOOL_CREATE_AUTO_APPROVE_POLICY:
                    case AgentTools.TOOL_UPDATE_AUTO_APPROVE_POLICY:
                    case AgentTools.TOOL_DELETE_AUTO_APPROVE_POLICY:
                    case AgentTools.TOOL_EXECUTE_AUTO_APPROVE_POLICY:
                    case AgentTools.TOOL_KICK_MEMBER:
                    case AgentTools.TOOL_BLACKLIST_ADD:
                    case AgentTools.TOOL_BLACKLIST_REMOVE:
                    case AgentTools.TOOL_BLACKLIST_LIST:
                    case AgentTools.TOOL_RECALL_MESSAGE: {
                        boolean needsApproval2 = DANGEROUS_TOOLS.contains(functionName);
                        if (needsApproval2 && config.commandMode == AgentCommandMode.MANUAL) {
                            String desc2 = describeToolAction(session, functionName, query);
                            requestToolApproval(plugin, session, toolCallId, functionName, query);
                            return;
                        }
                        String out2 = executeGroupContextTool(plugin, session, functionName, query);
                        session.messages.add(toolMessage(toolCallId, out2));
                        showFetchResult(plugin, session, new AgentTools.ToolResult("群管理", out2));
                        break;
                    }
                    case AgentTools.TOOL_UPDATE_WHITELIST_USERS: {
                        boolean needsApproval = DANGEROUS_TOOLS.contains(functionName);
                        if (needsApproval && config.commandMode == AgentCommandMode.MANUAL) {
                            requestToolApproval(plugin, session, toolCallId, functionName, query);
                            return;
                        }
                        executeGroupTool(plugin, session, toolCallId, functionName, query);
                        break;
                    }
                    default:
                        if (MemoryTools.NAMES.contains(functionName)) {
                            AgentTools.ToolResult r = MemoryTools.execute(plugin, plugin.getAgentMemoryBank(), functionName, query);
                            session.messages.add(toolMessage(toolCallId, r.aiText));
                            if (!r.displayTitle.isEmpty()) {
                                sendToGroup(plugin, session, AgentMessageFormatter.fetchCard(r.displayTitle, r.displayContent));
                            }
                        } else if (MediaTools.NAMES.contains(functionName)) {
                            AgentTools.ToolResult r = MediaTools.execute(plugin, functionName, query);
                            session.messages.add(toolMessage(toolCallId, r.aiText));
                            if (!r.displayTitle.isEmpty()) {
                                sendToGroup(plugin, session, AgentMessageFormatter.fetchCard(r.displayTitle, r.displayContent));
                            }
                        } else {
                            session.messages.add(toolMessage(toolCallId, "未知工具：" + functionName));
                        }
                }
            }
        }
    }

    /** 供测试与调用方判断某工具是否需要人工审批。 */
    public static boolean isDangerousTool(String toolName) { return DANGEROUS_TOOLS.contains(toolName); }

    private static final Set<String> DANGEROUS_TOOLS = new HashSet<>(Arrays.asList(
        AgentTools.TOOL_SET_MEMBER_MUTE, AgentTools.TOOL_APPROVE_JOIN_REQUEST,
        AgentTools.TOOL_CREATE_AUTO_APPROVE_POLICY, AgentTools.TOOL_UPDATE_AUTO_APPROVE_POLICY,
        AgentTools.TOOL_DELETE_AUTO_APPROVE_POLICY, AgentTools.TOOL_EXECUTE_AUTO_APPROVE_POLICY,
        AgentTools.TOOL_UPDATE_WHITELIST_USERS, AgentTools.TOOL_AT_ALL_MEMBERS,
        AgentTools.TOOL_KICK_MEMBER, AgentTools.TOOL_BLACKLIST_ADD,
        AgentTools.TOOL_BLACKLIST_REMOVE, AgentTools.TOOL_RECALL_MESSAGE));

    private static <T> List<T> lastN(List<T> list, int n) {
        return list.size() <= n ? list : list.subList(list.size() - n, list.size());
    }

    private static String formatMemoryList(List<MemoryStore.Entry> items, String empty) {
        if (items.isEmpty()) return empty;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) sb.append(i + 1).append(". ").append(items.get(i).text).append("\n");
        return sb.toString().trim();
    }

    private static String orEmpty(String s) { return s == null ? "" : s; }

    /** Web 三级审批之「一律批准」模式：agent.command-mode=auto 时网页会话命令直接执行。 */
    private static boolean config_isWebApprovalAuto(HuHoBot plugin) {
        try {
            AgentConfig cfg = plugin.getAgentConfig();
            return cfg != null && cfg.commandMode == AgentCommandMode.AUTO;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 网页指挥：批准挂起的审批（WebUI 弹窗「批准」按钮）。 */
    public static boolean webApprove(String sessionId, String approvalId) {
        AgentSession session = WEB_SESSIONS.get(sessionId);
        if (session == null) return false;
        AgentSession.PendingApproval pending = session.awaitingApproval;
        if (pending == null || !pending.approvalId.equals(approvalId)) return false;
        session.awaitingApproval = null;
        String output;
        if (pending.command != null && pending.toolName == null) {
            // 执行命令类
            output = executeCommand(BotShared.getPluginOrNull(), pending.command);
            session.messages.add(toolMessage(pending.toolCallId,
                "命令已通过网页审批并执行，输出：\n" + output));
        } else {
            // 群管理类工具
            AgentConfig config = BotShared.getPluginOrNull() != null
                ? BotShared.getPluginOrNull().getAgentConfig() : null;
            if (config == null) return false;
            executeGroupTool(BotShared.getPluginOrNull(), session, pending.toolCallId,
                pending.toolName, pending.query);
            output = "已批准";
        }
        synchronized (session.webOutput) {
            session.webOutput.add("[审批通过] " + approvalId);
        }
        AgentConfig cfg = BotShared.getPluginOrNull() != null
            ? BotShared.getPluginOrNull().getAgentConfig() : null;
        if (cfg != null && cfg.getUsable()) {
            final AgentSession fs = session;
            final AgentConfig fc = cfg;
            agent.HuHoBot fp = BotShared.getPluginOrNull();
        if (fp != null) fp.submitAsync(() -> runLoop(fp, fs, fc));
        }
        return true;
    }

    /** 网页指挥：拒绝挂起的审批（WebUI 弹窗「拒绝」按钮，理由可选）。 */
    public static boolean webReject(String sessionId, String approvalId, String reason) {
        AgentSession session = WEB_SESSIONS.get(sessionId);
        if (session == null) return false;
        AgentSession.PendingApproval pending = session.awaitingApproval;
        if (pending == null || !pending.approvalId.equals(approvalId)) return false;
        session.awaitingApproval = null;
        String why = (reason == null || reason.trim().isEmpty()) ? "（未填写理由）" : reason.trim();
        session.messages.add(toolMessage(pending.toolCallId,
            "操作已被管理员在网页审批中拒绝。理由：" + why + "\n请向用户说明，不要再次尝试相同操作。"));
        synchronized (session.webOutput) {
            session.webOutput.add("[审批拒绝] " + approvalId + " 理由: " + why);
        }
        AgentConfig cfg = BotShared.getPluginOrNull() != null
            ? BotShared.getPluginOrNull().getAgentConfig() : null;
        if (cfg != null && cfg.getUsable()) {
            final AgentSession fs = session;
            final AgentConfig fc = cfg;
            agent.HuHoBot fp = BotShared.getPluginOrNull();
        if (fp != null) fp.submitAsync(() -> runLoop(fp, fs, fc));
        }
        return true;
    }

    /** 获取类工具结果默认只在群里展示，配置关闭后不再回显。 */
    private static void showFetchResult(HuHoBot plugin, AgentSession session, AgentTools.ToolResult result) {
        if (session.webOnly) return;
        if (plugin.isAgentFetchResultHidden()) return;
        if (result.displayTitle.isEmpty()) return;
        sendToGroup(plugin, session, AgentMessageFormatter.fetchCard(result.displayTitle, result.displayContent));
    }

    /** 发送执行审批卡片并挂起会话。 */
    private static void requestApproval(HuHoBot plugin, AgentSession session, String toolCallId, String command) {
        if (session.webOnly) {
            // Web 三级审批：按配置的 command-mode 决定——
            // AUTO=一律批准直接执行；MANUAL=挂起等待网页弹窗批准；AI=AI 风险审查后执行。
            // 挂起时把审批请求写进 webOutput（WebUI 轮询发现后弹窗），用户经 webApprove/webReject 决定。
            if (config_isWebApprovalAuto(plugin)) {
                String output = executeCommand(plugin, command);
                session.messages.add(toolMessage(toolCallId, "命令已执行（网页审批模式=一律批准），输出：\n" + output));
                return;
            }
            String approvalId = UUID.randomUUID().toString();
            AgentSession.PendingApproval pending = new AgentSession.PendingApproval(approvalId, toolCallId, command);
            session.awaitingApproval = pending;
            synchronized (session.webOutput) {
                session.webOutput.add("[审批请求] approvalId=" + approvalId
                    + " 类型=执行命令 内容=" + command
                    + " （请在网页弹窗中批准或拒绝；拒绝时可填写理由）");
            }
            // 网页审批 5 分钟超时自动拒绝
            APPROVAL_SCHEDULER.schedule(() -> {
                AgentSession.PendingApproval p = session.awaitingApproval;
                if (p == null || !p.approvalId.equals(approvalId)) return;
                session.awaitingApproval = null;
                session.messages.add(toolMessage(pending.toolCallId, "网页审批超时（5 分钟）未处理，操作已自动拒绝。"));
                synchronized (session.webOutput) {
                    session.webOutput.add("[审批超时] " + approvalId + " 已自动拒绝");
                }
                AgentConfig cfg = plugin.getAgentConfig();
                if (cfg != null && cfg.getUsable()) plugin.submitAsync(() -> runLoop(plugin, session, cfg));
            }, 300, TimeUnit.SECONDS);
            return;
        }
        String approvalId = UUID.randomUUID().toString();
        AgentSession.PendingApproval pending = new AgentSession.PendingApproval(approvalId, toolCallId, command);
        session.awaitingApproval = pending;
        pending.messageId = plugin.sendMarkdownToGroup(session.groupOpenId,
            AgentMessageFormatter.approvalCard(command), buildApprovalKeyboard(approvalId));
        scheduleApprovalTimeout(plugin, session, approvalId);
    }

    /** 发送 QQ 群管理工具审批卡片并挂起会话。 */
    private static void requestToolApproval(HuHoBot plugin, AgentSession session, String toolCallId,
                                            String toolName, JSONObject query) {
        if (session.webOnly) {
            // Web 三级审批（群管理类工具一律走挂起批准——风险操作不自动放行）
            String approvalId = UUID.randomUUID().toString();
            String description = describeToolAction(session, toolName, query);
            AgentSession.PendingApproval pending = new AgentSession.PendingApproval(approvalId, toolCallId, description, toolName, query);
            session.awaitingApproval = pending;
            synchronized (session.webOutput) {
                session.webOutput.add("[审批请求] approvalId=" + approvalId
                    + " 类型=群管理操作 内容=" + description
                    + " （请在网页弹窗中批准或拒绝；拒绝时可填写理由）");
            }
            APPROVAL_SCHEDULER.schedule(() -> {
                AgentSession.PendingApproval p = session.awaitingApproval;
                if (p == null || !p.approvalId.equals(approvalId)) return;
                session.awaitingApproval = null;
                session.messages.add(toolMessage(pending.toolCallId, "网页审批超时（5 分钟）未处理，操作已自动拒绝。"));
                synchronized (session.webOutput) {
                    session.webOutput.add("[审批超时] " + approvalId + " 已自动拒绝");
                }
                AgentConfig cfg = plugin.getAgentConfig();
                if (cfg != null && cfg.getUsable()) plugin.submitAsync(() -> runLoop(plugin, session, cfg));
            }, 300, TimeUnit.SECONDS);
            return;
        }
        String approvalId = UUID.randomUUID().toString();
        String description = describeToolAction(session, toolName, query);
        AgentSession.PendingApproval pending = new AgentSession.PendingApproval(approvalId, toolCallId, description, toolName, query);
        session.awaitingApproval = pending;
        pending.messageId = plugin.sendMarkdownToGroup(session.groupOpenId,
            AgentMessageFormatter.approvalCard(description), buildApprovalKeyboard(approvalId));
        scheduleApprovalTimeout(plugin, session, approvalId);
    }

    /** 审批卡片 30 秒未处理则自动拒绝。 */
    private static void scheduleApprovalTimeout(HuHoBot plugin, AgentSession session, String approvalId) {
        APPROVAL_SCHEDULER.schedule(() -> {
            AgentSession.PendingApproval pending = session.awaitingApproval;
            if (pending == null || !pending.approvalId.equals(approvalId)) return;
            if (session.stopped) {
                session.awaitingApproval = null;
                if (pending.messageId != null) QClient.recallMessage(session.groupOpenId, pending.messageId);
                return;
            }
            session.awaitingApproval = null;
            if (pending.messageId != null) QClient.recallMessage(session.groupOpenId, pending.messageId);
            sendToGroup(plugin, session, AgentMessageFormatter.approvalTimeoutNotice());
            session.messages.add(toolMessage(pending.toolCallId, "审批超时未处理，操作已自动拒绝，请向用户说明无需执行。"));
            AgentConfig config = plugin.getAgentConfig();
            if (config != null && config.getUsable()) plugin.submitAsync(() -> runLoop(plugin, session, config));
        }, APPROVAL_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private static String describeToolAction(AgentSession session, String toolName, JSONObject query) {
        switch (toolName) {
            case AgentTools.TOOL_SET_MEMBER_MUTE: {
                String op = query.getString("op") != null ? query.getString("op") : "";
                Integer minutesObj = query.getInteger("minutes");
                int minutes = minutesObj != null ? minutesObj : 1;
                String member = session.displayName(query.getString("member_openid") != null ? query.getString("member_openid") : "?");
                return "add".equals(op) ? "禁言成员 " + member + "（" + minutes + " 分钟）" : "解除禁言 " + member;
            }
            case AgentTools.TOOL_APPROVE_JOIN_REQUEST:
                return "审批入群申请：" + session.displayName(query.getString("member_openid") != null ? query.getString("member_openid") : "?");
            case AgentTools.TOOL_CREATE_AUTO_APPROVE_POLICY: return "创建入群自动审批策略";
            case AgentTools.TOOL_UPDATE_AUTO_APPROVE_POLICY: return "修改入群自动审批策略 " + s(query.getString("strategy_id"));
            case AgentTools.TOOL_DELETE_AUTO_APPROVE_POLICY: return "删除入群自动审批策略 " + s(query.getString("strategy_id"));
            case AgentTools.TOOL_EXECUTE_AUTO_APPROVE_POLICY: return "执行入群自动审批策略 " + s(query.getString("strategy_id"));
            case AgentTools.TOOL_UPDATE_WHITELIST_USERS: return "修改自动审批白名单";
            case AgentTools.TOOL_CREATE_TIMED_TASK: return "创建定时任务并执行命令：" + orEmpty(query.getString("command"));
            case AgentTools.TOOL_DELETE_TIMED_TASK: return "删除定时任务：" + orEmpty(query.getString("name"));
            default: return "执行群管理操作 " + toolName;
        }
    }

    private static String s(String v) { return v != null ? v : "?"; }

    /** 执行 QQ 群管理工具并回填结果。 */
    /** 群管理扩展工具执行：踢人/黑名单/撤回。返回给 AI 的结果文本。 */
    private static String executeGroupContextTool(HuHoBot plugin, AgentSession session,
                                                  String functionName, JSONObject query) {
        io.github.kloping.qqbot.Starter starter = QClient.getStarter();
        if (starter == null) return "QQ Bot 未启动，无法执行群管理操作。";
        String groupOpenId = session.groupOpenId;
        switch (functionName) {
            case AgentTools.TOOL_KICK_MEMBER: {
                String member = orEmpty(query.getString("member_openid")).trim();
                if (member.isEmpty()) return "缺少 member_openid。";
                // 保护：不可踢群主/管理员
                String role = CommandRepositories.memberRoles.role(groupOpenId, member);
                if ("owner".equals(role) || "admin".equals(role)) {
                    return "该成员是群主/管理员，无法踢出（平台限制）。";
                }
                String err = agent.ai.GroupManagementApi.removeMember(starter, groupOpenId, member, false);
                return err == null ? "已将成员 " + member + " 移出群聊。" : "踢出失败：" + err;
            }
            case AgentTools.TOOL_BLACKLIST_ADD: {
                String user = orEmpty(query.getString("user_openid")).trim();
                if (user.isEmpty()) return "缺少 user_openid。";
                boolean ok = agent.state.BlacklistStore.add(groupOpenId, user);
                return ok ? "已将 " + user + " 加入本群黑名单。" : "该用户已在黑名单中。";
            }
            case AgentTools.TOOL_BLACKLIST_REMOVE: {
                String user = orEmpty(query.getString("user_openid")).trim();
                if (user.isEmpty()) return "缺少 user_openid。";
                boolean ok = agent.state.BlacklistStore.remove(groupOpenId, user);
                return ok ? "已将 " + user + " 移出黑名单。" : "该用户不在黑名单中。";
            }
            case AgentTools.TOOL_BLACKLIST_LIST: {
                java.util.List<String> list = agent.state.BlacklistStore.list(groupOpenId);
                return list.isEmpty() ? "本群黑名单为空。"
                    : "本群黑名单（" + list.size() + " 人）：\n" + String.join("\n", list);
            }
            case AgentTools.TOOL_RECALL_MESSAGE: {
                String mid = orEmpty(query.getString("message_id")).trim();
                if (mid.isEmpty()) return "缺少 message_id。";
                QClient.recallMessage(groupOpenId, mid);
                return "已执行撤回（机器人仅能撤回自己与普通成员的消息；群主/管理员消息平台会拒绝）。";
            }
            default:
                return "未知工具：" + functionName;
        }
    }

    private static void executeGroupTool(HuHoBot plugin, AgentSession session, String toolCallId,
                                         String functionName, JSONObject query) {
        if (AgentTools.TOOL_CREATE_TIMED_TASK.equals(functionName) || AgentTools.TOOL_DELETE_TIMED_TASK.equals(functionName)) {
            session.messages.add(toolMessage(toolCallId, AgentTools.executeTimedTaskTool(functionName, query)));
            return;
        }
        io.github.kloping.qqbot.Starter starter = QClient.getStarter();
        if (starter == null) {
            session.messages.add(toolMessage(toolCallId, "QQ Bot 未启动，无法调用群管理 API。"));
            return;
        }
        String defaultGroupOpenId = session.groupOpenId;
        query.put("group_openid", defaultGroupOpenId);
        AgentTools.ToolResult r;
        switch (functionName) {
            case AgentTools.TOOL_GET_GROUP_INFO: r = AgentTools.getGroupInfo(starter, query, defaultGroupOpenId); break;
            case AgentTools.TOOL_GET_BOT_STATE: r = AgentTools.getBotState(starter, query, defaultGroupOpenId); break;
            case AgentTools.TOOL_GET_GROUP_ANNOUNCES: r = AgentTools.getGroupAnnounces(starter, query, defaultGroupOpenId); break;
            case AgentTools.TOOL_GET_USER_INFO: r = AgentTools.getUserInfo(starter, query); break;
            case AgentTools.TOOL_AT_ALL_MEMBERS: r = AgentTools.atAllMembers(starter, query, defaultGroupOpenId); break;
            case AgentTools.TOOL_GET_JOIN_REQUESTS: r = AgentTools.getJoinRequests(starter, query, defaultGroupOpenId); break;
            case AgentTools.TOOL_APPROVE_JOIN_REQUEST: r = AgentTools.approveJoinRequest(starter, query, defaultGroupOpenId); break;
            case AgentTools.TOOL_GET_MUTE_STATUS: r = AgentTools.getMuteStatus(starter, query, defaultGroupOpenId); break;
            case AgentTools.TOOL_SET_MEMBER_MUTE: r = AgentTools.setMemberMute(starter, query, defaultGroupOpenId); break;
            case AgentTools.TOOL_LIST_AUTO_APPROVE_POLICIES: r = AgentTools.listAutoApprovePolicies(starter, query); break;
            case AgentTools.TOOL_CREATE_AUTO_APPROVE_POLICY: r = AgentTools.createAutoApprovePolicy(starter, query); break;
            case AgentTools.TOOL_UPDATE_AUTO_APPROVE_POLICY: r = AgentTools.updateAutoApprovePolicy(starter, query); break;
            case AgentTools.TOOL_DELETE_AUTO_APPROVE_POLICY: r = AgentTools.deleteAutoApprovePolicy(starter, query); break;
            case AgentTools.TOOL_EXECUTE_AUTO_APPROVE_POLICY: r = AgentTools.executeAutoApprovePolicy(starter, query); break;
            case AgentTools.TOOL_UPDATE_WHITELIST_USERS: r = AgentTools.updateWhitelistUsers(starter, query); break;
            default:
                if (MemoryTools.NAMES.contains(functionName)) {
                    r = MemoryTools.execute(plugin, plugin.getAgentMemoryBank(), functionName, query);
                } else if (MediaTools.NAMES.contains(functionName)) {
                    r = MediaTools.execute(plugin, functionName, query);
                } else {
                    r = new AgentTools.ToolResult("未知工具: " + functionName);
                }
        }
        session.messages.add(toolMessage(toolCallId, r.aiText));
        if (!r.displayTitle.isEmpty()) {
            String displayContent = replaceOpenIdsWithNames(session, r.displayContent);
            sendToGroup(plugin, session, AgentMessageFormatter.fetchCard(r.displayTitle, displayContent));
        }
    }

    private static String replaceOpenIdsWithNames(AgentSession session, String text) {
        if (session.memberNames.isEmpty()) return text;
        String result = text;
        for (Map.Entry<String, String> e : session.memberNames.entrySet()) {
            result = result.replace(e.getKey(), e.getValue());
        }
        return result;
    }

    /** 工具白名单过滤：allowedTools 为空 = 全部可用。 */
    public static JSONArray filterAllowedTools(JSONArray tools, List<String> allowed) {
        if (allowed == null || allowed.isEmpty()) return tools;
        Set<String> allow = new HashSet<>();
        for (String a : allowed) allow.add(a.trim().toLowerCase());
        JSONArray out = new JSONArray();
        for (int i = 0; i < tools.size(); i++) {
            JSONObject tool = tools.getJSONObject(i);
            if (tool == null) continue;
            JSONObject function = tool.getJSONObject("function");
            if (function == null) continue;
            String name = function.getString("name");
            if (name == null) continue;
            if (allow.contains(name.toLowerCase())) out.add(tool);
        }
        return out;
    }

    /** 执行命令（AUTO 直接执行 / AI 审批 / MANUAL 人工审批），返回 "awaiting" 表示已挂起。 */
    private static String executeWithMode(HuHoBot plugin, AgentSession session, AgentConfig config,
                                          String toolCallId, String command) {
        if (config.commandMode == AgentCommandMode.AUTO) {
            String output = executeCommand(plugin, command);
            session.messages.add(toolMessage(toolCallId, "命令已执行，输出：\n" + output));
            sendToGroup(plugin, session, AgentMessageFormatter.executedCard(command, output));
            return null;
        }
        if (config.commandMode == AgentCommandMode.AI) {
            int from = Math.max(0, session.messages.size() - 8);
            String contextSummary = AgentContextManager.renderTranscript(session.messages.subList(from, session.messages.size()));
            AiApprover.Verdict verdict = AiApprover.review(config,
                session.task != null && !session.task.trim().isEmpty() ? session.task : "（未记录）",
                contextSummary, "执行服务器命令：" + command,
                config.searchProvider != null && !config.searchProvider.trim().isEmpty() && !"none".equals(config.searchProvider));
            if (verdict.approved) {
                String output = executeCommand(plugin, command);
                session.messages.add(toolMessage(toolCallId, "命令已通过 AI 审批并执行，输出：\n" + output));
                sendToGroup(plugin, session, AgentMessageFormatter.executedCard(command, output));
            } else {
                session.messages.add(toolMessage(toolCallId, "AI 审批拒绝了该命令。理由：" + verdict.reason + "\n请向用户说明，不要再次尝试相同命令。"));
                sendToGroup(plugin, session, AgentMessageFormatter.error("AI 审批拦截了命令 " + command + "：" + verdict.reason));
            }
            return null;
        }
        requestApproval(plugin, session, toolCallId, command);
        return "awaiting";
    }

    private static String executeCommand(HuHoBot plugin, String command) {
        try {
            java.util.concurrent.Future<agent.provider.HExecution> future = plugin.dispatchCommand(command);
            agent.provider.HExecution execution = future.get(EXECUTE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            String result = stripFormattingCodes(execution.getRawString());
            return result.trim().isEmpty() ? "命令执行完成（无输出）" : result;
        } catch (java.util.concurrent.TimeoutException error) {
            return "命令执行超时";
        } catch (Throwable error) {
            Throwable root = error;
            while (root.getCause() != null) root = root.getCause();
            String rootMsg = root.toString();
            int idx = rootMsg.indexOf("com.mojang.brigadier");
            if (idx >= 0) rootMsg = rootMsg.substring(idx);
            return "命令执行失败：" + stripFormattingCodes(rootMsg);
        }
    }

    private static String stripFormattingCodes(String text) {
        if (text == null) return "";
        String out = FORMAT_SECTION.matcher(text).replaceAll("");
        out = FORMAT_AMP.matcher(out).replaceAll("");
        out = FORMAT_ANSI.matcher(out).replaceAll("");
        return out;
    }

    private static String loadCommandGuide() {
        try {
            java.io.InputStream stream = AgentManager.class.getClassLoader().getResourceAsStream("agent-command-guide.md");
            if (stream == null) return "";
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) > 0) out.write(buf, 0, n);
            stream.close();
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    // ---------------------------------------------------------------- 审批回调

    /** 处理 QQ 按钮点击回调（data/groupOpenId/memberOpenId 已由监听器提取）。 */
    public static boolean onInteraction(HuHoBot plugin, String data, String groupOpenId,
                                        String memberOpenId,
                                        kotlin.jvm.functions.Function1<Integer, kotlin.Unit> respond) {
        if (data == null || !data.startsWith(ACTION_PREFIX)) return false;
        if (groupOpenId == null || groupOpenId.isEmpty()) return true;
        if (memberOpenId == null) memberOpenId = "";
        plugin.log_info("Agent 审批回调: group=" + groupOpenId + ", member=" + memberOpenId + ", data=" + data);

        String[] parts = data.split(":");
        if (parts.length < 4) {
            respond.invoke(InteractionOutcome.SILENT.getCode());
            return true;
        }
        String approvalId = parts[2];
        String decision = parts[3];

        AgentSession session = null;
        for (AgentSession s : SESSIONS.values()) {
            if (s.awaitingApproval != null && s.awaitingApproval.approvalId.equals(approvalId)) { session = s; break; }
        }
        if (session == null) {
            respond.invoke(InteractionOutcome.SILENT.getCode());
            return true;
        }
        AgentSession.PendingApproval pending = session.awaitingApproval;
        if (pending == null) {
            respond.invoke(InteractionOutcome.SILENT.getCode());
            return true;
        }
        if (session.stopped) {
            session.awaitingApproval = null;
            respond.invoke(InteractionOutcome.SILENT.getCode());
            if (pending.messageId != null) QClient.recallMessage(groupOpenId, pending.messageId);
            return true;
        }
        if (!session.groupOpenId.equals(groupOpenId)) {
            plugin.log_warning("Agent 审批群不匹配，已忽略 approvalId=" + approvalId);
            respond.invoke(InteractionOutcome.SILENT.getCode());
            sendToGroup(plugin, session, AgentMessageFormatter.noPermissionNotice());
            return true;
        }
        if (!isApprovalAuthorized(plugin, session, groupOpenId, memberOpenId)) {
            plugin.log_warning("Agent 审批被无权限成员点击：approvalId=" + approvalId);
            respond.invoke(InteractionOutcome.SILENT.getCode());
            sendToGroup(plugin, session, AgentMessageFormatter.noPermissionNotice());
            return true;
        }

        respond.invoke(InteractionOutcome.HANDLED.getCode());
        session.awaitingApproval = null;
        if (pending.messageId != null) QClient.recallMessage(groupOpenId, pending.messageId);

        if ("yes".equals(decision)) {
            sendToGroup(plugin, session, AgentMessageFormatter.approvedNotice(session.displayName(memberOpenId)));
            if (pending.isTool()) {
                executeGroupTool(plugin, session, pending.toolCallId, pending.toolName,
                    pending.query != null ? pending.query : new JSONObject());
                session.messages.add(toolMessage(pending.toolCallId, "操作已由管理员批准执行。"));
            } else {
                String output = executeCommand(plugin, pending.command);
                session.messages.add(toolMessage(pending.toolCallId, "命令已由管理员批准执行，输出：\n" + output));
                sendToGroup(plugin, session, AgentMessageFormatter.executedCard(pending.command, output));
            }
        } else {
            sendToGroup(plugin, session, AgentMessageFormatter.rejectedNotice(session.displayName(memberOpenId)));
            session.messages.add(toolMessage(pending.toolCallId, "操作被管理员拒绝，请向用户说明无需执行。"));
        }

        AgentConfig config = plugin.getAgentConfig();
        if (config != null && config.getUsable()) {
            final AgentSession fs = session;
            final AgentConfig fc = config;
            plugin.submitAsync(() -> runLoop(plugin, fs, fc));
        }
        return true;
    }

    private static boolean isApprovalAuthorized(HuHoBot plugin, AgentSession session, String groupId, String memberOpenId) {
        plugin.log_info("Agent 审批权限检查: memberOpenId=" + memberOpenId + ", requestUserId=" + session.requestUserId);
        if (memberOpenId.trim().isEmpty()) {
            plugin.log_warning("Agent 审批: group_member_openid 为空，无法验证权限");
            return false;
        }
        if (memberOpenId.equals(session.requestUserId)) return true;
        if (plugin.getAdminList().contains(memberOpenId)) return true;
        if (CommandRepositories.getAdministrators().contains(groupId, memberOpenId)) return true;
        if (CommandRepositories.getMemberRoles().isGroupAdmin(groupId, memberOpenId)) {
            plugin.log_info("Agent 审批: " + memberOpenId + " 命中被动角色缓存，放行");
            return true;
        }
        if (isGroupAdminByPlatform(plugin, groupId, memberOpenId)) return true;
        plugin.log_warning("Agent 审批: " + memberOpenId + " 非管理员名单成员");
        return false;
    }

    private static boolean isGroupAdminByPlatform(HuHoBot plugin, String groupId, String memberOpenId) {
        if (PLATFORM_ROLE_API_DISABLED) return false;
        io.github.kloping.qqbot.Starter starter = QClient.getStarter();
        if (starter == null) return false;
        String role = GroupManagementApi.getMemberRole(starter, groupId, memberOpenId);
        if (role == null) {
            PLATFORM_ROLE_API_DISABLED = true;
            plugin.log_info("Agent 审批: 群成员信息接口不可用，后续仅用被动缓存判定");
            return false;
        }
        boolean admin = "owner".equals(role) || "admin".equals(role);
        plugin.log_info("Agent 审批: " + memberOpenId + " 主动查询到本群身份=" + role);
        return admin;
    }

    // ---------------------------------------------------------------- 工具方法

    private static Keyboard buildApprovalKeyboard(String approvalId) {
        Keyboard.KeyboardBuilder builder = Keyboard.KeyboardBuilder.create();
        Keyboard.RowBuilder row = builder.addRow();
        row.addButton().setLabel("同意").setVisitedLabel("已同意").setStyle(1).setActionType(1)
            .setActionData(ACTION_PREFIX + approvalId + ":yes").setPermissionType(1)
            .setUnSupportTips("请升级QQ客户端后再操作").build();
        row.addButton().setLabel("拒绝").setVisitedLabel("已拒绝").setStyle(0).setActionType(1)
            .setActionData(ACTION_PREFIX + approvalId + ":no").setPermissionType(1)
            .setUnSupportTips("请升级QQ客户端后再操作").build();
        row.build();
        return builder.build();
    }

    private static void sendGroupMessage(GroupMessageEvent event, String message) {
        QClient.sendTextToGroup(groupIdOf(event), message);
    }

    private static void sendToGroup(HuHoBot plugin, AgentSession session, String content) {
        if (session.stopped || content == null || content.trim().isEmpty()) return;
        AiContentGuard.FilterResult guard = AiContentGuard.filterOutbound(plugin, content);
        if (!guard.hits.isEmpty()) plugin.log_info("Agent 回复命中违禁词已掩蔽");
        if (session.webOnly) {
            synchronized (session.webOutput) {
                for (String chunk : splitMessages(guard.text)) {
                    session.webOutput.add(chunk);
                }
            }
            return;
        }
        for (String chunk : splitMessages(guard.text)) {
            if (session.stopped) return;
            plugin.sendMarkdownToGroup(session.groupOpenId, chunk, null);
        }
    }

    /** 将超长内容按行拆分为多条。 */
    public static List<String> splitMessages(String content) {
        if (content == null || content.isEmpty()) return new ArrayList<>();
        if (content.length() <= MAX_MESSAGE_CHARS) return Arrays.asList(content);
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : content.split("\n", -1)) {
            String rest = line;
            while (true) {
                int room = MAX_MESSAGE_CHARS - current.length() - (current.length() == 0 ? 0 : 1);
                if (rest.length() <= room) {
                    if (current.length() > 0) current.append('\n');
                    current.append(rest);
                    break;
                }
                if (current.length() > 0) current.append('\n');
                current.append(rest, 0, Math.max(room, 0));
                if (current.length() > 0) { chunks.add(current.toString()); current.setLength(0); }
                rest = rest.substring(Math.max(room, 0));
            }
        }
        if (current.length() > 0) chunks.add(current.toString());
        return chunks;
    }

    private static List<JSONObject> prepareMessages(AgentSession session, AgentConfig config) {
        List<JSONObject> trimmed = AgentContextManager.trimByCount(session.messages, MAX_CONTEXT_MESSAGES);
        if (config.thinkGuide) return AgentThinking.withGuide(trimmed, config.getEffectiveThinkGuidePrompt());
        return trimmed;
    }

    private static void finish(AgentSession session) { session.finished = true; }

    // ---------------------------------------------------------------- WebUI 网页指挥

    /** 网页指挥：发起一个纯 Web 会话（输出写 session.webOutput；命令执行被安全拒绝）。 */
    public static String startWebAgent(HuHoBot plugin, String task) {
        AgentConfig config = plugin.getAgentConfig();
        if (config == null || !config.getUsable()) return "AI Agent 未启用或未配置";
        if (task == null || task.trim().isEmpty()) return "任务描述不能为空";
        AgentSession session = new AgentSession(UUID.randomUUID().toString(), "web", "webui", task.trim(), true);
        SESSIONS.put(session.sessionId, session);
        WEB_SESSIONS.put(session.sessionId, session);
        String guide = loadCommandGuide();
        String base = config.getSystemPrompt() != null && !config.getSystemPrompt().trim().isEmpty()
            ? config.getSystemPrompt()
            : "你是部署在 Minecraft 服务器管理机器人中的 AI 助手。你通过调用工具帮助管理员完成服务器管理任务。";
        StringBuilder sys = new StringBuilder(base)
            .append("\n【会话环境】本会话来自 WebUI 网页指挥台：没有 QQ 群上下文，查询类工具与回复正常可用，")
            .append("但执行服务器命令/群管理操作会被安全拒绝（如需执行请在 QQ 群发起）。")
            .append("回复依然使用中文，简洁清晰。")
            .append(AGENT_SELF_GUARD_PROMPT);
        if (AgentProTools.available(plugin)) sys.append(AgentProTools.promptLine());
        session.messages.add(systemMessage(sys.toString()));
        session.messages.add(userMessage("请帮我：" + task.trim()));
        final AgentSession fs = session;
        final AgentConfig fc = config;
        plugin.submitAsync(() -> runLoop(plugin, fs, fc));
        return session.sessionId;
    }

    /** 网页指挥：读取会话快照（状态 + 全部输出）。 */
    public static Map<String, Object> webSnapshot(String sessionId) {
        AgentSession session = WEB_SESSIONS.get(sessionId);
        Map<String, Object> out = new LinkedHashMap<>();
        if (session == null) return out;
        out.put("sessionId", session.sessionId);
        out.put("task", session.task);
        out.put("finished", session.finished);
        out.put("running", session.isRunning());
        out.put("waiting", session.waiting);
        out.put("stopped", session.stopped);
        out.put("stepsUsed", session.stepsUsed);
        synchronized (session.webOutput) {
            out.put("output", new ArrayList<>(session.webOutput));
        }
        return out;
    }

    /** 网页指挥：紧急停止会话。 */
    public static boolean stopWebAgent(String sessionId) {
        AgentSession session = WEB_SESSIONS.get(sessionId);
        if (session == null) return false;
        session.stopped = true;
        session.resumeRequested.set(true);
        return true;
    }

    /** 网页指挥：列出全部会话（sessionId → 摘要）。 */
    public static List<Map<String, Object>> webList() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (AgentSession session : WEB_SESSIONS.values()) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("sessionId", session.sessionId);
            item.put("task", session.task);
            item.put("finished", session.finished);
            item.put("running", session.isRunning());
            item.put("waiting", session.waiting);
            item.put("stopped", session.stopped);
            item.put("stepsUsed", session.stepsUsed);
            item.put("createdAt", session.createdAt);
            out.add(item);
        }
        out.sort((a, b) -> Long.compare((Long) b.get("createdAt"), (Long) a.get("createdAt")));
        return out;
    }

    /** 网页指挥：获取会话消息历史（AgentSession.messages）。 */
    public static List<Map<String, Object>> webSessionMessages(String sessionId) {
        AgentSession session = WEB_SESSIONS.get(sessionId);
        if (session == null) return java.util.Collections.emptyList();
        List<Map<String, Object>> out = new ArrayList<>();
        synchronized (session.messages) {
            for (JSONObject msg : session.messages) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("role", msg.getString("role"));
                item.put("content", msg.getString("content"));
                item.put("toolCallId", msg.getString("tool_call_id"));
                item.put("toolCallName", msg.getJSONObject("function") != null
                    ? msg.getJSONObject("function").getString("name") : null);
                out.add(item);
            }
        }
        return out;
    }

    /** 网页指挥：删除会话。 */
    public static boolean webDeleteSession(String sessionId) {
        AgentSession session = WEB_SESSIONS.remove(sessionId);
        if (session == null) return false;
        cancelSession(session);
        return true;
    }

    // ========================================================================
    // WebUI 配置读写（持久化到 data/agent-webui.json，不写 config.yml）
    // ========================================================================

    /** 网页指挥：读取 AI 接口配置（脱敏 apiKey）。 */
    public static JSONObject webAgentConfig(HuHoBot plugin) {
        AgentConfig config = plugin.getAgentConfig();
        JSONObject out = new JSONObject();
        if (config == null) {
            out.put("usable", false);
            return out;
        }
        out.put("usable", config.getUsable());
        out.put("enabled", config.isEnabled());
        out.put("baseUrl", config.getBaseUrl());
        out.put("apiKey", config.getApiKey() == null || config.getApiKey().isEmpty()
            ? "" : "••••••••" + config.getApiKey().substring(Math.max(0, config.getApiKey().length() - 4)));
        out.put("model", config.getModel());
        out.put("commandMode", config.getCommandMode() != null ? config.getCommandMode().name() : "AUTO");
        out.put("think", config.isThink());
        // 思考等级/参数优先从 WebUI 独立存储读取（支持 file/sqlite 后端），缺失时回退到 AgentConfig
        out.put("thinkLevel", WebUIConfigStore.thinkLevel().isEmpty() ? config.getThinkLevel() : WebUIConfigStore.thinkLevel());
        out.put("thinkParam", WebUIConfigStore.thinkParam().isEmpty() ? config.getThinkParam() : WebUIConfigStore.thinkParam());
        out.put("maxTokens", config.getMaxTokens());
        out.put("timeoutSeconds", config.getTimeoutSeconds());
        out.put("searchProvider", WebUIConfigStore.searchProvider().isEmpty() ? config.getSearchProvider() : WebUIConfigStore.searchProvider());
        out.put("searchApiUrl", WebUIConfigStore.searchApiUrl().isEmpty() ? config.getSearchApiUrl() : WebUIConfigStore.searchApiUrl());
        out.put("searchApiKey", WebUIConfigStore.searchApiKey().isEmpty()
            ? (config.getSearchApiKey() == null || config.getSearchApiKey().isEmpty()
                ? "" : "••••••••" + config.getSearchApiKey().substring(Math.max(0, config.getSearchApiKey().length() - 4)))
            : "••••••••" + WebUIConfigStore.searchApiKey().substring(Math.max(0, WebUIConfigStore.searchApiKey().length() - 4)));
        // WebUI 开关状态（联网搜索/Agent Pro），持久化在 WebUIConfigStore
        String searchEnabled = WebUIConfigStore.get("search.enabled");
        out.put("searchEnabled", searchEnabled.isEmpty()
            ? !config.getSearchProvider().trim().isEmpty() : "1".equals(searchEnabled));
        out.put("agentPro", "1".equals(WebUIConfigStore.get("agent.pro")));
        return out;
    }

    /** 网页指挥：保存 AI 接口配置（写入 WebUIConfigStore，后端由 storage.type 决定 file/sqlite）。 */
    public static JSONObject webSaveAgentConfig(HuHoBot plugin, JSONObject changes) {
        if (changes.containsKey("thinkLevel")) WebUIConfigStore.putThinkLevel(changes.getString("thinkLevel"));
        if (changes.containsKey("thinkParam")) WebUIConfigStore.putThinkParam(changes.getString("thinkParam"));
        if (changes.containsKey("searchProvider")) WebUIConfigStore.putSearchProvider(changes.getString("searchProvider"));
        if (changes.containsKey("searchApiUrl")) WebUIConfigStore.putSearchApiUrl(changes.getString("searchApiUrl"));
        if (changes.containsKey("searchApiKey")) WebUIConfigStore.putSearchApiKey(changes.getString("searchApiKey"));
        if (changes.containsKey("searchEnabled")) WebUIConfigStore.put("search.enabled", changes.getBooleanValue("searchEnabled") ? "1" : "0");
        if (changes.containsKey("agentPro")) WebUIConfigStore.put("agent.pro", changes.getBooleanValue("agentPro") ? "1" : "0");
        // baseUrl/apiKey/model/maxTokens/timeoutSeconds 由 AgentConfig（config.yml/ai.yml）管辖，此处不覆盖
        JSONObject result = new JSONObject();
        result.put("ok", true);
        result.put("config", webAgentConfig(plugin));
        return result;
    }

    /** 网页指挥：读取深度思考设置。 */
    public static JSONObject webThinkConfig(HuHoBot plugin) {
        JSONObject out = new JSONObject();
        out.put("thinkLevel", WebUIConfigStore.thinkLevel().isEmpty() ? "low" : WebUIConfigStore.thinkLevel());
        out.put("thinkParam", WebUIConfigStore.thinkParam());
        out.put("thinkLevels", THINK_LEVELS);
        return out;
    }

    /** 网页指挥：保存深度思考设置。 */
    public static JSONObject webSaveThinkConfig(HuHoBot plugin, JSONObject changes) {
        if (changes.containsKey("thinkLevel")) WebUIConfigStore.putThinkLevel(changes.getString("thinkLevel"));
        if (changes.containsKey("thinkParam")) WebUIConfigStore.putThinkParam(changes.getString("thinkParam"));
        JSONObject result = new JSONObject();
        result.put("ok", true);
        result.put("config", webThinkConfig(plugin));
        return result;
    }

    /** 网页指挥：读取联网搜索设置。 */
    public static JSONObject webSearchConfig(HuHoBot plugin) {
        AgentConfig config = plugin.getAgentConfig();
        JSONObject out = new JSONObject();
        if (config == null) {
            out.put("enabled", false);
            return out;
        }
        String provider = WebUIConfigStore.searchProvider().isEmpty() ? config.getSearchProvider() : WebUIConfigStore.searchProvider();
        out.put("enabled", !provider.trim().isEmpty());
        out.put("provider", provider);
        out.put("apiUrl", WebUIConfigStore.searchApiUrl().isEmpty() ? config.getSearchApiUrl() : WebUIConfigStore.searchApiUrl());
        String key = WebUIConfigStore.searchApiKey().isEmpty() ? config.getSearchApiKey() : WebUIConfigStore.searchApiKey();
        out.put("apiKey", key == null || key.isEmpty()
            ? "" : "••••••••" + key.substring(Math.max(0, key.length() - 4)));
        return out;
    }

    /** 网页指挥：保存联网搜索设置。 */
    public static JSONObject webSaveSearchConfig(HuHoBot plugin, JSONObject changes) {
        if (changes.containsKey("searchProvider")) WebUIConfigStore.putSearchProvider(changes.getString("searchProvider"));
        if (changes.containsKey("searchApiUrl")) WebUIConfigStore.putSearchApiUrl(changes.getString("searchApiUrl"));
        if (changes.containsKey("searchApiKey")) WebUIConfigStore.putSearchApiKey(changes.getString("searchApiKey"));
        JSONObject result = new JSONObject();
        result.put("ok", true);
        result.put("config", webSearchConfig(plugin));
        return result;
    }

    /** 网页指挥：读取用量计费信息。 */
    public static JSONObject webBillingUsage(HuHoBot plugin) {
        JSONObject out = new JSONObject();
        out.put("usedAmount", WebUIConfigStore.usedAmount());
        out.put("remainingBalance", WebUIConfigStore.remainingBalance());
        out.put("currency", WebUIConfigStore.billingCurrency().isEmpty() ? "USD" : WebUIConfigStore.billingCurrency());
        out.put("billingUrl", WebUIConfigStore.billingUrl());
        out.put("hasBillingConfig", !WebUIConfigStore.billingUrl().isEmpty());
        return out;
    }

    /** 网页指挥：保存计费接口配置。 */
    public static JSONObject webSaveBillingConfig(HuHoBot plugin, JSONObject changes) {
        if (changes.containsKey("billingUrl")) WebUIConfigStore.putBillingUrl(changes.getString("billingUrl"));
        if (changes.containsKey("currency")) WebUIConfigStore.putBillingCurrency(changes.getString("currency"));
        if (changes.containsKey("usedAmount")) WebUIConfigStore.putUsedAmount(String.valueOf(changes.getDoubleValue("usedAmount")));
        if (changes.containsKey("remainingBalance")) WebUIConfigStore.putRemainingBalance(String.valueOf(changes.getDoubleValue("remainingBalance")));
        JSONObject result = new JSONObject();
        result.put("ok", true);
        result.put("config", webBillingUsage(plugin));
        return result;
    }

    /** 网页指挥：读取上下文统计。 */
    public static JSONObject webContextStats(HuHoBot plugin) {
        AgentConfig config = plugin.getAgentConfig();
        JSONObject out = new JSONObject();
        if (config == null) {
            out.put("promptTokens", 0);
            out.put("completionTokens", 0);
            out.put("totalTokens", 0);
            out.put("maxContext", 0);
            out.put("usagePercent", 0);
            out.put("cacheHitRate", 0);
            out.put("tokensPerSecond", 0);
            return out;
        }
        int promptTokens = config.getContext() != null ? config.getContext().compressTarget : 0;
        int maxContext = config.getMaxTokens() != null ? config.getMaxTokens() : 8192;
        int pct = 0;
        if (maxContext > 0) {
            pct = (int) ((double) promptTokens / maxContext * 100);
        }
        out.put("promptTokens", promptTokens);
        out.put("completionTokens", 0);
        out.put("totalTokens", promptTokens);
        out.put("maxContext", maxContext);
        out.put("usagePercent", Math.min(100, Math.max(0, pct)));
        out.put("cacheHitRate", parseDouble(WebUIConfigStore.get("cacheHitRate"), 0));
        out.put("tokensPerSecond", parseDouble(WebUIConfigStore.get("tokensPerSecond"), 0));
        return out;
    }

    private static double parseDouble(String v, double def) {
        try { return Double.parseDouble(v); } catch (Exception ignored) { return def; }
    }

    public static AgentSession findSession(String groupOpenId, String requestUserId) {
        for (AgentSession s : SESSIONS.values()) {
            if (s.requestUserId.equals(requestUserId) && s.groupOpenId.equals(groupOpenId)) return s;
        }
        return null;
    }

    /** 手动清除同一用户在指定群的会话上下文。 */
    public static void clearSession(HuHoBot plugin, String groupOpenId, String requestUserId) {
        boolean removed = SESSIONS.values().removeIf(session -> {
            boolean matches = session.requestUserId.equals(requestUserId) && session.groupOpenId.equals(groupOpenId);
            if (matches) cancelSession(session);
            return matches;
        });
        if (removed) plugin.log_info("Agent 会话已手动清除：group=" + groupOpenId + " user=" + requestUserId);
    }

    /** 紧急停止。 */
    public static void stopAgent(HuHoBot plugin, String groupOpenId, String requestUserId) {
        int count = 0;
        for (AgentSession session : SESSIONS.values()) {
            if (session.requestUserId.equals(requestUserId) && session.groupOpenId.equals(groupOpenId) && !session.finished) {
                cancelSession(session);
                count++;
            }
        }
        plugin.log_info("Agent 紧急停止：group=" + groupOpenId + " user=" + requestUserId + " 停止了 " + count + " 个会话");
    }

    private static void cancelSession(AgentSession session) {
        session.stopped = true;
        session.awaitingApproval = null;
        if (session.pendingWait != null) session.pendingWait.cancel(false);
        session.pendingWait = null;
        session.waiting = false;
        session.resumeRequested.set(false);
        if (session.tryBeginRun()) {
            try { cancelOutstandingCalls(session); } finally { session.endRun(); }
        }
    }

    private static void cancelOutstandingCalls(AgentSession session) {
        Set<String> answered = new HashSet<>();
        for (JSONObject m : session.messages) {
            if ("tool".equals(m.getString("role")) && m.getString("tool_call_id") != null) {
                answered.add(m.getString("tool_call_id"));
            }
        }
        Set<String> unresolved = new java.util.LinkedHashSet<>();
        for (JSONObject m : session.messages) {
            if (!"assistant".equals(m.getString("role"))) continue;
            JSONArray calls = m.getJSONArray("tool_calls");
            if (calls == null) continue;
            for (int i = 0; i < calls.size(); i++) {
                JSONObject c = calls.getJSONObject(i);
                if (c == null || c.getString("id") == null) continue;
                if (!answered.contains(c.getString("id"))) unresolved.add(c.getString("id"));
            }
        }
        for (String id : unresolved) {
            session.messages.add(toolMessage(id, "任务已停止：此调用未执行或已取消，不能声称成功。"));
        }
        session.pendingToolCalls.clear();
        session.waitResult = null;
        session.finished = true;
    }

    public static void cancelAllSessions() {
        for (AgentSession session : SESSIONS.values()) cancelSession(session);
    }

    /** 自调用防护提示词：阻止 AI 通过工具再调自身/任何 LLM 接口（无限自递归根因）。 */
    private static final String AGENT_SELF_GUARD_PROMPT =
        "\n8.【严格禁止】你绝对不能调用任何会再次请求大模型/聊天补全接口的工具或命令：" +
        "不要用 run_command 执行 curl/python/node 等调用 AI API，" +
        "不要用任何脚本工具发起 chat/completions 请求，" +
        "不要尝试让另一个 AI 替你完成任务——你就是唯一的 AI。" +
        "同类无意义重复调用（相同工具+相同参数连续 3 次）会被系统强制中止。\n";

    /** 同参重复调用上限：相同 工具名+参数 连续出现达到此数量即判为死循环。 */
    private static final int TOOL_LOOP_LIMIT = 3;

    /** 最近一次工具调用指纹（用于同参重复检测）。 */
    private static String lastToolFingerprint = "";
    private static int sameToolRepeatCount = 0;

    private static JSONObject systemMessage(String content) {
        JSONObject out = new JSONObject();
        out.put("role", "system");
        out.put("content", content);
        return out;
    }

    private static JSONObject userMessage(String content) {
        JSONObject out = new JSONObject();
        out.put("role", "user");
        out.put("content", content);
        return out;
    }

    private static JSONObject assistantMessage(String content, JSONArray toolCalls) {
        JSONObject out = new JSONObject();
        out.put("role", "assistant");
        out.put("content", content);
        out.put("tool_calls", toolCalls);
        return out;
    }

    private static JSONObject toolMessage(String toolCallId, String content) {
        JSONObject out = new JSONObject();
        out.put("role", "tool");
        out.put("tool_call_id", toolCallId);
        out.put("content", content);
        return out;
    }
}
