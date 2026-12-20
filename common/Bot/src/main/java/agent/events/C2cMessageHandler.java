package agent.events;

import agent.HuHoBot;
import agent.NicknameManager;
import agent.QClient;
import agent.ai.ChatAiManager;
import agent.datapack.BindingInfo;
import agent.state.CommandRepositories;
import java.util.ArrayList;
import java.util.List;
import io.github.kloping.qqbot.impl.ListenerHost;
import io.github.kloping.qqbot.api.v2.FriendMessageEvent;
import io.github.kloping.qqbot.api.v2.C2cMsgReceiveEvent;
import io.github.kloping.qqbot.api.v2.C2cMsgRejectEvent;
import io.github.kloping.qqbot.entities.qqpd.message.RawMessage;

/**
 * QQ 单聊（C2C）消息事件入口。
 *
 * 与 {@link GroupMessageHandler} 的差别：
 * <ul>
 *   <li>没有群限制（bot.groups / isAllowedGroup），任何人都可以私聊机器人；</li>
 *   <li>不需要 @机器人 才触发——私聊本身就是对机器人说话；</li>
 *   <li>内置命令集与群聊共用一套 {@link agent.events.commands.BaseCommand}，
 *       通过 {@link #dispatchC2c} 独立分发（BaseCommand 依赖 GroupMessageEvent，
 *       因此单聊侧只暴露不依赖群事件的能力：帮助 / 绑定 / 记忆 / AI 对话）；</li>
 *   <li>转发目标是用户而非群。</li>
 * </ul>
 *
 * 需要在 QQ 开放平台后台为机器人开启「单聊」场景；Intents 已由
 * {@link QClient} 订阅 {@code GROUP_AND_C2C_EVENT}。
 */
public class C2cMessageHandler extends ListenerHost {
    /** 单聊虚拟群键前缀：复用群级配置（命令开关/全量转发）时区分场景。 */
    public static final String C2C_KEY_PREFIX = "c2c:";

    private final HuHoBot plugin;

    public C2cMessageHandler(HuHoBot plugin) {
        this.plugin = plugin;
    }

    /** 用户在资料卡开启「主动消息」推送开关时触发（官方 C2C_MSG_RECEIVE，Intent GROUP_AND_C2C_EVENT）。 */
    @io.github.kloping.qqbot.impl.ListenerHost.EventReceiver
    public void onC2cPushReceive(C2cMsgReceiveEvent event) {
        String openid = null;
        try { openid = event.getOpenId(); } catch (Throwable ignored) { }
        QClient.noteC2cPushOptIn(openid, true);
        plugin.log_info("用户 " + openid + " 已开启主动消息推送，可向其发送主动消息");
    }

    /** 用户在资料卡关闭「主动消息」推送开关时触发（官方 C2C_MSG_REJECT）。关闭后主动消息一律发送失败。 */
    @io.github.kloping.qqbot.impl.ListenerHost.EventReceiver
    public void onC2cPushReject(C2cMsgRejectEvent event) {
        String openid = null;
        try { openid = event.getOpenId(); } catch (Throwable ignored) { }
        QClient.noteC2cPushOptIn(openid, false);
        plugin.log_info("用户 " + openid + " 已关闭主动消息推送，后续主动消息将不再发送");
    }

