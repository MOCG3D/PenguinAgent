package agent.ai

import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject

/** 群管理工具组（聊天AI 可选开放；Agent 默认全有）。定义复用 AgentTools 的工具 JSON。 */
object GroupManagementTools {
    val NAMES: Set<String> = AgentTools.GROUP_MANAGEMENT_TOOL_NAMES

    private object Holder {
        val ALL: Lazy<JSONArray> = lazy { AgentTools.buildTools() }
    }

    fun definitions(): JSONArray {
        val all = AgentTools.buildTools()
        val out = JSONArray()
        for (i in 0 until all.size) {
            val t = all.getJSONObject(i) ?: continue
            val fn = t.getJSONObject("function") ?: continue
            if (NAMES.contains(fn.getString("name"))) out.add(t)
        }
        return out
    }
}
