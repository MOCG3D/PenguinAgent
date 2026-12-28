package agent.state

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 每群黑名单（AI 工具 + 入站消息过滤共用）。
 * 存储：data/blacklist/<groupOpenid>.txt，每行一个 user_openid。原子写。
 */
object BlacklistStore {
    private const val MAX_ENTRIES = 512
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private val cache = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
    private var baseDir: File? = null

    private fun dir(): File {
        baseDir?.let { return it }
        synchronized(this) {
            baseDir?.let { return it }
            val plugin = agent.provider.BotShared.getPluginOrNull()
            val dataFolder = plugin?.getDataDirectory() ?: File("plugins/HuHoBotPenguin")
            val d = File(dataFolder, "data/blacklist")
            if (!d.exists()) d.mkdirs()
            baseDir = d
            return d
        }
    }

    private fun lockFor(group: String): Any = locks.computeIfAbsent(group) { Any() }
    private fun fileFor(group: String): File = File(dir(), group.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".txt")

    private fun load(group: String): MutableSet<String> {
        val f = fileFor(group)
        val out = mutableSetOf<String>()
        if (f.isFile) {
            try {
                Files.readAllLines(f.toPath(), StandardCharsets.UTF_8).forEach { line ->
                    val t = line.trim()
                    if (t.isNotEmpty() && !t.startsWith("#")) out.add(t)
                }
            } catch (_: IOException) { }
        }
        return out
    }

    private fun save(group: String, set: Set<String>) {
        try {
            val f = fileFor(group)
            val tmp = File(f.parentFile, f.name + ".tmp")
            Files.write(tmp.toPath(), set.sorted(), StandardCharsets.UTF_8)
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) { }
    }

    fun add(group: String, user: String): Boolean {
        if (group.isBlank() || user.isBlank()) return false
        val u = user.trim()
        synchronized(lockFor(group)) {
            val set = cache.computeIfAbsent(group) { load(group) }
            if (!set.add(u)) return false
            save(group, set)
            return true
        }
    }

    fun remove(group: String, user: String): Boolean {
        if (group.isBlank() || user == null) return false
        synchronized(lockFor(group)) {
            val set = cache.computeIfAbsent(group) { load(group) }
            if (!set.remove(user.trim())) return false
            save(group, set)
            return true
        }
    }

    fun isBlocked(group: String, user: String): Boolean {
        if (group.isBlank() || user == null) return false
        val set = cache.computeIfAbsent(group) { load(group) }
        return set.contains(user.trim())
    }

    fun list(group: String): List<String> {
        if (group.isBlank()) return emptyList()
        val set = cache.computeIfAbsent(group) { load(group) }
        return set.sorted()
    }
}
