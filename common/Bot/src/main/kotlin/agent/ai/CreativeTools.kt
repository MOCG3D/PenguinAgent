package agent.ai

import com.alibaba.fastjson.JSONArray
import com.alibaba.fastjson.JSONObject
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** AI 创作工具组：函数绘图 / SVG 生成 → 自检 → 发送。安全白名单防注入。 */
object CreativeTools {
    const val TOOL_PLOT_FUNCTION = "plot_function"
    const val TOOL_GENERATE_SVG = "generate_svg"

    val NAMES: Set<String> = setOf(TOOL_PLOT_FUNCTION, TOOL_GENERATE_SVG)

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
        out.add(tool(TOOL_PLOT_FUNCTION,
            "绘制数学函数图像并发送。expression 支持 x 变量、+ - * / ^ ()、sin/cos/tan/sqrt/abs/log/exp。",
            listOf("expression", "xMin", "xMax", "title"),
            listOf("关于 x 的表达式，如 sin(x)*x 或 x^2-3", "可选，x 最小值（默认 -10）", "可选，x 最大值（默认 10）", "可选，图标题"),
            true))
        out.add(tool(TOOL_GENERATE_SVG,
            "按 SVG 源码生成图片并发送。只允许图形元素（svg/g/rect/circle/ellipse/line/polyline/polygon/path/text/defs/use），尺寸最大 2000x2000。",
            listOf("svg", "title"),
            listOf("完整的 <svg>…</svg> 源码", "可选，说明文字"),
            true))
        return out
    }

    fun execute(plugin: agent.HuHoBot, groupOpenId: String, name: String, args: JSONObject?): String {
        when (name) {
            TOOL_PLOT_FUNCTION -> {
                val expr = args?.getString("expression")?.trim()
                    ?: return "缺少 expression 参数"
                val xMin = args.getString("xMin")?.trim()?.toDoubleOrNull() ?: -10.0
                val xMax = args.getString("xMax")?.trim()?.toDoubleOrNull() ?: 10.0
                if (xMax <= xMin) return "xMax 必须大于 xMin"
                if (abs(xMax - xMin) > 1e6) return "取值范围过大"
                val title = args.getString("title")?.trim().takeUnless { it.isNullOrEmpty() } ?: "y = $expr"
                val png = renderPlot(expr, xMin, xMax, title)
                    ?: return "绘图失败：表达式无法解析或包含不支持的字符（只允许 x、数字、+ - * / ^ () , . 与 sin/cos/tan/sqrt/abs/log/exp）"
                val ok = agent.QClient.sendGroupMediaBinary(groupOpenId, 1,
                    "plot-" + System.currentTimeMillis() + ".png", png)
                return if (ok) "函数图像已生成并发送：$expr" else "图像生成成功但发送失败（见日志）"
            }
            TOOL_GENERATE_SVG -> {
                val svg = args?.getString("svg")?.trim()
                    ?: return "缺少 svg 参数"
                val check = validateSvg(svg)
                if (check != null) return "SVG 校验失败：$check"
                val png = svgToPng(svg) ?: return "SVG 渲染失败（语法错误或尺寸超限，最大 2000x2000）"
                val ok = agent.QClient.sendGroupMediaBinary(groupOpenId, 1,
                    "svg-" + System.currentTimeMillis() + ".png", png)
                return if (ok) "SVG 图像已渲染并发送" else "SVG 渲染成功但发送失败（见日志）"
            }
            else -> return "未知工具：$name"
        }
    }

    private fun exprSafe(e: String): Boolean =
        e.matches(Regex("[xX0-9+\\-*/^().,\\s a-zA-Z]{1,200}")) &&
            !Regex("(System|Runtime|exec|class|import)").containsMatchIn(e)

    /** 极简安全表达式求值（递归下降，无反射无 ScriptEngine）。 */
    private class ExprParser(val s: String) {
        var i = 0
        val funcs: Map<String, (Double) -> Double> = mapOf(
            "sin" to { x -> sin(x) }, "cos" to { x -> cos(x) }, "tan" to { x -> tan(x) },
            "sqrt" to { x -> sqrt(x) }, "abs" to { x -> abs(x) }, "log" to { x -> ln(x) },
            "exp" to { x -> exp(x) })

        fun parse(): Double {
            val v = parseExpr()
            if (i < s.length) throw IllegalArgumentException("unexpected char at $i")
            return v
        }

        fun parseExpr(): Double {
            var v = parseTerm()
            while (i < s.length) {
                when (s[i]) {
                    '+' -> { i++; v += parseTerm() }
                    '-' -> { i++; v -= parseTerm() }
                    else -> break
                }
            }
            return v
        }

        fun parseTerm(): Double {
            var v = parseFactor()
            while (i < s.length) {
                when (s[i]) {
                    '*' -> { i++; v *= parseFactor() }
                    '/' -> { i++; v /= parseFactor() }
                    else -> break
                }
            }
            return v
        }

        fun parseFactor(): Double {
            val base = parseUnary()
            if (i < s.length && s[i] == '^') {
                i++
                return Math.pow(base, parseFactor())
            }
            return base
        }

        fun parseUnary(): Double {
            if (i < s.length && s[i] == '-') { i++; return -parseUnary() }
            if (i < s.length && s[i] == '+') { i++; return parseUnary() }
            return parseAtom()
        }

        fun parseAtom(): Double {
            if (i < s.length && s[i] == '(') {
                i++
                val v = parseExpr()
                if (i >= s.length || s[i] != ')') throw IllegalArgumentException("missing )")
                i++
                return v
            }
            for ((name, fn) in funcs) {
                if (s.regionMatches(i, name, 0, name.length, true)) {
                    i += name.length
                    if (i >= s.length || s[i] != '(') throw IllegalArgumentException("missing ( after $name")
                    i++
                    val arg = parseExpr()
                    if (i >= s.length || s[i] != ')') throw IllegalArgumentException("missing ) in func")
                    i++
                    return fn(arg)
                }
            }
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (i == start) throw IllegalArgumentException("unexpected char at $i")
            return s.substring(start, i).toDouble()
        }
    }


    private fun renderPlot(expr: String, xMin: Double, xMax: Double, title: String): ByteArray? {
        val cleaned = expr.replace(Regex("\\s+"), "")
        if (!exprSafe(cleaned)) return null
        val W = 1200; val H = 800; val PAD = 70
        return try {
            val img = BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = Color(10, 18, 32)
            g.fillRect(0, 0, W, H)
            g.color = Color(230, 238, 248)
            g.font = Font(Font.SANS_SERIF, Font.BOLD, 30)
            g.drawString(title, PAD, 44)
            g.color = Color(40, 56, 80)
            var gx = PAD
            while (gx < W - PAD) { g.drawLine(gx, PAD + 40, gx, H - PAD); gx += (W - 2 * PAD) / 20 }
            var gy = PAD + 40
            while (gy < H - PAD) { g.drawLine(PAD, gy, W - PAD, gy); gy += (H - PAD - 40 - PAD) / 12 }
            val plotW = W - 2 * PAD; val plotH = H - 2 * PAD - 40
            g.color = Color(103, 232, 249)
            if (xMin < 0 && xMax > 0) {
                val axisX = PAD + ((0 - xMin) / (xMax - xMin) * plotW).toInt()
                g.drawLine(axisX, PAD + 40, axisX, H - PAD)
            }
            val N = 800
            val ys = DoubleArray(N + 1) { Double.NaN }
            var yMin = Double.MAX_VALUE; var yMax = -Double.MAX_VALUE
            var valid = false
            for (i in 0..N) {
                val x = xMin + (xMax - xMin) * i / N
                try {
                    val y = ExprParser(cleaned.replace(Regex("(?i)\\bx\\b"), x.toString())).parse()
                    if (y.isNaN() || y.isInfinite()) { ys[i] = Double.NaN; continue }
                    ys[i] = y; valid = true
                    yMin = min(yMin, y); yMax = max(yMax, y)
                } catch (_: Throwable) { ys[i] = Double.NaN }
            }
            if (!valid) return null
            val span = max(yMax - yMin, 1e-9)
            val padV = span * 0.1
            val yLo = yMin - padV; val yHi = yMax + padV
            g.color = Color(250, 179, 122)
            var prevX = -1; var prevY = -1
            for (i in 0..N) {
                if (ys[i].isNaN()) { prevX = -1; continue }
                val x = xMin + (xMax - xMin) * i / N
                val px = PAD + ((x - xMin) / (xMax - xMin) * plotW).toInt()
                val py = PAD + 40 + ((yHi - ys[i]) / (yHi - yLo) * plotH).toInt()
                if (prevX > 0) g.drawLine(prevX, prevY, px, py)
                prevX = px; prevY = py
            }
            g.dispose()
            val bos = ByteArrayOutputStream()
            ImageIO.write(img, "png", bos)
            bos.toByteArray()
        } catch (_: Throwable) { null }
    }

    private fun validateSvg(svg: String): String? {
        val lower = svg.lowercase()
        if (!lower.startsWith("<svg") || !lower.contains("</svg>")) return "必须是完整 <svg>…</svg>"
        if (lower.length > 400_000) return "过大"
        for (bad in listOf("<script", "onload", "onerror", "onclick", "javascript:",
            "<foreignobject", "<iframe", "<embed", "<object", "xlink:href=\"http", "href=\"http")) {
            if (lower.contains(bad)) return "包含被禁止的元素/属性: $bad"
        }
        val w = Regex("width\\s*=\\s*\"?(\\d+)", RegexOption.IGNORE_CASE).find(svg)?.groupValues?.get(1)?.toInt() ?: 800
        val h = Regex("height\\s*=\\s*\"?(\\d+)", RegexOption.IGNORE_CASE).find(svg)?.groupValues?.get(1)?.toInt() ?: 600
        if (w > 2000 || h > 2000) return "尺寸超限（最大 2000x2000）"
        return null
    }

    private fun num(at: String, key: String): Double =
        Regex(Regex.escape(key) + "\\s*=\\s*\"?(-?\\d+(?:\\.\\d+)?)").find(at)?.groupValues?.get(1)?.toDouble() ?: 0.0

    private fun attr(at: String, key: String, def: String): String =
        Regex("$key\\s*=\\s*\"([^\"]*)\"").find(at)?.groupValues?.get(1) ?: def

    private fun parseColor(s: String?): Color {
        if (s == null) return Color.CYAN
        return try {
            if (s.startsWith("#")) Color(s.substring(1).toInt(16))
            else when (s.lowercase()) {
                "red" -> Color.RED; "blue" -> Color.BLUE
                "green" -> Color(52, 211, 153); "black" -> Color.BLACK
                "white" -> Color.WHITE; "orange" -> Color.ORANGE
                "yellow" -> Color.YELLOW
                else -> Color.CYAN
            }
        } catch (_: Throwable) { Color.CYAN }
    }

    private fun svgToPng(svg: String): ByteArray? {
        return try {
            var w = 800; var h = 600
            Regex("width\\s*=\\s*\"?(\\d+)").find(svg)?.groupValues?.get(1)?.toInt()?.let { w = it }
            Regex("height\\s*=\\s*\"?(\\d+)").find(svg)?.groupValues?.get(1)?.toInt()?.let { h = it }
            val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
            val g = img.createGraphics()
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = Color.WHITE
            g.fillRect(0, 0, w, h)
            val el = Regex("<(rect|circle|line|text|ellipse|polygon)\\b([^>]*)/?>", RegexOption.IGNORE_CASE).findAll(svg).iterator()
            while (el.hasNext()) {
                val m = el.next()
                val tag = m.groupValues[1].lowercase()
                val at = m.groupValues[2]
                val color = parseColor(attr(at, "fill", "#4fc3f7"))
                g.color = color
                when (tag) {
                    "rect" -> {
                        val x = num(at, "x").toInt(); val y = num(at, "y").toInt()
                        val rw = num(at, "width").toInt(); val rh = num(at, "height").toInt()
                        if (at.contains("fill") && attr(at, "fill", "") != "none") g.fillRect(x, y, rw, rh)
                        if (at.contains("stroke")) g.drawRect(x, y, rw, rh)
                    }
                    "circle" -> {
                        val cx = num(at, "cx").toInt(); val cy = num(at, "cy").toInt(); val r = num(at, "r").toInt()
                        if (at.contains("fill") && attr(at, "fill", "") != "none") g.fillOval(cx - r, cy - r, r * 2, r * 2)
                        if (at.contains("stroke")) g.drawOval(cx - r, cy - r, r * 2, r * 2)
                    }
                    "line" -> g.drawLine(num(at, "x1").toInt(), num(at, "y1").toInt(), num(at, "x2").toInt(), num(at, "y2").toInt())
                    "text" -> {
                        val inner = Regex(">([^<]*)<").find(svg.substring(m.range.first))
                        val txt = inner?.groupValues?.get(1) ?: ""
                        g.font = Font(Font.SANS_SERIF, Font.PLAIN, max(12, num(at, "font-size").toInt().takeIf { it > 0 } ?: 16))
                        g.drawString(txt, num(at, "x").toInt(), num(at, "y").toInt())
                    }
                    "ellipse" -> {
                        val cx = num(at, "cx").toInt(); val cy = num(at, "cy").toInt()
                        val rx = num(at, "rx").toInt(); val ry = num(at, "ry").toInt()
                        g.drawOval(cx - rx, cy - ry, rx * 2, ry * 2)
                    }
                    "polygon" -> {
                        val pts = attr(at, "points", "")
                        val xs = IntArray(32); val ys = IntArray(32); var n = 0
                        val pm = Regex("(-?\\d+(?:\\.\\d+)?)[,\\s]+(-?\\d+(?:\\.\\d+)?)").findAll(pts).iterator()
                        while (pm.hasNext() && n < 32) { val m = pm.next(); xs[n] = m.groupValues[1].toDouble().toInt(); ys[n] = m.groupValues[2].toDouble().toInt(); n++ }
                        g.drawPolygon(xs, ys, n)
                    }
                }
            }
            g.dispose()
            val bos = ByteArrayOutputStream()
            ImageIO.write(img, "png", bos)
            bos.toByteArray()
        } catch (_: Throwable) { null }
    }
}
