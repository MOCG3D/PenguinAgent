package agent.ai

import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 群上下文工具组：让聊天 AI / Agent 能回看群聊历史、转写语音、查看图片。
 * 全部只读，聊天 AI 与 Agent 共用。
 */
object GroupContextTools {
    const val TOOL_CHAT_HISTORY = "get_chat_history"
    const val TOOL_TRANSCRIBE_VOICE = "transcribe_voice"
    const val TOOL_VIEW_IMAGE = "view_image"

    val NAMES: Set<String> = setOf(TOOL_CHAT_HISTORY, TOOL_TRANSCRIBE_VOICE, TOOL_VIEW_IMAGE)

    private fun tool(name: String, desc: String, keys: List<String>, descs: List<String>, requiredFirst: Boolean): JSONObject {
        val props = JSONObject()
        keys.forEachIndexed { i, k ->
            val p = JSONObject()
            p["type"] = "string"
            p["description"] = descs[i]
            props[k] = p
        }
        val parameters = JSONObject()
        parameters["type"] = "object"
        parameters["properties"] = props
        if (requiredFirst && keys.isNotEmpty()) {
            parameters["required"] = JSONArray(listOf(keys[0]))
        }
        val function = JSONObject()
        function["name"] = name
        function["description"] = desc
        function["parameters"] = parameters
        val out = JSONObject()
        out["type"] = "function"
        out["function"] = function
        return out
    }

    fun definitions(): JSONArray {
        val out = JSONArray()
        out.add(tool(TOOL_CHAT_HISTORY,
            "查看本群最近的聊天记录（含发言者、时间、语音/图片标记）。可选 keyword 精确搜索历史。",
            listOf("keyword", "limit"),
            listOf("可选，搜索关键词（按发言者名或内容过滤）", "可选，返回条数（默认 20，最大 50）"),
            false))
        out.add(tool(TOOL_TRANSCRIBE_VOICE,
            "把一条语音消息转成文字。传入聊天记录里 [语音 url=…] 的 url。QQ 自带转写会直接给结果；魔音/变声等无转写的语音走配置的 ASR。",
            listOf("url"),
            listOf("语音消息的 URL（从 get_chat_history 的 [语音 url=…] 里取）"),
            true))
        out.add(tool(TOOL_VIEW_IMAGE,
            "查看一张图片的内容并描述。传入聊天记录里 [图片 url=…] 的 url。模型支持原生视觉时直接看图，否则走 OCR。",
            listOf("url", "question"),
            listOf("图片消息的 URL（从 get_chat_history 的 [图片 url=…] 里取）", "可选，想针对图片了解的问题"),
            true))
        return out
    }

    fun execute(plugin: agent.HuHoBot, groupOpenId: String, name: String, args: JSONObject?): String {
        when (name) {
            TOOL_CHAT_HISTORY -> {
                val keyword = args?.getString("keyword")
                val limit = args?.getString("limit")?.trim()?.toIntOrNull()?.coerceIn(1, 50) ?: 20
                val entries = if (!keyword.isNullOrBlank())
                    agent.chatlog.GroupChatLog.search(groupOpenId, keyword.trim(), limit)
                else agent.chatlog.GroupChatLog.recent(groupOpenId, limit)
                if (entries.isEmpty()) {
                    return if (!keyword.isNullOrBlank()) "没有找到匹配「$keyword」的聊天记录。" else "本群暂无聊天记录。"
                }
                val fmt = DateTimeFormatter.ofPattern("MM-dd HH:mm")
                val sb = StringBuilder("本群最近聊天记录（新→旧）：\n")
                for (e in entries) {
                    val time = fmt.format(Instant.ofEpochMilli(e.at).atZone(ZoneId.systemDefault()).toLocalDateTime())
                    sb.append("[").append(time).append("] ").append(e.name).append(": ").append(e.text).append('\n')
                }
                sb.append("提示：[语音 url=…] 可用 transcribe_voice 识别；[图片 url=…] 可用 view_image 查看。")
                return sb.toString()
            }
            TOOL_TRANSCRIBE_VOICE -> {
                val url = args?.getString("url")?.trim()
                    ?: return "缺少 url 参数（从聊天记录的 [语音 url=…] 取）"
                // 1) 聊天记录里已带 QQ 转写的语音：直接返回转写，不再耗 ASR 额度
                for (e in agent.chatlog.GroupChatLog.recent(groupOpenId, 50)) {
                    if (e.text.contains(url)) {
                        val m = Regex("转写:([^\\]]+)\\]").find(e.text)
                        if (m != null && m.groupValues[1].trim().isNotEmpty()) {
                            return "语音转写结果（QQ 自带转写）：" + m.groupValues[1].trim()
                        }
                    }
                }
                // 2) 走配置的 ASR；配置缺失与识别失败分开报
                val p = agent.provider.BotShared.getPluginOrNull()
                val cfg = p?.let { agent.ai.MediaPipeline.fromProvider(it) } ?: agent.ai.MediaPipeline.Config()
                if (!cfg.asrReady) {
                    return "ASR 未配置：请在 ai.yml media.asr 填 base-url/api-key/model（当前该语音无 QQ 自带转写，必须走 ASR）。"
                }
                val text = agent.ai.MediaPipeline.transcribe(cfg, url)
                    ?: return "语音识别失败：ASR 已配置但该 URL 识别为空（可能 URL 过期或音频格式不支持）。"
                return "语音转写结果：" + text.trim()
            }
            TOOL_VIEW_IMAGE -> {
                val url = args?.getString("url")?.trim()
                    ?: return "缺少 url 参数（从聊天记录的 [图片 url=…] 取）"
                val question = args?.getString("question")
                val p = agent.provider.BotShared.getPluginOrNull()
                val cfg = p?.let { agent.ai.MediaPipeline.fromProvider(it) } ?: agent.ai.MediaPipeline.Config()
                val prompt = if (!question.isNullOrBlank())
                    "请用中文回答关于这张图片的问题：" + question.trim()
                else "请用中文描述这张图片的内容。"
                var text = agent.ai.MediaPipeline.ocr(cfg, url, prompt)
                if (text.isNullOrBlank()) text = agent.ai.MediaPipeline.ocr(cfg, url)
                if (text.isNullOrBlank()) {
                    return if (!cfg.ocrReady)
                        "视觉识别未配置：请在 ai.yml media.ocr 填 base-url/api-key/model（如 GLM-4V-Flash）。"
                    else "图片识别失败：视觉模型已配置但该 URL 识别为空（可能 URL 过期、图片格式不支持或下载失败）。"
                }
                return "图片识别结果：" + text.trim()
            }
            else -> return "未知工具：$name"
        }
    }
}
