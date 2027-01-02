package agent.spigot.chatlog

import java.util.ArrayDeque
import java.util.concurrent.CopyOnWriteArrayList

/** Bounded, memory-only public chat history. Nothing is persisted: logs stay where the owner chose. */
object ChatLogStore {
    data class Entry(val name: String, val display: String, val message: String, val at: Long)

    /** 公共聊天监听器：Addon 可订阅新聊天（回调在记录线程上，禁止阻塞）。 */
    fun interface Listener {
        fun onChat(entry: Entry)
    }

    private val listeners = CopyOnWriteArrayList<Listener>()
    private val entries = ArrayDeque<Entry>()
    @Volatile private var maximum = 300

    /** 订阅公共聊天（Addon 生态 API；旧代码零影响）。 */
    fun addListener(listener: Listener) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    /** 最近聊天快照（旧→新），供 Addon 只读分析。 */
    @Synchronized fun snapshot(limit: Int): List<Entry> {
        val all = entries.toList()
        val from = (all.size - limit.coerceAtLeast(0)).coerceAtLeast(0)
        return all.subList(from, all.size).toList()
    }

    @Synchronized fun configure(keep: Int) {
        maximum = keep.coerceIn(30, 5000)
        while (entries.size > maximum) entries.removeFirst()
    }

    @Synchronized fun record(entry: Entry) {
        entries.addLast(entry)
        while (entries.size > maximum) entries.removeFirst()
        for (listener in listeners) {
            try { listener.onChat(entry) } catch (_: Throwable) { /* Addon 异常隔离 */ }
        }
    }

    @Synchronized fun clear() = entries.clear()

    @Synchronized fun size(): Int = entries.size

    /**
     * Newest first. A long message occupies two visual slots so a page never becomes wall-to-wall
     * text and the rendered image stays readable.
     */
    @Synchronized fun page(playerFilter: String?, requestedPage: Int, pageSize: Int, maxLength: Int): Result {
        val filter: ((Entry) -> Boolean)? = playerFilter?.let { name -> { entry: Entry -> entry.name.equals(name, true) } }
        return pageFiltered(filter, requestedPage, pageSize, maxLength)
    }

    /**
     * 通用过滤分页：filter 为 null 表示不过滤。
     * 供「聊天记录排除」（排除多玩家）与「聊天记录高级」（正则筛选）复用。
     */
    @Synchronized fun pageFiltered(filter: ((Entry) -> Boolean)?, requestedPage: Int, pageSize: Int, maxLength: Int): Result {
        val filtered = entries.filter { entry ->
            filter?.let { runCatching { it(entry) }.getOrDefault(false) } ?: true
        }.asReversed()
        return paginate(filtered, requestedPage, pageSize, maxLength)
    }

    private fun paginate(filtered: List<Entry>, requestedPage: Int, pageSize: Int, maxLength: Int): Result {
        if (filtered.isEmpty()) return Result(emptyList(), 0, 1, 0)
        val pages = mutableListOf<MutableList<Entry>>()
        var current = mutableListOf<Entry>()
        var slots = 0
        for (entry in filtered) {
            val cost = if (entry.message.length <= maxLength) 1 else 2
            if (current.isNotEmpty() && slots + cost > pageSize) {
                pages.add(current); current = mutableListOf(); slots = 0
            }
            current.add(entry); slots += cost
        }
        if (current.isNotEmpty()) pages.add(current)
        // A pathological single entry still belongs to exactly one page, never dropped.
        val total = pages.size.coerceAtLeast(1)
        val index = (requestedPage - 1).coerceIn(0, total - 1)
        return Result(pages.getOrElse(index) { mutableListOf() }, index + 1, total, filtered.size)
    }

    data class Result(val entries: List<Entry>, val page: Int, val totalPages: Int, val totalEntries: Int)
}
