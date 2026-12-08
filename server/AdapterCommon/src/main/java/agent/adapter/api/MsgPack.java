package agent.adapter.api;

import java.util.ArrayList;
import java.util.List;

/**
 * QQ 群消息的跨平台不可变快照（原 KT data class）。
 *
 * 平台事件只暴露该稳定结构，不直接暴露 QQ SDK 的可变事件对象。
 */
public final class MsgPack {
    public final String messageId;
    public final String groupOpenId;
    public final String groupId;
    public final Sender sender;
    public final String content;
    public final String rawContent;
    public final String timestamp;
    public final int messageSequence;
    public final String commandKey;
    public final String commandArguments;
    public final List<Mention> mentions;
    public final List<Attachment> attachments;

    public MsgPack(String messageId, String groupOpenId, String groupId, Sender sender,
                   String content, String rawContent, String timestamp, int messageSequence,
                   String commandKey, String commandArguments, List<Mention> mentions,
                   List<Attachment> attachments) {
        this.messageId = messageId;
        this.groupOpenId = groupOpenId;
        this.groupId = groupId;
        this.sender = sender;
        this.content = content;
        this.rawContent = rawContent;
        this.timestamp = timestamp;
        this.messageSequence = messageSequence;
        this.commandKey = commandKey;
        this.commandArguments = commandArguments;
        this.mentions = mentions == null ? new ArrayList<>() : mentions;
        this.attachments = attachments == null ? new ArrayList<>() : attachments;
    }

    /** 发送者快照（原 KT data class）。 */
    public static final class Sender {
        public final String id;
        public final String openId;
        public final String username;
        public final String role;

        public Sender(String id, String openId, String username, String role) {
            this.id = id;
            this.openId = openId;
            this.username = username;
            this.role = role;
        }

        public String getId() { return id; }
        public String getOpenId() { return openId; }
        public String getUsername() { return username; }
        public String getRole() { return role; }
    }

    /** @提及快照（原 KT data class）。 */
    public static final class Mention {
        public final String id;
        public final String openId;
        public final String username;
        public final String role;

        public Mention(String id, String openId, String username, String role) {
            this.id = id;
            this.openId = openId;
            this.username = username;
            this.role = role;
        }

        public String getId() { return id; }
        public String getOpenId() { return openId; }
        public String getUsername() { return username; }
        public String getRole() { return role; }
    }

    /** 附件快照（原 KT data class）。 */
    public static final class Attachment {
        public final String id;
        public final String filename;
        public final String url;
        public final String contentType;
        public final Integer size;
        public final Integer width;
        public final Integer height;
        public final String asrReferText;

        public Attachment(String id, String filename, String url, String contentType,
                          Integer size, Integer width, Integer height, String asrReferText) {
            this.id = id;
            this.filename = filename;
            this.url = url;
            this.contentType = contentType;
            this.size = size;
            this.width = width;
            this.height = height;
            this.asrReferText = asrReferText;
        }

        public String getId() { return id; }
        public String getFilename() { return filename; }
        public String getUrl() { return url; }
        public String getContentType() { return contentType; }
        public Integer getSize() { return size; }
        public Integer getWidth() { return width; }
        public Integer getHeight() { return height; }
        public String getAsrReferText() { return asrReferText; }
    }

    public String getMessageId() { return messageId; }
    public String getGroupOpenId() { return groupOpenId; }
    public String getGroupId() { return groupId; }
    public Sender getSender() { return sender; }
    public String getContent() { return content; }
    public String getRawContent() { return rawContent; }
    public String getTimestamp() { return timestamp; }
    public int getMessageSequence() { return messageSequence; }
    public String getCommandKey() { return commandKey; }
    public String getCommandArguments() { return commandArguments; }
    public List<Mention> getMentions() { return mentions; }
    public List<Attachment> getAttachments() { return attachments; }
}
