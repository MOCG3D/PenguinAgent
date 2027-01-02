package agent.chatlog

/** Platform bridge for recent public-chat images; absent handlers make commands answer honestly. */
object ChatLogBridge {
    @Volatile var handler: ChatLogHandler? = null
    fun available(): Boolean = handler != null
    fun handle(groupOpenId: String, playerFilter: String?, page: Int, reply: ChatLogReply): Boolean {
        val active = handler ?: return false
        return try { active.handle(groupOpenId, playerFilter, page, reply) } catch (_: Throwable) { false }
    }

    /** 「/聊天记录排除」：排除多名玩家（旧实现返回 false，命令层会如实提示）。 */
    fun handleExclude(groupOpenId: String, excluded: List<String>, page: Int, reply: ChatLogReply): Boolean {
        val active = handler ?: return false
        return try { active.handleExclude(groupOpenId, excluded, page, reply) } catch (_: Throwable) { false }
    }

    /** 「/聊天记录高级」：正则筛选（旧实现返回 false）。 */
    fun handleRegex(groupOpenId: String, pattern: java.util.regex.Pattern, patternLabel: String?, page: Int, reply: ChatLogReply): Boolean {
        val active = handler ?: return false
        return try { active.handleRegex(groupOpenId, pattern, patternLabel, page, reply) } catch (_: Throwable) { false }
    }
}

interface ChatLogHandler {
    fun handle(groupOpenId: String, playerFilter: String?, page: Int, reply: ChatLogReply): Boolean

    /**
     * 排除指定玩家后的聊天记录（「/聊天记录排除」）。
     * 默认返回 false 保持旧实现的兼容；未实现时命令会如实回答不支持。
     */
    fun handleExclude(groupOpenId: String, excluded: List<String>, page: Int, reply: ChatLogReply): Boolean = false

    /**
     * 正则筛选的聊天记录（「/聊天记录高级」）。pattern 已由命令层校验与变量展开。
     * 默认返回 false 保持旧实现兼容。
     */
    fun handleRegex(groupOpenId: String, pattern: java.util.regex.Pattern, patternLabel: String?, page: Int, reply: ChatLogReply): Boolean = false
}

interface ChatLogReply {
    fun image(png: ByteArray, caption: String)
    fun text(message: String)
    fun busy()
    fun outOfRange(page: Int, totalPages: Int)
    fun failed(message: String)
}
