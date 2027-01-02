package agent.chatlog

import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/**
 * 聊天记录高级筛选编译器。
 *
 * 把用户友好的查询语法编译成单个 [Pattern]，匹配目标为「玩家名: 消息」：
 * - **正则**（默认）：`交易|出售`、`/交易|出售/i`（标志位 i/s/m）
 * - **通配符**：`通配:*交易*`、`glob:?钻石*`（* 任意串，? 单字符）
 * - **运算式**：`交易 && 钻石`（同时）、`交易 || 出售`（任一）、`交易 && !bot`（排除）；
 *   亦可用前缀 `表达式:` / `expr:` 强制。
 * - 变量（各模式通用）：`{玩家}{数字}{时间}{任意}`
 * - 大小写：任意模式前加 `i:`（如 `i:通配:*diamond*`）
 *
 * 运算式中每项默认按通配符解释，`re:` 前缀可显式写正则项。
 */
object ChatLogQueryCompiler {

    /** 允许的最大输入长度（防灾难性回溯/超长模式）。 */
    const val MAX_LENGTH: Int = 200

    fun compile(raw: String?): Pattern {
        var text = raw?.trim().orEmpty()
        if (text.isEmpty()) throw PatternSyntaxException("表达式为空", text, 0)
        if (text.length > MAX_LENGTH) throw PatternSyntaxException("表达式过长（上限 $MAX_LENGTH 字符）", text, 0)

        var flags = 0
        if (text.length > 2 && (text.startsWith("i:") || text.startsWith("I:"))) {
            flags = flags or Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
            text = text.substring(2).trim()
        }

        // /regex/flags 包裹
        if (text.length > 2 && text.startsWith("/")) {
            val close = text.lastIndexOf('/')
            if (close > 0) {
                val inner = text.substring(1, close)
                for (c in text.substring(close + 1).trim()) {
                    when (c) {
                        'i' -> flags = flags or Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
                        's' -> flags = flags or Pattern.DOTALL
                        'm' -> flags = flags or Pattern.MULTILINE
                        else -> {}
                    }
                }
                return Pattern.compile(expandVariables(inner), flags)
            }
        }

        // 通配符前缀
        var body = text
        for (prefix in arrayOf("通配:", "glob:", "GLOB:", "g:")) {
            if (body.startsWith(prefix)) {
                body = body.substring(prefix.length).trim()
                if (body.isEmpty()) throw PatternSyntaxException("通配符表达式为空", text, 0)
                return Pattern.compile(globToRegexFragment(body), flags)
            }
        }

        // 运算式前缀或自动检测（要求带空格的 && / ||，避免误伤正则）
        var exprMode = false
        for (prefix in arrayOf("表达式:", "expr:", "e:")) {
            if (body.startsWith(prefix)) {
                exprMode = true
                body = body.substring(prefix.length).trim()
                break
            }
        }
        if (!exprMode && (body.contains(" && ") || body.contains(" || "))) exprMode = true
        if (exprMode) {
            if (body.isEmpty()) throw PatternSyntaxException("运算式为空", text, 0)
            return Pattern.compile(compileExpression(body), Pattern.DOTALL or flags)
        }

        // 默认：正则
        return Pattern.compile(expandVariables(body), flags)
    }

    // ==================== 运算式 ====================

