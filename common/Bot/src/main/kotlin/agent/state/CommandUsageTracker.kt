package agent.state

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** 群命令使用量统计（内存计数）。用于指令面板按使用量排序（阈值 10 次生效）。 */
object CommandUsageTracker {
    const val SORT_THRESHOLD = 10
    private const val MAX_GROUPS = 256
    private const val MAX_CMDS_PER_GROUP = 64
    private val usage = ConcurrentHashMap<String, ConcurrentHashMap<String, AtomicLong>>()

    fun record(groupOpenId: String, command: String) {
        if (groupOpenId.isBlank() || command.isBlank()) return
        val cmds = usage.computeIfAbsent(groupOpenId) { ConcurrentHashMap() }
        if (cmds.size >= MAX_CMDS_PER_GROUP && !cmds.containsKey(command.trim())) return
        val total = cmds.computeIfAbsent(command.trim()) { AtomicLong() }
        val now = total.incrementAndGet()
        if (now == 1L && usage.size > MAX_GROUPS) {
            usage.keys.firstOrNull()?.let { usage.remove(it) }
        }
    }

    fun totalFor(groupOpenId: String): Long =
        usage[groupOpenId]?.values?.sumOf { it.get() } ?: 0L

    fun usageSnapshot(groupOpenId: String): Map<String, Long> {
        val cmds = usage[groupOpenId] ?: return emptyMap()
        return cmds.entries.associate { it.key to it.value.get() }
    }

    fun shouldSortByUsage(groupOpenId: String): Boolean = totalFor(groupOpenId) >= SORT_THRESHOLD

    fun restore(groupOpenId: String, counts: Map<String, Long>) {
        if (counts.isEmpty()) return
        val cmds = usage.computeIfAbsent(groupOpenId) { ConcurrentHashMap() }
        counts.forEach { (k, v) -> cmds.computeIfAbsent(k) { AtomicLong() }.set(v) }
    }
}
