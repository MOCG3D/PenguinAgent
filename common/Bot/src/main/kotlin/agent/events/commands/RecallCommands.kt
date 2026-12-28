package agent.events.commands

import agent.HuHoBot
import agent.QClient
import io.github.kloping.qqbot.api.v2.GroupMessageEvent
import io.github.kloping.qqbot.impl.message.v2.BaseMessageEvent

/** 撤回指令：@机器人 /撤回（需引用要撤回的消息）。管理员专用。 */
class RecallCommands : CommandSupport() {

    @Commands(command = "撤回", describe = "撤回引用的消息（管理员，需引用目标消息）", onlyAdmin = true)
    fun recall(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        val groupId = groupId(event)
        var targetId: String? = null
        try {
            if (event is BaseMessageEvent<*>) {
                val meta = event.metadata
                val ref = meta?.getJSONObject("message_reference")
                targetId = ref?.getString("message_id")
            }
        } catch (_: Throwable) { }
        if (targetId.isNullOrBlank()) {
            reply(plugin, event, "用法：引用要撤回的消息后发 /撤回（未检测到引用）")
            return
        }
        QClient.recallMessage(groupId, targetId)
        reply(plugin, event, "已执行撤回（消息 ID: ${targetId.take(12)}…）。若为群主/管理员消息，平台将拒绝。")
    }

}
