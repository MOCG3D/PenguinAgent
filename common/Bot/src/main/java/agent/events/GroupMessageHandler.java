package agent.events;

import agent.HuHoBot;
import agent.NicknameManager;
import agent.QClient;
import agent.ai.AgentCommands;
import agent.events.commands.AdministrationCommands;
import agent.events.commands.BaseCommand;
import agent.events.commands.BindingCommands;
import agent.events.commands.ChatLogCommands;
import agent.events.commands.InventoryCommands;
import agent.events.commands.MotdCommands;
import agent.events.commands.PublicCommands;
import agent.events.commands.RegisteredCommand;
import agent.state.CommandRepositories;
import agent.state.GroupDirectory;
import agent.tools.FaceEmojiParser;
import agent.tools.MessageAttachmentParser;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;

import io.github.kloping.qqbot.impl.ListenerHost;
import io.github.kloping.qqbot.impl.message.v2.BaseGroupMessageEvent;
import io.github.kloping.qqbot.impl.message.v2.BaseMessageEvent;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** QQ 群消息事件入口，负责群限制、命令分发和全量聊天转发（Java 手写版）。 */
public class GroupMessageHandler extends ListenerHost {
    /** 入站 @ 标记：同时兼容旧格式 &lt;@id&gt; 与官方新格式 &lt;qqbot-at-user id="…" /&gt;。 */
    private static final Pattern MENTION_TAG = Pattern.compile("<qqbot-at-user\\s+id=\"[^\"]+\"\\s*/>|<@!?[^>]+>");
    /** 引用消息上下文：msgId → 被引用消息的完整描述（聊天AI 触发时注入）。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> QUOTED_CONTEXT =
        new java.util.concurrent.ConcurrentHashMap<>();

    /** 入站 msg_id 去重（官方：相同 msg_id 可能多次推送，结合 msg_seq 去重）。 */
    private static final SeenMsgIds SEEN_MSG_IDS = new SeenMsgIds(4096, 5 * 60_000L);

    /** 固定容量 + TTL 的 msg_id 去重表：record 返回 true 表示首次出现。 */
    public static final class SeenMsgIds {
        private final java.util.concurrent.ConcurrentMap<String, Long> map = new java.util.concurrent.ConcurrentHashMap<>();
        private final java.util.ArrayDeque<String> order = new java.util.ArrayDeque<>();
        private final int capacity;
        private final long ttlMs;
        private final Object lock = new Object();

        public SeenMsgIds(int capacity, long ttlMs) {
            this.capacity = capacity;
            this.ttlMs = ttlMs;
        }

        public boolean record(String id) {
            long now = System.currentTimeMillis();
            Long prev;
            synchronized (lock) {
                // 先判过期：已过期条目视为首次出现（官方 msg_id 重复推送按新事件处理）
                Long existing = map.get(id);
                if (existing != null && now - existing > ttlMs) {
                    map.remove(id);
                    order.remove(id);
                    existing = null;
                }
                prev = existing != null ? existing : map.putIfAbsent(id, now);
                if (prev == null) {
                    order.addLast(id);
                    while (order.size() > capacity) {
                        String oldest = order.pollFirst();
                        if (oldest != null) map.remove(oldest);
                    }
                }
                // 顺带清理过期项（均摊）
                while (!order.isEmpty()) {
                    Long ts = map.get(order.peekFirst());
                    if (ts != null && now - ts > ttlMs) {
                        map.remove(order.pollFirst());
                    } else {
                        break;
                    }
                }
            }
            return prev == null;
        }
    }
    private static final Pattern OPEN_ID_PATTERN = Pattern.compile("[0-9A-Fa-f]{20,}");
    private static final Pattern FACE_TYPE = Pattern.compile("<faceType=[^>]*>");
    private static final Pattern IMAGE_TAG = Pattern.compile("<image[^>]*>");
    private static final Pattern ANSI_COLOUR = Pattern.compile("\\u001B\\[[0-9;]*m");
    private static final Pattern BRACKET_COLOUR = Pattern.compile("\\[[0-9;]*m");
    private static final Pattern SECTION_COLOUR = Pattern.compile("§[0-9a-fk-orA-FK-OR]");
    private static final Pattern AMP_COLOUR = Pattern.compile("&([0-9a-fk-orA-FK-OR])");

    private final HuHoBot plugin;
    private final List<BaseCommand> commands = new CopyOnWriteArrayList<>();

    public GroupMessageHandler(HuHoBot plugin) {
        this.plugin = plugin;
        registerCommand(new PublicCommands());
        registerCommand(new AdministrationCommands());
        registerCommand(new AgentCommands());
        registerCommand(new MotdCommands());
        registerCommand(new BindingCommands());
        registerCommand(new InventoryCommands());
        registerCommand(new agent.events.commands.RecallCommands());
        registerCommand(new agent.ai.ChatAiCommands());
        registerCommand(new ChatLogCommands());
    }

    public void registerCommand(BaseCommand command) {
        commands.add(command);
    }