    /**
     * SDK 单聊事件入口（QQ 官方 API v2：C2C_MESSAGE_RECEIVE）。
     *
     * 负责从事件里提取 发送者/昵称/文本/附件，把语音走 QQ 自带转写
     * （asr_refer_text，缺失时回退 ai.yml media.asr 通路），图片走 OCR，
     * 然后把组装后的文本交给 {@link #onC2cMessage} 复用同一套命令/AI/记忆流程。
     */
    @io.github.kloping.qqbot.impl.ListenerHost.EventReceiver
    public void onFriendMessage(FriendMessageEvent event) {
        String uid = null;
        try {
            if (event.getSender() != null) {
                uid = event.getSender().getOpenid();
                if (uid == null || uid.isEmpty()) uid = event.getSender().getId();
            }
        } catch (Throwable ignored) { }
        if (uid == null || uid.trim().isEmpty()) return;

        // 昵称：v2 单聊 Contact 不带 username，从 metadata 兜底
        String nick = null;
        try {
            if (event.getSender() != null && event.getSender().getMeta() != null) {
                com.alibaba.fastjson.JSONObject meta = event.getSender().getMeta();
                nick = meta.getString("username");
                if (nick == null || nick.isEmpty()) nick = meta.getString("nickname");
            }
        } catch (Throwable ignored) { }
        if (nick == null || nick.trim().isEmpty()) nick = "QQ用户";

        // FriendMessageEvent 接口不暴露 raw 访问，实现类 BaseFriendMessageEvent 才有
        final io.github.kloping.qqbot.impl.message.v2.BaseFriendMessageEvent base =
            event instanceof io.github.kloping.qqbot.impl.message.v2.BaseFriendMessageEvent
                ? (io.github.kloping.qqbot.impl.message.v2.BaseFriendMessageEvent) event : null;

        String messageId = null;
        if (base != null) {
            try { messageId = base.getMsgId(); } catch (Throwable ignored) { }
            if (messageId == null || messageId.isEmpty()) {
                try { messageId = base.getRawMessage().getId(); } catch (Throwable ignored) { }
            }
        }

        // 文本 + 附件组装（与群聊同一套占位/转写语义）
        List<String> parts = new ArrayList<>();
        String text = null;
        if (base != null) {
            try { text = base.getRawMessage().getContent(); } catch (Throwable ignored) { }
        }
        if (text != null && !text.trim().isEmpty()) parts.add(text.trim());

        try {
            RawMessage raw = base != null ? base.getRawMessage() : null;
            io.github.kloping.qqbot.entities.qqpd.message.MessageAttachment[] attachments = raw != null ? raw.getAttachments() : null;
            if (attachments != null && attachments.length > 0) {
                agent.provider.ConfigProvider mediaPlugin = agent.provider.BotShared.getPluginOrNull();
                agent.ai.MediaPipeline.Config mediaConfig = mediaPlugin != null
                    ? agent.ai.MediaPipeline.fromProvider(mediaPlugin)
                    : new agent.ai.MediaPipeline.Config();
                for (io.github.kloping.qqbot.entities.qqpd.message.MessageAttachment att : attachments) {
                    if (att == null) continue;
                    String contentType = att.getContent_type() != null ? att.getContent_type() : "";
                    String attUrlRaw = att.getUrl();
                    String attUrl = attUrlRaw != null && attUrlRaw.startsWith("https") ? attUrlRaw : null;
                    if ("voice".equals(contentType)) {
                        // 优先 QQ 自带转写；缺失走 media.asr 通路；都没有保留 [语音] 占位
                        String asrText = att.getAsr_refer_text();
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
                        String ocrText = attUrl != null ? agent.ai.MediaPipeline.ocr(mediaConfig, attUrl) : null;
                        parts.add(ocrText != null ? "[图片] " + ocrText : "[图片]");
                    } else {
                        String filename = att.getFilename() != null ? att.getFilename() : "文件";
                        parts.add("[文件: " + filename + "]");
                    }
                }
            }
        } catch (Throwable t) {
            plugin.log_warning("单聊附件解析失败: " + t.getMessage());
        }

        if (parts.isEmpty()) return;
        onC2cMessage(uid, nick, String.join(" ", parts), messageId);
    }

    /** 单聊消息入口：由 QClient 的 SDK 事件适配器调用。 */
    public void onC2cMessage(String userOpenId, String userName, String content, String messageId) {
        if (content == null || content.trim().isEmpty()) return;
        final String uid = userOpenId == null ? "" : userOpenId.trim();
        final String nick = (userName == null || userName.trim().isEmpty()) ? "QQ用户" : userName.trim();
        final String text = content.trim();

        // 昵称缓存（供 AI/绑定识别）
        if (!uid.isEmpty() && !"QQ用户".equals(nick) && NicknameManager.put(nick, uid)) {
            NicknameManager.save();
        }

        // 黑名单：直接忽略
        if (plugin.isBlacklistBlockMessages() && !uid.isEmpty()
            && plugin.getBlacklistOpenIds().contains(uid)) {
            return;
        }

        // 单聊被动窗口（受 QQ 频控：单聊 60 分钟 4 条被动）
        QClient.noteInbound(C2C_KEY_PREFIX + uid, messageId == null ? "" : messageId);

        // 敏感词审核
        agent.events.commands.SensitiveFilter.SensitiveAuditResult moderation = plugin.audit(text);
        if (moderation.isBlocked()) {
            plugin.log_warning("已拦截一条 QQ 单聊违规消息（openid=" + uid
                + "，命中=" + moderation.matchedWords.size() + " 条"
                + (moderation.aiBlocked ? "，AI复核" : "") + "）");
            // 审核自动撤回：单聊撤回机器人无需管理员身份（官方 api-v2 撤回接口）
            if (plugin.isModerationAutoRecallEnabled() && messageId != null && !messageId.isEmpty()) {
                QClient.recallC2cMessage(uid, messageId);
            }
            if (plugin.isModerationNotifyUserEnabled()) {
                reply(uid, "你的消息包含违规内容，已被拦截。");
            }
            return;
        }

        // 记忆命令（与群聊同一套语义）
        if (handleMemory(text, uid)) return;

        // 内置单聊命令
        if (dispatchC2c(text, uid, nick)) return;

        // 聊天 AI：私聊无需 @，直接触发
        if (plugin.getChatAiEnabled()) {
            final String replyTarget = uid;
            try {
                boolean handled = ChatAiManager.handle(
                    plugin, C2C_KEY_PREFIX + replyTarget,
                    replyTarget, nick, text,
                    reply -> {
                        reply(replyTarget, reply);
                        return kotlin.Unit.INSTANCE;
                    });
                if (handled) return;
            } catch (Throwable t) {
                plugin.log_warning("单聊 AI 处理失败: " + t.getMessage());
            }
        }

        // 兜底：原样转发到游戏（不落群日志）
        if (!text.isEmpty()) {
            plugin.broadcastMessage("[QQ私聊] " + nick + ": " + text);
        }
    }

