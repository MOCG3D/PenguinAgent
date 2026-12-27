package agent.events.commands;

import agent.HuHoBot;
import agent.QClient;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import io.github.kloping.qqbot.impl.message.v2.BaseMessageEvent;

/**
 * 撤回指令：@机器人 /撤回（需引用要撤回的消息）。
 *
 * 权限：仅机器人管理员（admin.mode）。
 * 限制：不可撤回群主/管理员发送的消息（QQ 平台限制：机器人仅可撤回自己与普通成员消息）。
 * 引用回查：被引用消息 ID 从 MediaMessageCache / metadata message_reference 取。
 */
public class RecallCommands extends CommandSupport {

    @Commands(command = "撤回", describe = "撤回引用的消息（管理员，需引用目标消息）", onlyAdmin = true)
    public void recall(HuHoBot plugin, GroupMessageEvent event, String params) {
        String groupId = groupId(event);
        // 1) 找被引用消息 ID
        String targetId = null;
        try {
            if (event instanceof BaseMessageEvent) {
                com.alibaba.fastjson.JSONObject meta = ((BaseMessageEvent<?>) event).getMetadata();
                if (meta != null) {
                    com.alibaba.fastjson.JSONObject ref = meta.getJSONObject("message_reference");
                    if (ref != null && ref.getString("message_id") != null) {
                        targetId = ref.getString("message_id");
                    }
                }
            }
        } catch (Throwable ignored) { }
        if (targetId == null || targetId.trim().isEmpty()) {
            reply(plugin, event, "用法：引用要撤回的消息后发 /撤回（未检测到引用）");
            return;
        }
        // 2) 执行撤回（平台侧校验：机器人仅能撤自己与普通成员消息）
        QClient.recallMessage(groupId, targetId);
        reply(plugin, event, "已执行撤回（消息 ID: " + shortId(targetId) + "）。若为群主/管理员消息，平台将拒绝。");
    }

    private static String shortId(String id) {
        return id.length() <= 12 ? id : id.substring(0, 12) + "…";
    }
}
