package agent.adapter.api;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 将 QQ SDK 群消息转换为供平台事件和第三方插件使用的稳定快照（原 KT 扩展函数）。 */
public final class MsgPackFactory {
    private static final Pattern MENTION_TAG = Pattern.compile("<@!?[^>]+>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private MsgPackFactory() { }

    /** 把 SDK 群消息转为稳定快照（KT 调用方：MsgPackFactory.toMsgPack(event, seq)）。 */
    public static MsgPack toMsgPack(GroupMessageEvent event, int messageSequence) {
        Object rawMessage = null;
        try { rawMessage = event.getRawMessage(); } catch (Throwable ignored) { }
        Object senderContact = null;
        try { senderContact = event.getSender(); } catch (Throwable ignored) { }

        String messageId = stringValue(rawMessage, "getId");
        String content = stringValue(rawMessage, "getContent");
        String rawContent = callString(rawMessage, "toString0");
        String timestamp = stringValue(rawMessage, "getTimestamp");

        String senderId = stringValue(senderContact, "getId");
        String senderOpenId = stringValue(senderContact, "getOpenid");
        String senderName = stringValue(senderContact, "getUsername");
        String senderRole = stringValue(senderContact, "getMemberRole");

        List<MsgPack.Mention> mentions = new ArrayList<>();
        Object mentionsRaw = callGetter(rawMessage, "getMentions");
        if (mentionsRaw instanceof List) {
            for (Object user : (List<?>) mentionsRaw) {
                mentions.add(new MsgPack.Mention(
                    stringValue(user, "getId"), null,
                    orDefault(stringValue(user, "getUsername"), "unknown"), null));
            }
        }

        List<MsgPack.Attachment> attachments = new ArrayList<>();
        Object attachmentsRaw = callGetter(rawMessage, "getAttachments");
        if (attachmentsRaw instanceof List) {
            for (Object attachment : (List<?>) attachmentsRaw) {
                attachments.add(new MsgPack.Attachment(
                    stringValue(attachment, "getId"),
                    stringValue(attachment, "getFilename"),
                    stringValue(attachment, "getUrl"),
                    stringValue(attachment, "getContent_type"),
                    intValue(attachment, "getSize"),
                    intValue(attachment, "getWidth"),
                    intValue(attachment, "getHeight"),
                    null));
            }
        }

        String groupOpenId = "";
        try { groupOpenId = orDefault(event.getGroupOpenId(), ""); } catch (Throwable ignored) { }
        String groupId = null;
        try { groupId = event.getGroupId(); } catch (Throwable ignored) { }

        return new MsgPack(
            orDefault(messageId, ""), groupOpenId, groupId,
            new MsgPack.Sender(senderId, senderOpenId,
                orDefault(senderName, "unknown"), senderRole),
            orDefault(content, ""), orDefault(rawContent, ""), timestamp,
            messageSequence, null, null, mentions, attachments);
    }

    /** 返回带自定义命令键和参数的消息快照（原 KT 扩展函数 withCommand）。 */
    public static MsgPack withCommand(MsgPack pack, String rawInvocation) {
        String invocation = MENTION_TAG.matcher(rawInvocation == null ? "" : rawInvocation).replaceAll("").trim();
        if (invocation.startsWith("/")) invocation = invocation.substring(1);
        invocation = invocation.trim();
        String[] parts = WHITESPACE.split(invocation, 2);
        String key = parts.length > 0 && !parts[0].trim().isEmpty() ? parts[0].trim() : null;
        String arguments = parts.length > 1 ? parts[1] : "";
        return new MsgPack(pack.messageId, pack.groupOpenId, pack.groupId, pack.sender,
            pack.content, pack.rawContent, pack.timestamp, pack.messageSequence,
            key, arguments, pack.mentions, pack.attachments);
    }

    /** 从 JSONObject 快照重建（平台侧持久化/转发场景）。 */
    public static MsgPack fromJson(JSONObject obj) {
        List<MsgPack.Mention> mentions = new ArrayList<>();
        JSONArray mentionsArr = obj.getJSONArray("mentions");
        if (mentionsArr != null) {
            for (int i = 0; i < mentionsArr.size(); i++) {
                JSONObject m = mentionsArr.getJSONObject(i);
                if (m != null) mentions.add(new MsgPack.Mention(
                    m.getString("id"), m.getString("openId"), m.getString("username"), m.getString("role")));
            }
        }
        List<MsgPack.Attachment> attachments = new ArrayList<>();
        JSONArray attachmentsArr = obj.getJSONArray("attachments");
        if (attachmentsArr != null) {
            for (int i = 0; i < attachmentsArr.size(); i++) {
                JSONObject a = attachmentsArr.getJSONObject(i);
                if (a != null) attachments.add(new MsgPack.Attachment(
                    a.getString("id"), a.getString("filename"), a.getString("url"),
                    a.getString("contentType"), a.getInteger("size"), a.getInteger("width"),
                    a.getInteger("height"), a.getString("asrReferText")));
            }
        }
        JSONObject sender = obj.getJSONObject("sender");
        MsgPack.Sender senderPack = sender != null
            ? new MsgPack.Sender(sender.getString("id"), sender.getString("openId"),
                orDefault(sender.getString("username"), "unknown"), sender.getString("role"))
            : new MsgPack.Sender(null, null, "unknown", null);
        return new MsgPack(
            obj.getString("messageId"), obj.getString("groupOpenId"), obj.getString("groupId"),
            senderPack, obj.getString("content"), obj.getString("rawContent"),
            obj.getString("timestamp"),
            obj.containsKey("messageSequence") ? obj.getIntValue("messageSequence") : 0,
            obj.getString("commandKey"), obj.getString("commandArguments"), mentions, attachments);
    }

    private static String stringValue(Object target, String getter) {
        Object value = callGetter(target, getter);
        return value instanceof String ? (String) value : null;
    }

    private static Integer intValue(Object target, String getter) {
        Object value = callGetter(target, getter);
        return value instanceof Number ? ((Number) value).intValue() : null;
    }

    private static Object callGetter(Object target, String getter) {
        if (target == null) return null;
        try {
            return target.getClass().getMethod(getter).invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String callString(Object target, String method) {
        Object value = callGetter(target, method);
        return value instanceof String ? (String) value : null;
    }

    private static String orDefault(String value, String def) {
        return value != null ? value : def;
    }
}