    /** 单聊内置命令分发。返回 true 表示已消费。 */
    private boolean dispatchC2c(String text, String uid, String nick) {
        if (!text.startsWith("/")) return false;
        String body = text.substring(1).trim();

        // /帮助 —— 复用群聊帮助（不含群管命令）
        if ("帮助".equals(body) || "help".equalsIgnoreCase(body)) {
            reply(uid, buildC2cHelp());
            return true;
        }
        // /我的绑定
        if ("我的绑定".equals(body)) {
            BindingInfo binding = CommandRepositories.bindings.getBinding(uid);
            String currentName = (binding == null || binding.getPlayerNames().isEmpty())
                ? "" : binding.getPlayerNames().get(0);
            if (currentName.isEmpty()) {
                reply(uid, "你还没有绑定游戏角色，发送 /绑定 <角色名> 即可绑定。");
            } else {
                reply(uid, "你当前绑定的角色：" + currentName);
            }
            return true;
        }
        // /绑定 <角色名>
        if (body.startsWith("绑定 ") || body.startsWith("绑定")) {
            String name = body.length() > 2 ? body.substring(2).trim() : "";
            if (name.isEmpty()) {
                reply(uid, "用法：/绑定 <角色名>");
                return true;
            }
            try {
                agent.state.BindResult result = CommandRepositories.bindings.addBinding(uid, name);
                if (result == agent.state.BindResult.SUCCESS || result == agent.state.BindResult.ALREADY_BOUND) {
                    NicknameManager.put(nick, uid);
                    reply(uid, "绑定成功，当前角色：" + name);
                } else if (result == agent.state.BindResult.PLAYER_TAKEN) {
                    reply(uid, "该角色已被其他用户绑定。");
                } else if (result == agent.state.BindResult.LIMIT_REACHED) {
                    reply(uid, "绑定数量已达上限。");
                } else {
                    reply(uid, "角色名无效，请检查后重试。");
                }
            } catch (Throwable t) {
                plugin.log_warning("单聊绑定失败: " + t.getMessage());
                reply(uid, "绑定失败，请稍后再试。");
            }
            return true;
        }
        // /解绑
        if ("解绑".equals(body)) {
            BindingInfo binding = CommandRepositories.bindings.getBinding(uid);
            boolean hasBinding = binding != null && !binding.getPlayerNames().isEmpty();
            if (!hasBinding) {
                reply(uid, "你还没有绑定角色。");
                return true;
            }
            try {
                if (CommandRepositories.bindings.removeBinding(uid)) {
                    reply(uid, "已解除绑定。");
                } else {
                    reply(uid, "解绑失败，请稍后再试。");
                }
            } catch (Throwable t) {
                plugin.log_warning("单聊解绑失败: " + t.getMessage());
                reply(uid, "解绑失败，请稍后再试。");
            }
            return true;
        }
        // /清除记忆 / /清空记忆 等记忆清空
        if ("记忆清空".equals(body)) {
            if (plugin.getAgentMemoryGraphEnabled()) {
                agent.ai.MemoryTools.forgetAll(plugin, C2C_KEY_PREFIX + uid);
                reply(uid, "已清空你的记忆。");
            } else {
                reply(uid, "记忆功能未启用。");
            }
            return true;
        }
        return false;
    }

