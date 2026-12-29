package agent.events.richmedia;

import agent.HuHoBot;
import agent.events.MediaMessageCache;
import agent.ai.MediaPipeline;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import io.github.kloping.qqbot.entities.qqpd.message.RawMessage;
import io.github.kloping.qqbot.entities.qqpd.message.MessageAttachment;

import java.util.ArrayList;
import java.util.List;

/**
 * 富媒体消息处理器（真实现）。
 *
 * <p>从 SDK {@link RawMessage#getAttachments()} 解析附件（图片/视频/文件/语音），
 * 语音走 QQ 自带转写（asr_refer_text）优先、MediaPipeline.transcribe（ASR 配置通路）回退；
 * 图片走 MediaPipeline.ocr 识别文字；结果写入 {@link MediaMessageCache}（供引用回查与 AI 回看），
 * 群聊场景同时转发到游戏聊天。</p>
 *
 * <p>由 {@code GroupMessageHandler} / {@code C2cMessageHandler} 的附件解析入口调用，
 * 也可作为独立分发器使用（QClient 已持有实例）。</p>
 */
public class RichMediaHandler {

    /** 单个附件处理结果：占位描述（[图片] xxx / [语音消息] [转写]）与原始 URL。 */
    public static final class AttachmentResult {
        public final String placeholder;
        public final String url;

        public AttachmentResult(String placeholder, String url) {
            this.placeholder = placeholder;
            this.url = url;
        }
    }

    private final HuHoBot plugin;

    public RichMediaHandler(HuHoBot plugin) {
        this.plugin = plugin;
    }

    /**
     * 群聊富媒体入口：解析全部附件→OCR/ASR→写缓存→转发游戏。
     *
     * @return 附件占位描述（无附件返回空串）
     */
    public String handleGroupRichMedia(GroupMessageEvent event) {
        String userName = getSenderName(event);
        String messageId = getMessageId(event);
        List<AttachmentResult> results = parseAttachments(rawOf(event), messageId, userName);

        List<String> parts = new ArrayList<>();
        for (AttachmentResult r : results) {
            parts.add(r.placeholder);
        }
        if (parts.isEmpty()) return "";

        // 不在此处 broadcastMessage：游戏转发由 GroupMessageHandler 主流程统一做，
        // 否则媒体消息会被转发两次（此处一次 + 主流程一次）。
        return String.join(" ", parts);
    }

    /**
     * 单聊富媒体入口：解析附件→OCR/ASR→写缓存（不转发游戏）。
     *
     * @return 附件占位描述（无附件返回空串）
     */
    public String handleC2cRichMedia(String userId, String userName, String messageId, RawMessage raw) {
        List<AttachmentResult> results = parseAttachments(raw, messageId, userName);
        List<String> parts = new ArrayList<>();
        for (AttachmentResult r : results) {
            parts.add(r.placeholder);
        }
        return String.join(" ", parts);
    }

    /**
     * 频道富媒体入口：SDK 当前未直接暴露频道事件，预留
     * （频道消息经 QQ 官方网关以特殊群消息形态投递时由群入口分派）。
     */
    public String handleGuildRichMedia(String guildId, String channelId, String userName,
                                       String messageId, RawMessage raw) {
        List<AttachmentResult> results = parseAttachments(raw, messageId, userName);
        List<String> parts = new ArrayList<>();
        for (AttachmentResult r : results) {
            parts.add(r.placeholder);
        }
        if (parts.isEmpty()) return "";
        String desc = String.join(" ", parts);
        plugin.log_info("频道富媒体 guild=" + guildId + " channel=" + channelId + ": " + desc);
        return desc;
    }

    // ==================== 核心解析 ====================

    /** 解析附件列表：每个附件产出占位描述并写 MediaMessageCache。 */
    private List<AttachmentResult> parseAttachments(RawMessage raw, String messageId, String userName) {
        List<AttachmentResult> results = new ArrayList<>();
        MessageAttachment[] attachments = raw != null ? raw.getAttachments() : null;
        if (attachments == null || attachments.length == 0) return results;

        MediaPipeline.Config cfg = mediaConfig();
        for (MessageAttachment att : attachments) {
            if (att == null) continue;
            String type = att.getContent_type() == null ? "" : att.getContent_type();
            String url = att.getUrl();
            String safeUrl = (url != null && url.startsWith("https")) ? url : null;

            String placeholder;
            if ("voice".equals(type)) {
                // QQ 自带转写优先；缺失走 media.asr 通路；都没有保留 [语音消息]
                String asr = att.getAsr_refer_text();
                asr = asr == null ? "" : asr.trim();
                if (asr.isEmpty() && safeUrl != null) {
                    String t = MediaPipeline.transcribe(cfg, safeUrl);
                    asr = t == null ? "" : t.trim();
                }
                placeholder = asr.isEmpty() ? "[语音消息]" : "[语音消息] [" + asr + "]";
            } else if ("image/gif".equals(type)) {
                placeholder = "[表情包]";
            } else if (type.startsWith("video/")) {
                placeholder = "[视频]";
            } else if (type.startsWith("image/")) {
                String ocr = safeUrl != null ? MediaPipeline.ocr(cfg, safeUrl) : null;
                placeholder = (ocr != null && !ocr.trim().isEmpty()) ? "[图片] " + ocr.trim() : "[图片]";
            } else {
                String fn = att.getFilename() != null ? att.getFilename() : "文件";
                placeholder = "[文件: " + fn + "]";
            }

            results.add(new AttachmentResult(placeholder, safeUrl));
            if (messageId != null && !messageId.isEmpty()) {
                MediaMessageCache.put(messageId, userName == null ? "QQ用户" : userName, "", placeholder);
            }
        }
        return results;
    }

    private MediaPipeline.Config mediaConfig() {
        agent.provider.ConfigProvider p = agent.provider.BotShared.getPluginOrNull();
        return p != null ? MediaPipeline.fromProvider(p) : new MediaPipeline.Config();
    }

    private static RawMessage rawOf(GroupMessageEvent event) {
        try {
            if (event instanceof io.github.kloping.qqbot.impl.message.v2.BaseGroupMessageEvent) {
                return ((io.github.kloping.qqbot.impl.message.v2.BaseGroupMessageEvent) event).getRawMessage();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String getSenderName(GroupMessageEvent event) {
        try {
            if (event.getSender() != null && event.getSender().getMeta() != null) {
                String n = event.getSender().getMeta().getString("username");
                if (n == null || n.isEmpty()) n = event.getSender().getMeta().getString("nickname");
                if (n != null && !n.isEmpty()) return n;
            }
        } catch (Throwable ignored) {
        }
        return "QQ用户";
    }

    private static String getMessageId(GroupMessageEvent event) {
        try {
            if (event instanceof io.github.kloping.qqbot.impl.message.v2.BaseGroupMessageEvent) {
                String id = ((io.github.kloping.qqbot.impl.message.v2.BaseGroupMessageEvent) event).getMsgId();
                if (id != null && !id.isEmpty()) return id;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String getGroupId(GroupMessageEvent event) {
        try {
            String g = event.getGroupId() == null ? "" : event.getGroupId();
            return g.isEmpty() ? (event.getGroupOpenId() == null ? "" : event.getGroupOpenId()) : g;
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String getSenderOpenId(GroupMessageEvent event) {
        try {
            if (event.getSender() != null) {
                String id = event.getSender().getOpenid();
                if (id == null || id.isEmpty()) id = event.getSender().getId();
                return id == null ? "" : id;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }
}
