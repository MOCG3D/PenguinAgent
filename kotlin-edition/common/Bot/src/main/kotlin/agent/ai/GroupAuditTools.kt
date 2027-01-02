package agent.ai

import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** 定时群管审查 + 自动群报生成。 */
object GroupAuditTools {
    const val TOOL_AUDIT_REPORT = "audit_group_messages"
    const val TOOL_GENERATE_DIGEST = "generate_server_digest"

    val NAMES: Set<String> = setOf(TOOL_AUDIT_REPORT, TOOL_GENERATE_DIGEST)

    private fun tool(name: String, desc: String, keys: List<String>, descs: List<String>): JSONObject {
        val props = JSONObject()
        keys.forEachIndexed { i, k ->
            props[k] = JSONObject().apply { put("type", "string"); put("description", descs[i]) }
        }
        val parameters = JSONObject()
        parameters["type"] = "object"
        parameters["properties"] = props
        if (keys.isNotEmpty()) parameters["required"] = JSONArray(listOf(keys[0]))
        return JSONObject().apply {
            put("type", "function")
            put("function", JSONObject().apply {
                put("name", name); put("description", desc); put("parameters", parameters)
            })
        }
    }

    fun definitions(): JSONArray {
        val out = JSONArray()
        out.add(tool(TOOL_AUDIT_REPORT,
            "审查最近的群消息，检测违规内容（敏感词、刷屏、广告等）。返回审查结果——发现违规包含建议的警告和撤回消息 ID；没违规返回正常摘要。",
            listOf("message_count"), listOf("可选，审查最近多少条消息（默认 50，最大 200）")))
        out.add(tool(TOOL_GENERATE_DIGEST,
            "自动生成服务器群报（在线/TPS/近期动态），用于定时发送到 QQ 群。",
            listOf("style"), listOf("可选，群报风格：brief=简短（默认）/ detailed=详细报告")))
        return out
    }

    fun execute(plugin: agent.HuHoBot, groupOpenId: String, name: String, args: JSONObject?): String {
        when (name) {
            TOOL_AUDIT_REPORT -> {
                val count = args?.getString("message_count")?.trim()?.toIntOrNull()?.coerceIn(10, 200) ?: 50
                val entries = agent.chatlog.GroupChatLog.recent(groupOpenId, count)
                if (entries.isEmpty()) return "本群暂无聊天记录可审查。"
                val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm")
                val sb = StringBuilder("最近 ${entries.size} 条消息审查：\n")
                var hasIssue = false
                for (e in entries) {
                    val time = fmt.format(Instant.ofEpochMilli(e.at).atZone(ZoneId.systemDefault()).toLocalDateTime())
                    sb.append("[$time] ${e.name}: ${e.text}\n")
                    val m = plugin.audit(e.text)
                    if (m.blocked) {
                        hasIssue = true
                        sb.append("  ⚠️ 违规：${m.matchedWords.joinToString(", ")}\n")
                    }
                }
                if (!hasIssue) sb.append("\n审查结论：未发现违规内容。")
                return sb.toString()
            }
            TOOL_GENERATE_DIGEST -> {
                val detailed = args?.getString("style") == "detailed"
                val sb = StringBuilder("📋 服务器群报\n")
                val online = plugin.getOnlineList()
                sb.append("在线人数：${online.size} 人\n")
                if (online.isNotEmpty()) sb.append("在线玩家：${online.joinToString("、")}\n")
                sb.append("\n${agent.ai.AgentTools.getServerStatusText(plugin)}")
                if (detailed) {
                    val recent = agent.chatlog.GroupChatLog.recent(groupOpenId, 10)
                    if (recent.isNotEmpty()) {
                        sb.append("\n\n--- 近期聊天摘要 ---\n")
                        val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm")
                        for (e in recent) {
                            val time = fmt.format(Instant.ofEpochMilli(e.at).atZone(ZoneId.systemDefault()).toLocalDateTime())
                            sb.append("[$time] ${e.name}: ${e.text.take(50)}\n")
                        }
                    }
                }
                return sb.toString()
            }
            else -> return "未知工具：$name"
        }
    }
}
