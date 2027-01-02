package agent.addon

import agent.HuHoBot
import agent.provider.BotShared

/**
 * Addon 生态稳定接口（宿主门面）。
 *
 * 设计原则：纯新增、零签名变更 —— 旧版脚本/扩展（BirdScriptApi、main.js 等）
 * 完全不受影响；新扩展通过本类获得稳定的宿主能力，不必依赖内部实现细节。
 *
 * 聊天能力通过注册式桥接（[ChatAccess]）解耦：平台端在启动时注册适配器，
 * common 层不反向依赖任何平台实现。
 */
object AddonApi {
    /** 接口语义版本：只增不改。 */
    const val VERSION: String = "1.0.0"

    /** 能力清单（新增能力时追加入内）。 */
    private val CAPABILITIES: List<String> = listOf(
        "chat.read",      // 读取最近公共聊天
        "chat.listen",    // 订阅新公共聊天
        "group.send",     // 发送 QQ 群消息
        "server.info",    // 平台/版本/在线玩家
        "log"             // 宿主日志
    )

    /** 只读聊天条目视图（平台无关）。 */
    interface ChatEntryView {
        val name: String
        val display: String
        val message: String
        val at: Long
    }

    /** 聊天监听器：回调在聊天记录线程上，禁止阻塞。 */
    fun interface ChatListener {
        fun onChat(entry: ChatEntryView)
    }

    /** 平台端注册的聊天访问适配器。 */
    interface ChatAccess {
        fun snapshot(limit: Int): List<ChatEntryView>
        fun addListener(listener: ChatListener)
        fun removeListener(listener: ChatListener)
    }

    @Volatile private var chatAccess: ChatAccess? = null

    /** 平台端启动时注册（stop 时传 null 注销）。 */
    fun registerChatAccess(access: ChatAccess?) {
        chatAccess = access
    }

    fun version(): String = VERSION

    fun has(capability: String?): Boolean =
        capability != null && CAPABILITIES.contains(capability.trim())

    fun capabilities(): List<String> = CAPABILITIES

    // ==================== 聊天记录 ====================

    /** 最近公共聊天（旧→新，最多 limit 条）。平台未注册时返回空列表，绝不抛异常。 */
    fun recentChat(limit: Int): List<ChatEntryView> = try {
        chatAccess?.snapshot(limit.coerceIn(0, 2000)) ?: emptyList()
    } catch (_: Throwable) {
        emptyList()
    }

    /** 订阅新的公共聊天。回调中禁止阻塞（来自聊天记录线程）。 */
    fun onChat(listener: ChatListener) {
        try { chatAccess?.addListener(listener) } catch (_: Throwable) { }
    }

    fun offChat(listener: ChatListener) {
        try { chatAccess?.removeListener(listener) } catch (_: Throwable) { }
    }

    // ==================== QQ 群消息 ====================

    /** 向 QQ 群发纯文本（受白名单/频控约束）。未就绪返回 false。 */
    fun sendGroupMessage(groupOpenId: String?, text: String?): Boolean = try {
        if (groupOpenId.isNullOrBlank() || text.isNullOrEmpty()) false
        else { agent.QClient.sendTextToGroup(groupOpenId.trim(), text); true }
    } catch (_: Throwable) {
        false
    }

    // ==================== 服务端信息 ====================

    fun platformName(): String = try { safePlugin()?.getPlatform().orEmpty() } catch (_: Throwable) { "" }

    fun serverVersion(): String = try { safePlugin()?.getServerVersion().orEmpty() } catch (_: Throwable) { "" }

    fun onlinePlayers(): List<String> = try {
        safePlugin()?.getOnlineList()?.toList() ?: emptyList()
    } catch (_: Throwable) {
        emptyList()
    }

    // ==================== 日志 ====================

    fun log(message: String?) {
        try {
            if (message != null) safePlugin()?.log_info("[Addon] $message")
        } catch (_: Throwable) { }
    }

    private fun safePlugin(): HuHoBot? = try { BotShared.getPluginOrNull() } catch (_: Throwable) { null }
}
