package agent.events.commands

import agent.HuHoBot
import agent.chatlog.ChatLogBridge
import agent.chatlog.ChatLogQueryCompiler
import agent.chatlog.ChatLogReply
import io.github.kloping.qqbot.api.v2.GroupMessageEvent
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/** Public read-only views of recent server chat, rendered in the same visual language as 查在线. */
class ChatLogCommands : CommandSupport() {

    private val playerPattern = Regex("[A-Za-z0-9_]{1,16}")
    /** 尾部页码标记：#3 或 第3页 —— 显式标注，避免与「玩家名就是数字」产生歧义。 */
    private val pageSuffix = Regex("[\\s，,]*(?:#(\\d{1,3})|第(\\d{1,3})页)\\s*$")

    @Commands(command = "聊天记录", describe = "查看公共聊天（图片，可翻页）")
    fun recentChat(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        val page = pageOrReply(plugin, event, params, "/聊天记录 [页码]") ?: return
        request(plugin, event, null, page)
    }

    @Commands(command = "玩家聊天", describe = "查看指定玩家的公共聊天")
    fun playerChat(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        val pieces = params.trim().split(Regex("\\s+"), limit = 2)
        val player = pieces.firstOrNull()?.trim().orEmpty()
        if (!player.matches(playerPattern)) {
            reply(plugin, event, "用法：/玩家聊天 <玩家名> [页码]")
            return
        }
        val page = pageOrReply(plugin, event, pieces.getOrNull(1) ?: "", "/玩家聊天 <玩家名> [页码]") ?: return
        request(plugin, event, player, page)
    }

    /**
     * 排除指定玩家的聊天记录。
     * 用法：/聊天记录排除 <玩家名1,玩家名2,...> [#页码]
     * 玩家名支持中英文逗号分隔（最多 10 个）；页码用 #2 或 第2页 标注，
     * 因此玩家名本身是数字（如「3」）也不会与页码混淆。
     */
    @Commands(command = "聊天记录排除", describe = "排除指定玩家查看公共聊天")
    fun recentChatExcluding(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        val usage = "/聊天记录排除 <玩家名1,玩家名2> [#页码]"
        val parsed = stripPage(params)
        val body = parsed.first.replace('，', ',').trim()
        if (body.isEmpty()) {
            reply(plugin, event, "用法：$usage\n页码写成 #2 或 第2页（玩家名是数字时也不会和页码混淆）。")
            return
        }
        val names = mutableListOf<String>()
        for (raw in body.split(',')) {
            val name = raw.trim()
            if (name.isEmpty()) continue
            if (!name.matches(playerPattern)) {
                reply(plugin, event, "玩家名「$name」不合法（1~16 位字母/数字/下划线）。\n用法：$usage")
                return
            }
            if (names.size >= MAX_EXCLUDE_NAMES) {
                reply(plugin, event, "一次最多排除 $MAX_EXCLUDE_NAMES 名玩家。")
                return
            }
            names.add(name)
        }
        if (names.isEmpty()) {
            reply(plugin, event, "用法：$usage")
            return
        }
        if (!ChatLogBridge.available()) {
            reply(plugin, event, "当前服务端未启用聊天记录图片（platform=spigot 时可用）。")
            return
        }
        val handled = ChatLogBridge.handleExclude(groupId(event), names, parsed.second, replyHandler(plugin, event))
        if (!handled) reply(plugin, event, "当前版本不支持排除筛选，请升级服务端插件。")
    }

    /**
     * 正则高级筛选聊天记录。
     * 用法：/聊天记录高级 <正则> [#页码]
     * 支持 /正则/isms 包裹与标志位；变量：{玩家}{数字}{时间}{任意}。
     * 匹配目标为「玩家名: 消息」拼接文本。
     */
    @Commands(command = "聊天记录高级", describe = "正则高级筛选公共聊天")
    fun recentChatAdvanced(plugin: HuHoBot, event: GroupMessageEvent, params: String) {
        val usage = "/聊天记录高级 <表达式> [#页码]"
        val parsed = stripPage(params)
        val raw = parsed.first
        if (raw.isEmpty()) {
            reply(plugin, event,
                "用法：$usage\n" +
                    "① 正则：交易|出售   或   /交易|出售/i\n" +
                    "② 通配符：通配:*交易*（* 任意串，? 单字符）\n" +
                    "③ 运算式：交易 && 钻石   交易 || 出售   交易 && !bot\n" +
                    "变量：{玩家}{数字}{时间}{任意}；忽略大小写前缀 i:；运算式项可写 re:正则")
            return
        }
        val pattern = try {
            ChatLogQueryCompiler.compile(raw)
        } catch (error: PatternSyntaxException) {
            val desc = error.description ?: "语法错误"
            reply(plugin, event, "表达式无效：$desc（位置 ${error.index}）\n用法：$usage")
            return
        }
        if (!ChatLogBridge.available()) {
            reply(plugin, event, "当前服务端未启用聊天记录图片（platform=spigot 时可用）。")
            return
        }
        val handled = ChatLogBridge.handleRegex(groupId(event), pattern, raw, parsed.second, replyHandler(plugin, event))
        if (!handled) reply(plugin, event, "当前版本不支持正则筛选，请升级服务端插件。")
    }

    private fun pageOrReply(plugin: HuHoBot, event: GroupMessageEvent, raw: String, usage: String): Int? {
        val text = raw.trim()
        val page = if (text.isEmpty()) 1 else text.toIntOrNull()
        if (page == null || page < 1 || page > 999) {
            reply(plugin, event, "用法：$usage")
            return null
        }
        return page
    }

    private fun replyHandler(plugin: HuHoBot, event: GroupMessageEvent) = object : ChatLogReply {
        override fun image(png: ByteArray, caption: String) = replyWithImgBytes(plugin, event, caption, png)
        override fun text(message: String) = reply(plugin, event, message)
        override fun busy() = reply(plugin, event, "查询太频繁，请稍后再试。")
        override fun outOfRange(page: Int, totalPages: Int) =
            reply(plugin, event, "页码超出范围：当前共 $totalPages 页。")
        override fun failed(message: String) {
            plugin.log_warning("聊天记录图片失败: $message")
            reply(plugin, event, "聊天记录生成失败，请稍后再试。")
        }
    }

    private fun request(plugin: HuHoBot, event: GroupMessageEvent, player: String?, page: Int) {
        if (!ChatLogBridge.available()) {
            reply(plugin, event, "当前服务端未启用聊天记录图片（platform=spigot 时可用）。")
            return
        }
        val handled = ChatLogBridge.handle(groupId(event), player, page, replyHandler(plugin, event))
        if (!handled) reply(plugin, event, "聊天记录功能未就绪，请稍后再试。")
    }

    companion object {
        private const val MAX_EXCLUDE_NAMES = 10
        private const val MAX_PATTERN_LENGTH = 200

        /** 解析尾部页码标记（#N / 第N页），返回剩余正文与页码。 */
        fun stripPage(params: String): Pair<String, Int> {
            val text = params.trim()
            val m = Regex("[\\s，,]*(?:#(\\d{1,3})|第(\\d{1,3})页)\\s*$").find(text)
            var page = 1
            var body = text
            if (m != null) {
                page = (m.groupValues[1].takeIf(String::isNotEmpty) ?: m.groupValues[2]).toIntOrNull() ?: 1
                body = text.substring(0, m.range.first).trim()
            }
            if (page < 1 || page > 999) page = 1
            return body to page
        }
    }
}