    /** 记忆命令（添加/查看/删除），与群聊语义一致。 */
    private boolean handleMemory(String text, String uid) {
        if (!plugin.getAgentMemoryGraphEnabled()) return false;
        if (!text.startsWith("记忆")) return false;

        final String bank = c2cBank(uid);
        if ("记忆".equals(text) || text.startsWith("记忆 ")) {
            String pageArg = text.length() > 2 ? text.substring(2).trim() : "1";
            int page = 1;
            try { page = Integer.parseInt(pageArg); } catch (NumberFormatException ignored) { }
            try {
                java.util.List<agent.ai.MemoryGraph.Node> all =
                    agent.ai.MemoryTools.graph(plugin, bank).all();
                if (all.isEmpty()) {
                    reply(uid, "你还没有任何记忆。");
                    return true;
                }
                final int pageSize = 10;
                int totalPages = (all.size() + pageSize - 1) / pageSize;
                int current = Math.min(Math.max(page, 1), totalPages);
                StringBuilder sb = new StringBuilder("你的记忆（第 ").append(current).append('/')
                    .append(totalPages).append(" 页，共 ").append(all.size()).append(" 条）：\n");
                int start = (current - 1) * pageSize;
                for (int i = start; i < Math.min(start + pageSize, all.size()); i++) {
                    agent.ai.MemoryGraph.Node node = all.get(i);
                    sb.append("- ").append(node.title).append("：").append(node.body).append('\n');
                }
                if (current < totalPages) sb.append("发送「记忆 ").append(current + 1).append("」查看下一页");
                reply(uid, sb.toString().replaceAll("\\s+$", ""));
            } catch (Throwable t) {
                plugin.log_warning("单聊记忆查看失败: " + t.getMessage());
                reply(uid, "查看失败，请稍后再试。");
            }
            return true;
        }
        if (text.startsWith("记忆添加 ")) {
            String body = text.substring(5).trim();
            if (body.isEmpty()) { reply(uid, "用法：记忆添加 <内容>"); return true; }
            try {
                agent.ai.MemoryTools.graph(plugin, bank).create(body, body, java.util.Collections.emptyList());
                reply(uid, "已记住：" + body);
            } catch (Throwable t) {
                plugin.log_warning("单聊记忆添加失败: " + t.getMessage());
                reply(uid, "记忆失败，请稍后再试。");
            }
            return true;
        }
        if ("记忆删除".equals(text) || text.startsWith("记忆删除 ")) {
            String key = text.length() > 4 ? text.substring(4).trim() : "";
            if (key.isEmpty()) { reply(uid, "用法：记忆删除 <标题或内容>"); return true; }
            try {
                agent.ai.MemoryGraph graph = agent.ai.MemoryTools.graph(plugin, bank);
                String matchedId = null;
                for (agent.ai.MemoryGraph.Node node : graph.all()) {
                    if (key.equals(node.title) || key.equals(node.body)) { matchedId = node.id; break; }
                }
                if (matchedId == null) {
                    for (agent.ai.MemoryGraph.Node node : graph.all()) {
                        if (node.title != null && node.title.contains(key)) { matchedId = node.id; break; }
                        if (node.body != null && node.body.contains(key)) { matchedId = node.id; break; }
                    }
                }
                boolean removed = matchedId != null && graph.remove(matchedId);
                reply(uid, removed ? "已删除记忆：" + key : "没有找到匹配的记忆。");
            } catch (Throwable t) {
                plugin.log_warning("单聊记忆删除失败: " + t.getMessage());
                reply(uid, "删除失败，请稍后再试。");
            }
            return true;
        }
        if ("记忆清空".equals(text)) {
            try {
                agent.ai.MemoryTools.forgetAll(plugin, bank);
                reply(uid, "已清空你的记忆。");
            } catch (Throwable t) {
                plugin.log_warning("单聊记忆清空失败: " + t.getMessage());
                reply(uid, "清空失败，请稍后再试。");
            }
            return true;
        }
        return false;
    }

    /**
     * 单聊记忆库名：bank 校验只允许 [A-Za-z0-9_-]{1,32}，
     * openId 可能超出长度或含其他字符，用 MD5 派生 16 位十六进制稳定短名。
     */
    private static String c2cBank(String uid) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(("c2c:" + uid).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", digest[i]));
            }
            return "c2c-" + hex;
        } catch (java.security.NoSuchAlgorithmException e) {
            String fallback = "c2c-" + String.valueOf(uid.hashCode());
            return fallback.length() > 32 ? fallback.substring(0, 32) : fallback;
        }
    }

    private String buildC2cHelp() {
        return "可用命令：\n"
            + "/绑定 <角色名>  绑定游戏角色\n"
            + "/我的绑定  查看当前绑定角色\n"
            + "/解绑  解除角色绑定\n"
            + "/记忆 [页码]  查看记忆\n"
            + "/记忆添加 <内容>  记住一件事\n"
            + "/记忆删除 <内容>  删除一条记忆\n"
            + "/记忆清空  清空全部记忆\n"
            + "直接发送文字即可与 AI 对话。";
    }

    /** 发送单聊消息（走 QClient，受被动窗口与频控约束）。 */
    private void reply(String uid, String text) {
        QClient.sendTextToC2c(uid, text);
    }
}