    /**
     * 编译 AND/OR/NOT 运算式为锚定正则：
     * `\A(?:(?=[\s\S]*?A)(?![\s\S]*?B)...|...)[\s\S]*`。
     * 每个 OR 组是一串零宽断言；find() 在 pos0 一次性判定。
     */
    fun compileExpression(expression: String): String {
        val orGroups = splitTop(expandVariables(expression), "||")
        val out = StringBuilder("\\A(?:")
        var firstGroup = true
        for (group in orGroups) {
            val g = group.trim()
            if (g.isEmpty()) continue
            val assertions = StringBuilder()
            var hasItem = false
            for (item in splitTop(g, "&&")) {
                var it = item.trim()
                if (it.isEmpty()) continue
                val negated = it.startsWith("!")
                if (negated) it = it.substring(1).trim()
                if (it.isEmpty()) throw PatternSyntaxException("! 后缺少内容", expression, 0)
                val fragment = if (it.startsWith("re:")) {
                    expandVariables(it.substring(3).trim()).also {
                        if (it.isEmpty()) throw PatternSyntaxException("re: 后缺少正则", expression, 0)
                    }
                } else {
                    globToRegexFragment(it) // 运算式项默认按通配符解释
                }
                assertions.append(if (negated) "(?![\\s\\S]*?(?:" else "(?=[\\s\\S]*?(?:").append(fragment).append("))")
                hasItem = true
            }
            if (!hasItem) continue
            if (!firstGroup) out.append('|')
            out.append(assertions)
            firstGroup = false
        }
        if (firstGroup) throw PatternSyntaxException("运算式没有有效项", expression, 0)
        out.append(")[\\s\\S]*")
        return out.toString()
    }

    /** 按分隔符拆分（运算式语法不支持括号嵌套，保持简单）。 */
    fun splitTop(text: String, sep: String): List<String> {
        val parts = mutableListOf<String>()
        var from = 0
        while (true) {
            val idx = text.indexOf(sep, from)
            if (idx < 0) { parts.add(text.substring(from)); break }
            parts.add(text.substring(from, idx))
            from = idx + sep.length
        }
        return parts
    }

    // ==================== 通配符 ====================

    /** 通配符 → 正则片段：* → .*，? → .，其余正则元字符转义；变量片段保留原样。 */
    fun globToRegexFragment(glob: String): String {
        // 变量先替换为占位符，转义后再还原，避免变量产物被转义
        val tokens = mutableListOf<String>()
        var work = glob
        val withTokens = StringBuilder()
        val vars = arrayOf(
            "{玩家}" to "[A-Za-z0-9_]{1,16}", "{player}" to "[A-Za-z0-9_]{1,16}",
            "{数字}" to "\\d+", "{number}" to "\\d+",
            "{时间}" to "\\d{1,2}:\\d{2}(?::\\d{2})?", "{time}" to "\\d{1,2}:\\d{2}(?::\\d{2})?",
            "{任意}" to "[\\s\\S]*", "{any}" to "[\\s\\S]*"
        )
        for ((key, fragment) in vars) {
            while (true) {
                val at = work.indexOf(key)
                if (at < 0) break
                withTokens.append(work, 0, at).append('\u0001').append(tokens.size).append('\u0002')
                tokens.add(fragment)
                work = work.substring(at + key.length)
            }
        }
        withTokens.append(work)
        var escaped = escapeGlob(withTokens.toString())
        for (i in tokens.indices) {
            escaped = escaped.replace("\u0001$i\u0002", tokens[i])
        }
        return escaped
    }

    private fun escapeGlob(glob: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < glob.length) {
            val c = glob[i]
            if (c == '\u0001') {
                val end = glob.indexOf('\u0002', i)
                if (end < 0) { sb.append(c); i++; continue }
                sb.append(glob, i, end + 1)
                i = end + 1
                continue
            }
            when (c) {
                '*' -> sb.append("[\\s\\S]*")
                '?' -> sb.append('.')
                '\\', '.', '^', '$', '|', '(', ')', '[', ']', '{', '}', '+' -> sb.append('\\').append(c)
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    // ==================== 变量 ====================

    /** 变量展开（正则模式用）：中文/英文两种写法。 */
    fun expandVariables(expr: String): String = expr
        .replace("{玩家}", "[A-Za-z0-9_]{1,16}").replace("{player}", "[A-Za-z0-9_]{1,16}")
        .replace("{数字}", "\\d+").replace("{number}", "\\d+")
        .replace("{时间}", "\\d{1,2}:\\d{2}(?::\\d{2})?").replace("{time}", "\\d{1,2}:\\d{2}(?::\\d{2})?")
        .replace("{任意}", "[\\s\\S]*").replace("{any}", "[\\s\\S]*")
}