    /** 注册指令处理器并标记来源扩展。 */
    public void registerCommand(BaseCommand command, String source) {
        commands.add(command);
        List<RegisteredCommand> registered = command.registeredCommands();
        List<RegisteredCommand> mutableList = getRegisteredCommandsList();
        if (mutableList == null) return;
        List<RegisteredCommand> snapshot = new ArrayList<>(mutableList);
        for (RegisteredCommand rc : registered) {
            for (int index = 0; index < snapshot.size(); index++) {
                RegisteredCommand old = snapshot.get(index);
                if (old.command.equals(rc.command)) {
                    if (old.source == null) {
                        mutableList.set(index, new RegisteredCommand(old.command, old.describe, old.onlyAdmin, source));
                    }
                    break;
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private List<RegisteredCommand> getRegisteredCommandsList() {
        try {
            Field field = BaseCommand.class.getDeclaredField("allRegisteredCommands");
            field.setAccessible(true);
            return (List<RegisteredCommand>) field.get(null);
        } catch (Exception e) {
            return null;
        }
    }

    /** 汇总所有实际注册的指令，供 QQ 指令面板自动同步。 */
    public List<RegisteredCommand> registeredCommands() {
        Map<String, RegisteredCommand> distinct = new java.util.LinkedHashMap<>();
        for (BaseCommand command : commands) {
            for (RegisteredCommand rc : command.registeredCommands()) {
                distinct.putIfAbsent(rc.command, rc);
            }
        }
        List<RegisteredCommand> out = new ArrayList<>(distinct.values());
        out.sort(java.util.Comparator.comparing(c -> c.command));
        return out;
    }

    /** 公域机器人只有在被 @ 时才会收到此事件。 */
    @io.github.kloping.qqbot.impl.ListenerHost.EventReceiver
    public void onGroupMessage(GroupMessageEvent event) {
        // 官方：相同 msg_id 可能多次推送，去重（5 分钟滑动窗口，兼顾 60 分钟被动窗口内的 seq 语义）
        String inboundId = event.getRawMessage() != null ? event.getRawMessage().getId() : null;
        if (inboundId != null && !SEEN_MSG_IDS.record(inboundId)) {
            return; // 重复推送，直接忽略
        }
        String groupId = getGroupId(event);
        String content = getRawContent(event);
        // ── 语音/图片消息：转写与媒体描述仅【入聊天记录】（供 AI 事后 get_chat_history 回看），
        // 【不自动触发聊天AI】——只有 @机器人 或 引用信息 才触发（用户规则）。
        // QQ 自带转写优先（不耗 ASR 额度）；魔音/变声无转写时走 media.asr 配置通路。
        String mediaDesc = ""; // 媒体标记（语音/图片/视频），供聊天记录与 AI 回看
        String asrText = extractVoiceAsrText(event);
        if (asrText != null && !asrText.trim().isEmpty()) {
            plugin.log_info("语音已转写（仅记录，不触发AI）: " + asrText.trim());
        }
        // 富媒体处理器（真实现：OCR/ASR/缓存）优先；describeAttachments 保留兜底
        if (QClient.richMedia() != null) {
            try {
                String richDesc = QClient.richMedia().handleGroupRichMedia(event);
                if (richDesc != null && !richDesc.isEmpty()) {
                    mediaDesc = richDesc;
                } else {
                    mediaDesc = describeAttachments(event);
                }
            } catch (Throwable t) {
                plugin.log_warning("富媒体处理失败，回退内联解析: " + t.getMessage());
                mediaDesc = describeAttachments(event);
            }
        } else {
            mediaDesc = describeAttachments(event);
        }
        // 语音转写补进媒体标记（若 describeAttachments 未带出转写）
        if (asrText != null && !asrText.trim().isEmpty() && !mediaDesc.contains("转写:")) {
            if (mediaDesc.isEmpty()) mediaDesc = "[语音 转写:" + asrText.trim() + "]";
            else mediaDesc = mediaDesc.replace("未转写", "转写:" + asrText.trim());
        }
        // 图片 OCR 自动识别（提取文字入记录，供 AI 回看；不触发 AI）
        if (mediaDesc.contains("[图片") && mediaDesc.contains("url=")) {
            String ocrResult = extractImageOcrText(event);
            if (ocrResult != null && !ocrResult.trim().isEmpty()) {
                mediaDesc = mediaDesc.replace("[图片 url=", "[图片 OCR:" + ocrResult.trim() + " url=");
                plugin.log_info("图片 OCR 已识别: " + ocrResult.trim().substring(0, Math.min(80, ocrResult.trim().length())));
            }
        }
        if ((content == null || content.trim().isEmpty()) && !mediaDesc.isEmpty()) {
            // 纯媒体消息：内容用媒体标记占位，走记录但不触发 AI（无 @）
            content = mediaDesc;
        }
        if (content == null || content.trim().isEmpty()) return;

        // 缓存发送者昵称（每次收到消息都更新）
        String senderName = getSenderUsername(event);
        String senderOpenId = getSenderOpenId(event);
        if (senderName != null && !senderName.trim().isEmpty()
            && senderOpenId != null && !senderOpenId.trim().isEmpty()) {
            // put 返回"映射是否变化"；变化才落盘，避免每条消息都重写 nicknames.dat
            if (NicknameManager.put(senderName, senderOpenId)) NicknameManager.save();
        }

        // 被动缓存群成员角色：群消息的 author 自带 member_role，供审批鉴权查询
        String senderRole = null;
        try {
            if (event.getSender() != null && event.getSender().getMeta() != null) {
                senderRole = event.getSender().getMeta().getString("member_role");
            }
        } catch (Exception ignored) { }
        if (senderOpenId != null && !senderOpenId.trim().isEmpty()
            && senderRole != null && !senderRole.trim().isEmpty()) {
            CommandRepositories.memberRoles.put(groupId, senderOpenId, senderRole);
        }

        // 黑名单：直接忽略该用户的消息（平台黑名单 + 每群 AI 黑名单）
        boolean platformBlack = plugin.isBlacklistBlockMessages() && senderOpenId != null
            && !senderOpenId.trim().isEmpty() && plugin.getBlacklistOpenIds().contains(senderOpenId);
        boolean groupBlack = senderOpenId != null && !senderOpenId.trim().isEmpty()
            && agent.state.BlacklistStore.isBlocked(groupId, senderOpenId);
        if (platformBlack || groupBlack) {
            if (groupBlack && !platformBlack) {
                plugin.log_info("群级黑名单命中，忽略来自 " + senderOpenId + " 的消息");
            }
            return;
        }

        List<String> configured = plugin.getGroupOpenIdList();
        // 群列表为空或未收录该群时，收到任意消息即自动写入 bot.groups
        if (configured.isEmpty() || !configured.contains(groupId)) {
            if (plugin.addGroupOpenId(groupId)) {
                GroupDirectory.markAdded(groupId);
            }
        }
        if (!isAllowedGroup(groupId)) return;
        try {
            String plain = MENTION_TAG.matcher(content).replaceAll("").trim();
            String logText = (plain.isEmpty() ? "" : plain)
                + (mediaDesc.isEmpty() ? "" : (plain.isEmpty() ? "" : " ") + mediaDesc);
            if (!logText.trim().isEmpty()) {
                agent.chatlog.GroupChatLog.record(groupId, senderName != null ? senderName : "QQ用户", logText.trim());
            }
            // 媒体消息缓存：供后续引用（message_reference）回查
            agent.events.MediaMessageCache.put(getRawMessageId(event),
                senderName != null ? senderName : "QQ用户", plain, mediaDesc);
        } catch (Throwable ignored) { }
        // ── 引用消息解析：用户引用了一条语音/图片消息时，回查其媒体并注入提示
        try {
            String quoted = resolveQuotedMessage(event);
            if (quoted != null && !quoted.isEmpty()) {
                QUOTED_CONTEXT.put(getRawMessageId(event), quoted);
                plugin.log_info("引用消息解析: " + quoted);
            }
        } catch (Throwable ignored) { }
        // 群被动窗口固定为入站后 60 分钟
        agent.QClient.noteInbound(groupId, getRawMessageId(event));

        // QQ → 游戏：先审核再分发
        agent.events.commands.SensitiveFilter.SensitiveAuditResult moderation = plugin.audit(content);
        if (moderation.isBlocked()) {
            plugin.log_warning("已拦截一条 QQ 入站违规消息（group=" + groupId
                + "，命中=" + moderation.matchedWords.size() + " 条"
                + (moderation.aiBlocked ? "，AI复核" : "") + "）");
            if (plugin.isModerationNotifyUserEnabled()) {
                agent.QClient.replyModerationWarning(event, "你的消息包含违规内容，已被拦截。");
            }
            agent.QClient.autoRecallInbound(groupId, getRawMessageId(event), "QQ入站违禁词");
            return;
        }
        // 「记忆」命令：分页查看 / 添加 / 删除 / 清空。
        if (handleMemoryCommand(plugin, groupId, content.trim(), event)) return;
        // 「我的绑定」：绑定角色卡片图（binding.card.enabled 时）。
        if (handleBindingCardCommand(plugin, senderOpenId != null ? senderOpenId : "", content.trim(), event)) return;

        switch (dispatchCommand(event)) {
            case CUSTOM_COMMAND:
            case HANDLED:
                break;
            case NOT_HANDLED: {
                // 聊天 AI：只有「@机器人 + 非命令消息」才触发
                boolean chatAiEnabled = plugin.getChatAiEnabled();
                boolean mentioning = isMentioningBot(event, content);
                if (!chatAiEnabled || !mentioning) {
                    plugin.log_info("聊天AI未触发: enabled=" + chatAiEnabled + " mentioning=" + mentioning);
                }
                if (chatAiEnabled && mentioning) {
                    String mentionStripped = MENTION_TAG.matcher(content).replaceAll("").trim();
                    if (!mentionStripped.isEmpty()) {
                        final GroupMessageEvent finalEvent = event;
                        // 引用上下文注入：用户引用了语音/图片/文本时，把被引用内容带进 AI
                        String quoted = QUOTED_CONTEXT.remove(getRawMessageId(event));
                        String aiInput = mentionStripped;
                        if (quoted != null && !quoted.isEmpty()) {
                            aiInput = "[引用] " + quoted + "\n[用户消息] " + mentionStripped;
                            plugin.log_info("已注入引用上下文");
                        }
                        plugin.log_info("聊天AI已接手: " + aiInput);
                        final String fInput = aiInput;
                        boolean handledByChatAi = agent.ai.ChatAiManager.handle(
                            plugin, groupId,
                            senderOpenId != null ? senderOpenId : "",
                            senderName != null ? senderName : "QQ用户",
                            fInput,
                            reply -> {
                                agent.QClient.replyText(finalEvent, reply);
                                return kotlin.Unit.INSTANCE;
                            });
                        if (handledByChatAi) return;
                    }
                }
                forwardFullGroupMessage(groupId, event);
                break;
            }
        }
    }

    /** 消息是否真的 @ 了本机器人。 */
    private boolean isMentioningBot(GroupMessageEvent event, String content) {
        // 1) SDK 解析出的 mentions：botAccount=true 即机器人账号
        try {
            if (event instanceof BaseGroupMessageEvent) {
                List<?> mentions = ((BaseGroupMessageEvent) event).getMentions();
                if (mentions != null && !mentions.isEmpty()) {
                    for (Object mention : mentions) {
                        Object botAccount = null;
                        try {
                            botAccount = mention.getClass().getMethod("getBotAccount").invoke(mention);
                        } catch (Throwable ignored) { }
                        if (Boolean.TRUE.equals(botAccount)) return true;
                    }
                }
            }
        } catch (Throwable ignored) { }
        // 2) metadata 中的 mentions（部分事件版本只给 JSON）
        try {
            if (event instanceof BaseMessageEvent) {
                com.alibaba.fastjson.JSONArray array =
                    ((BaseMessageEvent<?>) event).getMetadata().getJSONArray("mentions");
                if (array != null) {
                    for (int i = 0; i < array.size(); i++) {
                        com.alibaba.fastjson.JSONObject item = array.getJSONObject(i);
                        if (item != null && item.getBooleanValue("bot")) return true;
                    }
                }
            }
        } catch (Throwable ignored) { }
        // 3) 群 @ 机器人的消息内容形如 <@!appid> 或 <@appid>
        String appid = null;
        try {
            io.github.kloping.qqbot.Starter starter = agent.QClient.getStarter();
            if (starter != null && starter.getBot() != null && starter.getBot().getConfig() != null) {
                appid = starter.getBot().getConfig().getAppid();
            }
        } catch (Throwable ignored) { }
        if (appid == null || appid.trim().isEmpty()) return false;
        return Pattern.compile("<@!?" + Pattern.quote(appid) + ">").matcher(content).find();
    }

    private boolean isAllowedGroup(String groupId) {
        List<String> allowedGroups = plugin.getGroupOpenIdList();
        return allowedGroups.isEmpty() || allowedGroups.contains(groupId);
    }

    private BaseCommand.DispatchResult dispatchCommand(GroupMessageEvent event) {
        String content = getRawContent(event) == null ? "" : getRawContent(event);
        boolean isSlashCommand = MENTION_TAG.matcher(content).replaceAll("").trim().startsWith("/");

        // 斜杠命令先让所有处理器完成内置命令匹配（禁用自定义命令回退）
        if (isSlashCommand) {
            for (BaseCommand command : commands) {
                try {
                    if (command.handleMessage(plugin, event, false) != BaseCommand.DispatchResult.NOT_HANDLED) {
                        return BaseCommand.DispatchResult.HANDLED;
                    }
                } catch (Exception error) {
                    plugin.log_error("指令处理异常: " + error.getMessage());
                }
            }
        }

        for (BaseCommand command : commands) {
            try {
                BaseCommand.DispatchResult result = command.handleMessage(plugin, event);
                if (result != BaseCommand.DispatchResult.NOT_HANDLED) return result;
            } catch (Exception error) {
                plugin.log_error("指令处理异常: " + error.getMessage());
            }
        }
        return BaseCommand.DispatchResult.NOT_HANDLED;
    }

    private void forwardFullGroupMessage(String groupId, GroupMessageEvent event) {
        boolean enabled = CommandRepositories.groupSettings.fullForwarding(groupId, plugin.getFullAmount());
        if (!enabled || !plugin.getChatFormat().getPostChat()) return;

        // 缓存发送者昵称（每次收到消息都更新）
        String rawSenderName = getSenderUsername(event) != null ? getSenderUsername(event) : "unknown";
        String senderOpenId = getSenderOpenId(event) != null ? getSenderOpenId(event) : "";
        if (!"unknown".equals(rawSenderName) && !senderOpenId.isEmpty()) {
            if (NicknameManager.put(rawSenderName, senderOpenId)) NicknameManager.save();
        }
        // 解析显示名：如果 username 是 openid，尝试从 NicknameManager 获取真实昵称
        String senderNickName;
        if (OPEN_ID_PATTERN.matcher(rawSenderName).matches() && !senderOpenId.isEmpty()) {
            String nick = NicknameManager.getNickname(senderOpenId);
            senderNickName = nick != null ? nick : "QQ用户";
        } else {
            senderNickName = rawSenderName;
        }

        // 绑定：根据用户设置决定显示名
        BindingInfoRef bindingRef = new BindingInfoRef();
        if (!senderOpenId.isEmpty()) {
            bindingRef.value = CommandRepositories.bindings.getBinding(senderOpenId);
        }
        String senderName;
        if (bindingRef.value != null) {
            senderName = "MC".equals(bindingRef.value.getMcDisplayNameMode())
                ? bindingRef.value.getPlayerName()
                : senderNickName;
        } else {
            senderName = senderNickName;
        }

        // 从原始 JSON 提取附件信息
        com.alibaba.fastjson.JSONArray attachmentsJson = null;
        try {
            if (event instanceof BaseMessageEvent) {
                attachmentsJson = ((BaseMessageEvent<?>) event).getMetadata().getJSONArray("attachments");
            }
        } catch (Throwable ignored) { }

        List<String> parts = new ArrayList<>();

        // 文本内容
        String rawContent = getRawContent(event) == null ? "" : getRawContent(event).trim();
        String textContent = IMAGE_TAG.matcher(FACE_TYPE.matcher(rawContent).replaceAll("")).replaceAll("").trim();
        if (!textContent.isEmpty()) {
            parts.add(textContent);
        }

        // 附件内容
        if (attachmentsJson != null) {
            agent.provider.ConfigProvider mediaPlugin = agent.provider.BotShared.getPluginOrNull();
            agent.ai.MediaPipeline.Config mediaConfig = mediaPlugin != null
                ? agent.ai.MediaPipeline.fromProvider(mediaPlugin)
                : new agent.ai.MediaPipeline.Config();
            for (int i = 0; i < attachmentsJson.size(); i++) {
                com.alibaba.fastjson.JSONObject att = attachmentsJson.getJSONObject(i);
                if (att == null) continue;
                String contentType = att.getString("content_type") != null ? att.getString("content_type") : "";
                String attUrlRaw = att.getString("url");
                String attUrl = attUrlRaw != null && attUrlRaw.startsWith("https") ? attUrlRaw : null;
                if ("voice".equals(contentType)) {
                    // 优先用 QQ 自带转写；没有则走 ai.yml media.asr 的语音识别通路
                    String asrText = att.getString("asr_refer_text");
                    asrText = asrText != null ? asrText.trim() : "";
                    if (asrText.isEmpty() && attUrl != null) {
                        asrText = agent.ai.MediaPipeline.transcribe(mediaConfig, attUrl);
                    }
                    parts.add(asrText != null && !asrText.isEmpty()
                        ? "[语音消息] [" + asrText + "]" : "[语音消息]");
                } else if ("image/gif".equals(contentType)) {
                    parts.add("[表情包]");
                } else if (contentType.startsWith("video/")) {
                    parts.add("[视频]");
                } else if (contentType.startsWith("image/")) {
                    // 模型不支持原生视觉时用 OCR 转文字；失败保留 [图片] 占位
                    String ocrText = attUrl != null ? agent.ai.MediaPipeline.ocr(mediaConfig, attUrl) : null;
                    parts.add(ocrText != null ? "[图片] " + ocrText : "[图片]");
                } else {
                    String filename = att.getString("filename") != null ? att.getString("filename") : "文件";
                    parts.add("[文件: " + filename + "]");
                }
            }
        }

        if (parts.isEmpty()) return;

        String message = String.join(" ", parts);

        // 解析 @提及
        Object mentionsRaw = null;
        try { mentionsRaw = event.getRawMessage().getMentions(); } catch (Throwable ignored) { }
        io.github.kloping.qqbot.entities.qqpd.User[] mentions = null;
        if (mentionsRaw instanceof io.github.kloping.qqbot.entities.qqpd.User[]) {
            mentions = (io.github.kloping.qqbot.entities.qqpd.User[]) mentionsRaw;
        }
        if (mentions != null && mentions.length > 0) {
            boolean[] nicknamesChanged = { false };
            for (io.github.kloping.qqbot.entities.qqpd.User mentionObj : mentions) {
                String mentionId = mentionObj != null ? mentionObj.getId() : null;
                String mentionName = mentionObj != null ? mentionObj.getUsername() : null;
                if (mentionId == null || mentionName == null) continue;
                if (!"unknown".equals(mentionName) && !mentionId.isEmpty()) {
                    if (NicknameManager.put(mentionName, mentionId)) nicknamesChanged[0] = true;
                }
                agent.datapack.BindingInfo mentionBinding = CommandRepositories.bindings.getBinding(mentionId);
                String displayName;
                if (mentionBinding != null && "MC".equals(mentionBinding.getMcDisplayNameMode())) {
                    displayName = mentionBinding.getPlayerName();
                } else if (OPEN_ID_PATTERN.matcher(mentionName).matches() && !mentionId.isEmpty()) {
                    String nick = NicknameManager.getNickname(mentionId);
                    displayName = nick != null ? nick : "QQ用户";
                } else {
                    displayName = mentionName;
                }
                message = message
                    .replace("<@!" + mentionId + ">", "@" + displayName)
                    .replace("<@" + mentionId + ">", "@" + displayName)
                    .replace("<" + mentionId + ">", "@" + displayName)
                    .replace(mentionId, "@" + displayName);
            }
            // 一条消息里可能有多个新昵称，循环结束后统一落盘一次
            if (nicknamesChanged[0]) NicknameManager.save();
        }

        // 清理消息中残留的 raw openid 文本
        message = OPEN_ID_PATTERN.matcher(message).replaceAll("");

        // 解析表情和附件标签
        message = MessageAttachmentParser.parse(message);
        message = FaceEmojiParser.parse(message);

        String filtered = plugin.auditText(message);

        // 清理终端格式化代码
        String cleaned = SECTION_COLOUR.matcher(
            BRACKET_COLOUR.matcher(
                ANSI_COLOUR.matcher(filtered).replaceAll("")).replaceAll("")).replaceAll("");

        // 检测在线玩家名，用 §9（蓝色）包裹，前面加 @；跳过发送者自己
        List<String> onlinePlayers = plugin.getOnlineList();
        String highlighted = cleaned;
        List<String> mentionedPlayers = new ArrayList<>();
        for (String playerName : onlinePlayers) {
            if (playerName.length() < 2) continue;
            if (playerName.equals(senderName)) continue;
            if (cleaned.contains(playerName)) {
                mentionedPlayers.add(playerName);
                highlighted = highlighted.replace(playerName, "§9@" + playerName + "§r");
            }
        }

        String formatted = plugin.applyPlaceholders(
            bindingRef.value != null ? bindingRef.value.getPlayerName() : null,
            plugin.formatGroupMessage(senderName, highlighted));
        Matcher m = AMP_COLOUR.matcher(formatted);
        StringBuffer colored = new StringBuffer();
        while (m.find()) {
            m.appendReplacement(colored, "§" + m.group(1).toLowerCase());
        }
        m.appendTail(colored);
        plugin.broadcastMessage(colored.toString(), mentionedPlayers);
    }

    /** 仅为了让 lambda 可变更的绑定持有者。 */
    private static final class BindingInfoRef {
        agent.datapack.BindingInfo value;
    }

    private static String getGroupId(GroupMessageEvent event) {
        try {
            String oid = event.getGroupOpenId();
            if (oid != null && !oid.isEmpty()) return oid;
        } catch (Throwable ignored) { }
        try { return event.getGroupId(); } catch (Throwable ignored) { }
        return "";
    }

    /**
     * 生成消息附件的媒体标记串（[语音 url=… 转写:…]/[图片 url=…]/[视频 url=…]）。
     * 兼容官方 content_type（image/png、voice）与 SDK toString 的简写（pic）。
     * 语音优先 QQ 自带转写；无转写记"未转写"（AI 可用 transcribe_voice 回查）。
     */
    private static String describeAttachments(GroupMessageEvent event) {
        StringBuilder sb = new StringBuilder();
        try {
            com.alibaba.fastjson.JSONArray atts = null;
            if (event instanceof BaseMessageEvent) {
                atts = ((BaseMessageEvent<?>) event).getMetadata().getJSONArray("attachments");
            }
            if (atts == null) return "";
            for (int i = 0; i < atts.size(); i++) {
                com.alibaba.fastjson.JSONObject att = atts.getJSONObject(i);
                if (att == null) continue;
                String ct = att.getString("content_type") != null ? att.getString("content_type") : "";
                String u = att.getString("url");
                String fn = att.getString("filename") != null ? att.getString("filename") : "";
                boolean isVoice = ct.contains("voice");
                boolean isImage = ct.startsWith("image/") || ct.equalsIgnoreCase("pic")
                    || (!isVoice && !fn.isEmpty() && fn.matches("(?i).+\\.(png|jpe?g|gif|webp|bmp)"));
                boolean isVideo = ct.startsWith("video/") || (!isVoice && !isImage && fn.matches("(?i).+\\.mp4"));
                if (isVoice) {
                    String asr = att.getString("asr_refer_text");
                    sb.append("[语音").append(u != null ? " url=" + u : "")
                        .append(asr != null && !asr.trim().isEmpty() ? " 转写:" + asr.trim() : " 未转写")
                        .append("]");
                } else if (isImage) {
                    sb.append("[图片").append(u != null ? " url=" + u : (fn.isEmpty() ? "" : " file=" + fn)).append("]");
                } else if (isVideo) {
                    sb.append("[视频").append(u != null ? " url=" + u : "").append("]");
                }
            }
        } catch (Throwable ignored) { }
        return sb.toString();
    }

    /** 提取图片附件的 OCR 识别结果（media.ocr 配置通路）。无配置或失败返回 null。 */
    private static String extractImageOcrText(GroupMessageEvent event) {
        try {
            com.alibaba.fastjson.JSONArray atts = null;
            if (event instanceof BaseMessageEvent) {
                atts = ((BaseMessageEvent<?>) event).getMetadata().getJSONArray("attachments");
            }
            if (atts == null) return null;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < atts.size(); i++) {
                com.alibaba.fastjson.JSONObject att = atts.getJSONObject(i);
                if (att == null) continue;
                String ct = att.getString("content_type") != null ? att.getString("content_type") : "";
                if (!ct.startsWith("image/")) continue;
                String url = att.getString("url");
                if (url == null || !url.startsWith("https")) continue;
                agent.provider.ConfigProvider p = agent.provider.BotShared.getPluginOrNull();
                agent.ai.MediaPipeline.Config cfg = p != null
                    ? agent.ai.MediaPipeline.fromProvider(p)
                    : new agent.ai.MediaPipeline.Config();
                if (!cfg.getOcrReady()) return null;
                String text = agent.ai.MediaPipeline.ocr(cfg, url);
                if (text != null && !text.trim().isEmpty()) {
                    if (sb.length() > 0) sb.append(" | ");
                    sb.append(text.trim());
                }
            }
            return sb.length() > 0 ? sb.toString() : null;
        } catch (Throwable ignored) { }
        return null;
    }

    /** 提取语音附件的转写文本：QQ 自带 asr_refer_text 优先，缺失回退 media.asr 配置通路。 */
    private static String extractVoiceAsrText(GroupMessageEvent event) {
        try {
            com.alibaba.fastjson.JSONArray attachments = null;
            if (event instanceof BaseMessageEvent) {
                attachments = ((BaseMessageEvent<?>) event).getMetadata().getJSONArray("attachments");
            }
            if (attachments == null) return null;
            for (int i = 0; i < attachments.size(); i++) {
                com.alibaba.fastjson.JSONObject att = attachments.getJSONObject(i);
                if (att == null) continue;
                String contentType = att.getString("content_type") != null ? att.getString("content_type") : "";
                if (!contentType.contains("voice")) continue;
                String asr = att.getString("asr_refer_text");
                if (asr != null && !asr.trim().isEmpty()) return asr.trim();
                // 无 QQ 转写（例如魔音/变声语音）：走配置的 ASR 通路
                String url = att.getString("url");
                if (url != null && url.startsWith("https")) {
                    agent.provider.ConfigProvider mediaPlugin = agent.provider.BotShared.getPluginOrNull();
                    agent.ai.MediaPipeline.Config mediaConfig = mediaPlugin != null
                        ? agent.ai.MediaPipeline.fromProvider(mediaPlugin)
                        : new agent.ai.MediaPipeline.Config();
                    String text = agent.ai.MediaPipeline.transcribe(mediaConfig, url);
                    if (text != null && !text.trim().isEmpty()) return text.trim();
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /**
     * 解析引用消息：从 metadata 的 message_reference / message_scene.ext(msg_idx) 提取被引用消息 ID，
     * 回查 MediaMessageCache 得到完整描述（含语音转写/图片 URL）。
     */
    private static String resolveQuotedMessage(GroupMessageEvent event) {
        String refId = null;
        try {
            if (event instanceof BaseMessageEvent) {
                com.alibaba.fastjson.JSONObject meta = ((BaseMessageEvent<?>) event).getMetadata();
                if (meta != null) {
                    com.alibaba.fastjson.JSONObject ref = meta.getJSONObject("message_reference");
                    if (ref != null && ref.getString("message_id") != null) {
                        refId = ref.getString("message_id");
                    }
                    if (refId == null && meta.getJSONObject("message_scene") != null) {
                        com.alibaba.fastjson.JSONArray ext = meta.getJSONObject("message_scene").getJSONArray("ext");
                        if (ext != null) {
                            for (int i = 0; i < ext.size(); i++) {
                                com.alibaba.fastjson.JSONObject e = ext.getJSONObject(i);
                                if (e == null) continue;
                                String k = e.getString("key");
                                String v = e.getString("value");
                                if ("msg_idx".equals(k) && v != null && !v.isEmpty()) {
                                    refId = "IDX:" + v; // 索引型引用：按消息顺序回查
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) { }
        if (refId == null) return null;
        if (refId.startsWith("IDX:")) {
            // 索引型：取该群最近媒体消息（简化：最近一条媒体消息即大概率是被引用的）
            return MediaMessageCache.describeRecent();
        }
        return MediaMessageCache.describe(refId);
    }

    private static String getRawContent(GroupMessageEvent event) {
        try { return event.getRawMessage().getContent(); } catch (Throwable t) { return null; }
    }

    private static String getRawMessageId(GroupMessageEvent event) {
        try {
            String id = event.getRawMessage().getId();
            return id != null ? id : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static String getSenderUsername(GroupMessageEvent event) {
        try { return event.getSender() != null ? event.getSender().getUsername() : null; }
        catch (Throwable t) { return null; }
    }

    private static String getSenderOpenId(GroupMessageEvent event) {
        try {
            if (event.getSender() != null) {
                String openid = event.getSender().getOpenid();
                if (openid != null && !openid.isEmpty()) return openid;
                return event.getSender().getId();
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /**
     * 「记忆」命令处理：查看（分页）/ 添加 / 删除 / 清空。
     */
    private static boolean handleMemoryCommand(HuHoBot plugin, String groupId, String content,
                                               GroupMessageEvent event) {
        if (!plugin.isAgentMemoryEnabled()) return false;
        String trimmed = content.trim();
        boolean isList = "记忆".equals(trimmed) || trimmed.startsWith("记忆 ");
        boolean isAdd = trimmed.startsWith("记忆添加 ");
        boolean isDel = "记忆删除".equals(trimmed) || trimmed.startsWith("记忆删除 ");
        boolean isClear = "记忆清空".equals(trimmed);
        if (!isList && !isAdd && !isDel && !isClear) return false;
        if (isList && trimmed.startsWith("记忆 ")) {
            try {
                Integer.parseInt(trimmed.substring(3).trim());
            } catch (NumberFormatException e) {
                return false;
            }
        }
        final int pageSize = 8;
        final GroupMessageEvent finalEvent = event;
        final HuHoBot finalPlugin = plugin;
        ReplyFunc reply = text -> {
            try {
                agent.QClient.replyText(finalEvent, text);
            } catch (Throwable t) {
                finalPlugin.log_warning("记忆命令回复失败: " + t.getMessage());
            }
        };
        if (isList) {
            String pageStr = trimmed.contains(" ") ? trimmed.substring(trimmed.indexOf(' ') + 1).trim() : "";
            int pageArg = 1;
            try { pageArg = Integer.parseInt(pageStr); } catch (NumberFormatException ignored) { }
            List<agent.ai.MemoryStore.Entry> items = agent.ai.MemoryStore.list(groupId);
            if (items.isEmpty()) {
                reply.invoke("本群还没有 AI 记忆。AI 会在需要时自动保存，也可以用「记忆添加 <内容>」手动添加。");
                return true;
            }
            int totalPages = (items.size() + pageSize - 1) / pageSize;
            int page = Math.min(Math.max(pageArg, 1), totalPages);
            StringBuilder sb = new StringBuilder("AI 记忆（第 ").append(page).append('/').append(totalPages)
                .append(" 页，共 ").append(items.size()).append(" 条）\n");
            int start = (page - 1) * pageSize;
            for (int i = start; i < Math.min(start + pageSize, items.size()); i++) {
                agent.ai.MemoryStore.Entry e = items.get(i);
                String text = e.getText() != null && e.getText().length() > 60 ? e.getText().substring(0, 60) : e.getText();
                sb.append(i + 1).append(". ").append(text).append('\n');
            }
            if (page < totalPages) sb.append("发送「记忆 ").append(page + 1).append("」查看下一页");
            reply.invoke(sb.toString().replaceAll("\\s+$", ""));
        } else if (isAdd) {
            String text = trimmed.substring("记忆添加 ".length()).trim();
            if (text.isEmpty()) {
                reply.invoke("用法：记忆添加 <内容>");
                return true;
            }
            reply.invoke(agent.ai.MemoryStore.add(groupId, text) ? "已保存记忆" : "该记忆已存在或内容为空");
        } else if (isDel) {
            String arg = trimmed.startsWith("记忆删除 ") ? trimmed.substring("记忆删除 ".length()).trim() : "";
            if ("全部".equals(arg) || "all".equals(arg)) {
                agent.ai.MemoryStore.clear(groupId);
                reply.invoke("已清空本群全部记忆");
                return true;
            }
            Integer idx = null;
            try { idx = Integer.parseInt(arg); } catch (NumberFormatException ignored) { }
            if (idx == null) {
                reply.invoke("用法：记忆删除 <序号> 或 记忆删除 全部");
                return true;
            }
            reply.invoke(agent.ai.MemoryStore.removeAt(groupId, idx)
                ? "已删除第 " + idx + " 条记忆" : "序号 " + idx + " 不存在");
        } else if (isClear) {
            agent.ai.MemoryStore.clear(groupId);
            reply.invoke("已清空本群全部记忆");
        }
        return true;
    }

    private interface ReplyFunc {
        void invoke(String text);
    }

    /** 「我的绑定」：渲染并回复个人绑定卡片图。 */
    private static boolean handleBindingCardCommand(HuHoBot plugin, String userId, String content,
                                                    GroupMessageEvent event) {
        if (!"我的绑定".equals(content)) return false;
        if (!plugin.isBindingCardEnabled()) return false;
        if (userId == null || userId.trim().isEmpty()) return false;
        byte[] png = plugin.getBindingCardImage(userId);
        if (png == null) {
            try {
                agent.QClient.replyText(event, "你还没有绑定角色，先发「绑定 <游戏ID>」完成绑定。");
            } catch (Throwable ignored) { }
            return true;
        }
        try {
            io.github.kloping.qqbot.entities.ex.msg.MessageChain chain =
                new io.github.kloping.qqbot.entities.ex.msg.MessageChain()
                    .text(" ")
                    .image(png);
            event.sendMessage(chain);
        } catch (Throwable error) {
            plugin.log_warning("绑定卡片发送失败: " + error.getMessage());
        }
        return true;
    }
}
