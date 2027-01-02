package agent.spigot.chatlog

import agent.chatlog.ChatLogHandler
import agent.chatlog.ChatLogReply
import agent.spigot.HuHoBotSpigot
import agent.spigot.manager.ConfigManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.regex.Pattern

/** Owns the render worker and per-group cooldown; image encoding never runs on a server thread. */
class ChatLogManager(
    private val plugin: HuHoBotSpigot,
    private val config: ConfigManager
) : ChatLogHandler {
    private val lastRequestAt = ConcurrentHashMap<String, Long>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private var executor: ExecutorService? = null
    @Volatile private var stopped = false

    /** Addon 监听器映射（注销时精确移除底层监听）。 */
    private val addonListeners = ConcurrentHashMap<agent.addon.AddonApi.ChatListener, ChatLogStore.Listener>()

    fun start() {
        stopped = false
        ChatLogStore.configure(config.chatLogKeep())
        executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "HuHoBot-ChatLog").apply { isDaemon = true }
        }
        // 向 AddonApi 注册聊天访问适配器（common 层不反向依赖平台实现）
        agent.addon.AddonApi.registerChatAccess(object : agent.addon.AddonApi.ChatAccess {
            override fun snapshot(limit: Int): List<agent.addon.AddonApi.ChatEntryView> =
                ChatLogStore.snapshot(limit).map { entry ->
                    object : agent.addon.AddonApi.ChatEntryView {
                        override val name: String get() = entry.name
                        override val display: String get() = entry.display
                        override val message: String get() = entry.message
                        override val at: Long get() = entry.at
                    }
                }

            override fun addListener(listener: agent.addon.AddonApi.ChatListener) {
                val bridge = ChatLogStore.Listener { entry ->
                    listener.onChat(object : agent.addon.AddonApi.ChatEntryView {
                        override val name: String get() = entry.name
                        override val display: String get() = entry.display
                        override val message: String get() = entry.message
                        override val at: Long get() = entry.at
                    })
                }
                addonListeners[listener] = bridge
                ChatLogStore.addListener(bridge)
            }

            override fun removeListener(listener: agent.addon.AddonApi.ChatListener) {
                addonListeners.remove(listener)?.let { ChatLogStore.removeListener(it) }
            }
        })
    }

    fun stop() {
        stopped = true
        agent.addon.AddonApi.registerChatAccess(null)
        addonListeners.clear()
        executor?.shutdownNow(); executor = null
        inFlight.clear(); lastRequestAt.clear()
    }

    override fun handle(groupOpenId: String, playerFilter: String?, page: Int, reply: ChatLogReply): Boolean =
        submit(groupOpenId, page, reply,
            titleOf = { if (playerFilter.isNullOrBlank()) "服务器聊天记录" else "$playerFilter 的聊天记录" },
            query = { ChatLogStore.page(playerFilter, page, config.chatLogPageSize(), config.chatLogMaxLength()) })

    override fun handleExclude(groupOpenId: String, excluded: List<String>, page: Int, reply: ChatLogReply): Boolean {
        if (excluded.isEmpty()) return false
        val lower = excluded.mapNotNull { it.trim().takeIf(String::isNotEmpty)?.lowercase() }.toSet()
        val label = "聊天记录（排除 ${excluded.joinToString("、")}）"
        return submit(groupOpenId, page, reply, titleOf = { label },
            query = {
                ChatLogStore.pageFiltered(
                    { !lower.contains(it.name.lowercase()) },
                    page, config.chatLogPageSize(), config.chatLogMaxLength()
                )
            })
    }

    override fun handleRegex(groupOpenId: String, pattern: Pattern, patternLabel: String?, page: Int, reply: ChatLogReply): Boolean {
        val label = "聊天记录（筛选 ${patternLabel.orEmpty()}）"
        return submit(groupOpenId, page, reply, titleOf = { label },
            query = {
                ChatLogStore.pageFiltered(
                    { entry ->
                        var target = "${entry.name}: ${entry.message}"
                        if (target.length > 400) target = target.substring(0, 400) // 防灾难性回溯的长输入
                        pattern.matcher(target).find()
                    },
                    page, config.chatLogPageSize(), config.chatLogMaxLength()
                )
            })
    }

    /** 三类查询共用的限速 + 单线程渲染管线。 */
    private fun submit(
        groupOpenId: String,
        requestedPage: Int,
        reply: ChatLogReply,
        titleOf: (ChatLogStore.Result) -> String,
        query: () -> ChatLogStore.Result
    ): Boolean {
        if (!config.chatLogEnabled()) {
            reply.text("聊天记录查询已在配置中关闭（chat-log.enabled=false）。")
            return true
        }
        val now = System.currentTimeMillis()
        val cooldown = config.chatLogCooldownSeconds() * 1000
        lastRequestAt[groupOpenId]?.let { if (now - it < cooldown) { reply.busy(); return true } }
        if (!inFlight.add(groupOpenId)) { reply.busy(); return true }
        lastRequestAt[groupOpenId] = now
        val worker = executor ?: run { inFlight.remove(groupOpenId); reply.text("聊天记录功能未就绪。"); return true }
        val serverName = config.serverName()
        try {
            worker.execute {
                try {
                    if (stopped) return@execute
                    val result = query()
                    if (result.totalPages >= 1 && requestedPage > result.totalPages) {
                        reply.outOfRange(requestedPage, result.totalPages); return@execute
                    }
                    val maxLength = config.chatLogMaxLength()
                    val png = ChatLogRenderer.renderWithTitle(
                        serverName, result.entries, result.page, result.totalPages,
                        result.totalEntries, titleOf(result), maxLength
                    )
                    reply.image(png, " ")
                } catch (error: Throwable) {
                    plugin.log_error("聊天记录渲染失败: ${error.message}")
                    reply.failed(error.message ?: "unknown")
                } finally { inFlight.remove(groupOpenId) }
            }
        } catch (error: Throwable) {
            inFlight.remove(groupOpenId)
            reply.failed(error.message ?: "queue closed")
        }
        return true
    }
}
