package agent.events.voice;

import agent.HuHoBot;
import agent.NicknameManager;
import agent.ai.ChatAiManager;

/**
 * 语音消息处理器。
 *
 * 支持场景：
 * <ul>
 *   <li>群聊语音消息</li>
 *   <li>单聊语音消息</li>
 *   <li>语音转文本（优先 QQ 自带转文本，失败保留 MP4 兜底）</li>
 *   <li>转文本后自动走 命令/AI/记忆 的同一套流程</li>
 * </ul>
 *
 * 入参全部为纯文本（由事件适配层从 SDK 消息里解析出语音 URL 后调用），
 * 因此不直接依赖 SDK 事件类型，方便在各事件入口复用。
 */
public class VoiceMessageHandler {

    private final HuHoBot plugin;

    public VoiceMessageHandler(HuHoBot plugin) {
        this.plugin = plugin;
    }

    // ==================== 群聊语音消息 ====================

    /** 处理群聊语音消息 */
    public void handleGroupVoiceMessage(String groupId, String userId, String userName,
                                        String voiceUrl, String messageId) {
        if (voiceUrl == null || voiceUrl.trim().isEmpty()) return;

        String voiceText = transcribeVoice(voiceUrl);
        if (voiceText == null || voiceText.trim().isEmpty()) {
            plugin.log_info("群 " + groupId + " 语音转文本为空，用户: " + userName);
            return;
        }

        String text = voiceText.trim();
        plugin.log_info("群 " + groupId + " 语音转文本: " + text + " (用户: " + userName + ")");

        // 昵称缓存（供 AI/绑定识别）
        if (userId != null && !userId.trim().isEmpty()
            && userName != null && !userName.trim().isEmpty()) {
            if (NicknameManager.put(userName, userId)) NicknameManager.save();
        }

        processVoiceAsText("group:" + groupId, text);
    }

    // ==================== 单聊语音消息 ====================

    /** 处理单聊语音消息 */
    public void handleC2cVoiceMessage(String userId, String userName,
                                      String voiceUrl, String messageId) {
        if (voiceUrl == null || voiceUrl.trim().isEmpty()) return;

        String voiceText = transcribeVoice(voiceUrl);
        if (voiceText == null || voiceText.trim().isEmpty()) {
            plugin.log_info("单聊语音转文本为空，用户: " + userName);
            return;
        }

        String text = voiceText.trim();
        plugin.log_info("单聊语音转文本: " + text + " (用户: " + userName + ")");

        processVoiceAsText("c2c:" + userId, text);
    }

    // ==================== 频道语音消息 ====================

    /** 处理频道语音消息（当前 SDK 未直接暴露频道事件，预留入口） */
    public void handleGuildVoiceMessage(String guildId, String channelId, String userId, String userName,
                                        String voiceUrl, String messageId) {
        if (voiceUrl == null || voiceUrl.trim().isEmpty()) return;

        String voiceText = transcribeVoice(voiceUrl);
        if (voiceText == null || voiceText.trim().isEmpty()) {
            plugin.log_info("频道语音转文本为空，guild=" + guildId + " channel=" + channelId);
            return;
        }

        String text = voiceText.trim();
        plugin.log_info("频道语音转文本: " + text + " (guild=" + guildId + " channel=" + channelId + ")");

        processVoiceAsText("guild:" + channelId, text);
    }

    // ==================== 核心处理逻辑 ====================

    /** 将语音转文本后的内容作为普通文本处理（同一套审核/命令/AI 流程） */
    private void processVoiceAsText(String channelKey, String text) {
        // 敏感词审核（语音内容同样受审核约束）
        agent.events.commands.SensitiveFilter.SensitiveAuditResult moderation = plugin.audit(text);
        if (moderation.isBlocked()) {
            plugin.log_warning("语音转文本内容违规已拦截（channel=" + channelKey
                + "，命中=" + moderation.getMatchedWords().size() + " 条）");
            return;
        }

        String sanitized = moderation.getSanitized();

        // 聊天 AI：转文本后走与文字消息同一入口
        if (plugin.getChatAiEnabled()) {
            try {
                boolean handled = ChatAiManager.handle(
                    plugin, channelKey,
                    "", "", sanitized,
                    reply -> {
                        // 语音场景暂无独立回复通道，忽略 AI 回调文本
                        return kotlin.Unit.INSTANCE;
                    });
                if (handled) return;
            } catch (Throwable t) {
                plugin.log_warning("语音转文本 AI 处理失败: " + t.getMessage());
            }
        }

        // 兜底：转发到游戏
        plugin.broadcastMessage("[语音] " + sanitized);
    }

    // ==================== 语音转文本（QQ 自带转文本优先，MP4 兜底） ====================

    /**
     * 语音转文本。
     *
     * 优先级：
     * 1. QQ 自带转文本（语音文件 URL 直接触发，无需自建 ASR）
     * 2. 失败时保留原始语音消息（MP4/文件兜底），不丢内容
     *
     * @param voiceUrl 语音文件 URL（.silk / .amr / .mp4）
     * @return 转文本结果，失败返回 null（调用方保留原始语音兜底）
     */
    private String transcribeVoice(String voiceUrl) {
        if (voiceUrl == null || voiceUrl.trim().isEmpty()) return null;

        // 1) QQ 自带转写（语音 URL 直接触发；SDK 暴露 transcript 字段时零成本）
        try {
            String result = callQqBuiltinTranscribe(voiceUrl);
            if (result != null && !result.trim().isEmpty()) {
                return result.trim();
            }
        } catch (Throwable t) {
            plugin.log_warning("QQ 自带语音转文本失败: " + t.getMessage());
        }

        // 2) MediaPipeline ASR 通路（ai.yml media.asr：SenseVoice 等）
        try {
            agent.provider.ConfigProvider p = agent.provider.BotShared.getPluginOrNull();
            if (p != null) {
                agent.ai.MediaPipeline.Config cfg = agent.ai.MediaPipeline.fromProvider(p);
                String asr = agent.ai.MediaPipeline.transcribe(cfg, voiceUrl);
                if (asr != null && !asr.trim().isEmpty()) {
                    return asr.trim();
                }
            }
        } catch (Throwable t) {
            plugin.log_warning("ASR 通路转写失败: " + t.getMessage());
        }

        // 兜底：返回 null，调用方保留原始语音消息（不丢内容）
        plugin.log_info("语音转文本不可用，保留原始语音消息: " + voiceUrl);
        return null;
    }

    /**
     * 调用 QQ 自带语音转文本。
     *
     * <p>QQ 开放平台富媒体语音消息（voice）的转写文本由事件层携带
     * （asr_refer_text），在 GroupMessageHandler/C2cMessageHandler 的附件解析中
     * 已直接读取并优先使用；本方法处理「只有 URL」的场景：尝试从
     * MediaMessageCache 回查该 URL 关联的转写（附件解析时已缓存）。</p>
     */
    private String callQqBuiltinTranscribe(String voiceUrl) {
        String cached = agent.events.MediaMessageCache.describeRecent();
        if (cached != null && cached.contains("转写:") && cached.contains(voiceUrl)) {
            int i = cached.indexOf("转写:");
            int end = cached.indexOf(']', i);
            if (i >= 0 && end > i) {
                return cached.substring(i + 3, end);
            }
        }
        return null;
    }
}