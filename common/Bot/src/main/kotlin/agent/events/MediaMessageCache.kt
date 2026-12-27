package agent.events

import java.util.LinkedHashMap

/** 群媒体消息缓存：msgId → 媒体描述。供引用消息回查。LRU+TTL。 */
object MediaMessageCache {
    private const val MAX_ENTRIES = 512
    private const val TTL_MS = 60 * 60_000L
    private val cache = LinkedHashMap<String, Entry>()

    data class Entry(val senderName: String, val text: String, val mediaDesc: String, val at: Long)

    fun put(messageId: String?, senderName: String, text: String?, mediaDesc: String?) {
        if (messageId.isNullOrBlank()) return
        val now = System.currentTimeMillis()
        synchronized(cache) {
            prune(now)
            cache[messageId] = Entry(senderName, text ?: "", mediaDesc ?: "", now)
        }
    }

    fun describe(messageId: String?): String? {
        if (messageId.isNullOrBlank()) return null
        val now = System.currentTimeMillis()
        synchronized(cache) {
            prune(now)
            val e = cache[messageId] ?: return null
            val sb = StringBuilder("被引用的消息（").append(e.senderName).append("）：")
            if (e.text.isNotEmpty()) sb.append(e.text)
            if (e.mediaDesc.isNotEmpty()) sb.append(' ').append(e.mediaDesc)
            return sb.toString()
        }
    }

    fun describeRecent(): String? {
        synchronized(cache) {
            prune(System.currentTimeMillis())
            val last = cache.values.lastOrNull() ?: return null
            val sb = StringBuilder("被引用的消息（").append(last.senderName).append("）：")
            if (last.text.isNotEmpty()) sb.append(last.text)
            if (last.mediaDesc.isNotEmpty()) sb.append(' ').append(last.mediaDesc)
            return sb.toString()
        }
    }

    private fun prune(now: Long) {
        val it = cache.entries.iterator()
        while (it.hasNext()) {
            if (now - it.next().value.at > TTL_MS) it.remove()
        }
        while (cache.size > MAX_ENTRIES) {
            val it2 = cache.entries.iterator()
            if (it2.hasNext()) { it2.next(); it2.remove() } else break
        }
    }
}
