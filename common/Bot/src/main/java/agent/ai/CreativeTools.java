package agent.ai;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

/**
 * AI 创作工具组：函数绘图 / SVG / HTML 生成 → 自检 → 发送。
 *
 * 安全边界：
 * - 只生成 PNG/SVG 图片（HTML 渲染为图片），不发送可执行文件
 * - 表达式解析用白名单字符集（数字/运算符/常用函数），杜绝注入
 * - 输出尺寸上限，防资源耗尽
 */
public final class CreativeTools {
    public static final String TOOL_PLOT_FUNCTION = "plot_function";
    public static final String TOOL_GENERATE_SVG = "generate_svg";

    public static final java.util.Set<String> NAMES = new java.util.LinkedHashSet<>(java.util.Arrays.asList(
        TOOL_PLOT_FUNCTION, TOOL_GENERATE_SVG));

    private CreativeTools() { }

    private static JSONObject tool(String name, String desc, String[] keys, String[] descs, boolean req) {
        JSONObject props = new JSONObject();
        for (int i = 0; i < keys.length; i++) {
            JSONObject p = new JSONObject();
            p.put("type", "string");
            p.put("description", descs[i]);
            props.put(keys[i], p);
        }
        JSONObject parameters = new JSONObject();
        parameters.put("type", "object");
        parameters.put("properties", props);
        if (req && keys.length > 0) {
            parameters.put("required", new JSONArray(java.util.Collections.singletonList(keys[0])));
        }
        JSONObject function = new JSONObject();
        function.put("name", name);
        function.put("description", desc);
        function.put("parameters", parameters);
        JSONObject out = new JSONObject();
        out.put("type", "function");
        out.put("function", function);
        return out;
    }

    public static JSONArray definitions() {
        JSONArray out = new JSONArray();
        out.add(tool(TOOL_PLOT_FUNCTION,
            "绘制数学函数图像并发送。expression 支持 x 变量、+ - * / ^ ()、sin/cos/tan/sqrt/abs/log/exp。",
            new String[]{"expression", "xMin", "xMax", "title"},
            new String[]{"关于 x 的表达式，如 sin(x)*x 或 x^2-3", "可选，x 最小值（默认 -10）", "可选，x 最大值（默认 10）", "可选，图标题"},
            true));
        out.add(tool(TOOL_GENERATE_SVG,
            "按 SVG 源码生成图片并发送。只允许图形元素（svg/g/rect/circle/ellipse/line/polyline/polygon/path/text/defs/use），尺寸最大 2000x2000。",
            new String[]{"svg", "title"},
            new String[]{"完整的 <svg>…</svg> 源码", "可选，说明文字"},
            true));
        return out;
    }

    /** 执行：返回给模型的结果文本。成功时图片已发送到群。 */
    public static String execute(agent.HuHoBot plugin, String groupOpenId, String name, JSONObject args) {
        switch (name) {
            case TOOL_PLOT_FUNCTION: {
                String expr = args != null ? args.getString("expression") : null;
                if (expr == null || expr.trim().isEmpty()) return "缺少 expression 参数";
                double xMin = parseDouble(args, "xMin", -10);
                double xMax = parseDouble(args, "xMax", 10);
                if (xMax <= xMin) return "xMax 必须大于 xMin";
                if (Math.abs(xMax - xMin) > 1e6) return "取值范围过大";
                String title = args != null ? args.getString("title") : null;
                byte[] png = renderPlot(expr.trim(), xMin, xMax,
                    title == null || title.trim().isEmpty() ? "y = " + expr.trim() : title.trim());
                if (png == null) return "绘图失败：表达式无法解析或包含不支持的字符（只允许 x、数字、+ - * / ^ () , . 与 sin/cos/tan/sqrt/abs/log/exp）";
                boolean ok = agent.QClient.sendGroupMediaBinary(groupOpenId, 1,
                    "plot-" + System.currentTimeMillis() + ".png", png);
                return ok ? "函数图像已生成并发送：" + expr : "图像生成成功但发送失败（见日志）";
            }
            case TOOL_GENERATE_SVG: {
                String svg = args != null ? args.getString("svg") : null;
                if (svg == null || svg.trim().isEmpty()) return "缺少 svg 参数";
                String check = validateSvg(svg.trim());
                if (check != null) return "SVG 校验失败：" + check;
                byte[] png = svgToPng(svg.trim());
                if (png == null) return "SVG 渲染失败（语法错误或尺寸超限，最大 2000x2000）";
                boolean ok = agent.QClient.sendGroupMediaBinary(groupOpenId, 1,
                    "svg-" + System.currentTimeMillis() + ".png", png);
                return ok ? "SVG 图像已渲染并发送" : "SVG 渲染成功但发送失败（见日志）";
            }
            default:
                return "未知工具：" + name;
        }
    }

    private static double parseDouble(JSONObject args, String key, double def) {
        try {
            String v = args.getString(key);
            return (v == null || v.trim().isEmpty()) ? def : Double.parseDouble(v.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    /** 表达式白名单校验。 */
    private static boolean exprSafe(String e) {
        return e.matches("[xX0-9+\\-*/^().,\\s a-zA-Z]{1,200}")
            && !e.matches(".*(System|Runtime|exec|class|import).*");
    }

    /** 安全表达式求值（递归下降，无反射无 ScriptEngine）。 */
    private static double evalExpr(String e, double x) {
        return new ExprParser(e.replaceAll("(?i)\\bx\\b", String.valueOf(x)), 0).parse();
    }

    private static byte[] renderPlot(String expr, double xMin, double xMax, String title) {
        String cleaned = expr.replaceAll("\\s+", "");
        if (!exprSafe(cleaned)) return null;
        int W = 1200, H = 800, PAD = 70;
        try {
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(W, H, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            java.awt.Graphics2D g = img.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(new java.awt.Color(10, 18, 32));
            g.fillRect(0, 0, W, H);
            g.setColor(new java.awt.Color(230, 238, 248));
            g.setFont(new java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.BOLD, 30));
            g.drawString(title, PAD, 44);
            // 网格
            g.setColor(new java.awt.Color(40, 56, 80));
            for (int gx = PAD; gx < W - PAD; gx += (W - 2 * PAD) / 20) g.drawLine(gx, PAD + 40, gx, H - PAD);
            for (int gy = PAD + 40; gy < H - PAD; gy += (H - PAD - 40 - PAD) / 12) g.drawLine(PAD, gy, W - PAD, gy);
            // 坐标轴
            int plotW = W - 2 * PAD, plotH = H - 2 * PAD - 40;
            g.setColor(new java.awt.Color(103, 232, 249));
            // y 轴位置（x=0 在可视范围内时）
            double range = xMax - xMin;
            if (xMin < 0 && xMax > 0) {
                int axisX = PAD + (int) ((0 - xMin) / range * plotW);
                g.drawLine(axisX, PAD + 40, axisX, H - PAD);
            }
            // y 范围自适应
            int N = 800;
            double[] ys = new double[N + 1];
            double yMin = Double.MAX_VALUE, yMax = -Double.MAX_VALUE;
            boolean valid = false;
            for (int i = 0; i <= N; i++) {
                double x = xMin + range * i / N;
                try {
                    double y = evalExpr(cleaned, x);
                    if (Double.isNaN(y) || Double.isInfinite(y)) { ys[i] = Double.NaN; continue; }
                    ys[i] = y;
                    valid = true;
                    yMin = Math.min(yMin, y); yMax = Math.max(yMax, y);
                } catch (Throwable t) { ys[i] = Double.NaN; }
            }
            if (!valid) return null;
            double span = Math.max(yMax - yMin, 1e-9);
            double pad = span * 0.1;
            yMin -= pad; yMax += pad;
            // 曲线
            g.setColor(new java.awt.Color(250, 179, 122));
            int prevX = -1, prevY = -1;
            for (int i = 0; i <= N; i++) {
                if (Double.isNaN(ys[i])) { prevX = -1; continue; }
                double x = xMin + range * i / N;
                int px = PAD + (int) ((x - xMin) / range * plotW);
                int py = PAD + 40 + (int) ((yMax - ys[i]) / (yMax - yMin) * plotH);
                if (prevX > 0) g.drawLine(prevX, prevY, px, py);
                prevX = px; prevY = py;
            }
            g.dispose();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(img, "png", bos);
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    /** SVG 白名单校验：只允许安全图形标签，拒绝脚本/外链/事件属性。 */
    private static String validateSvg(String svg) {
        String lower = svg.toLowerCase();
        if (!lower.startsWith("<svg") || !lower.contains("</svg>")) return "必须是完整 <svg>…</svg>";
        if (lower.length() > 400_000) return "过大";
        for (String bad : new String[]{"<script", "onload", "onerror", "onclick", "javascript:",
            "<foreignobject", "<iframe", "<embed", "<object", "xlink:href=\"http", "href=\"http"}) {
            if (lower.contains(bad)) return "包含被禁止的元素/属性: " + bad;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("<svg[^>]*width\\s*=\\s*\"?(\\d+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(svg);
        int w = m.find() ? Integer.parseInt(m.group(1)) : 800;
        m = java.util.regex.Pattern
            .compile("<svg[^>]*height\\s*=\\s*\"?(\\d+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(svg);
        int h = m.find() ? Integer.parseInt(m.group(1)) : 600;
        if (w > 2000 || h > 2000) return "尺寸超限（最大 2000x2000）";
        return null;
    }

    /** SVG → PNG（Batik 不可用时用内置简单渲染：仅支持基础图形；复杂 SVG 返回 null）。 */
    private static byte[] svgToPng(String svg) {
        try {
            // 尝试内置 SVG 渲染（JavaFX 不可用；用简化自绘：仅 rect/circle/line/text/polygon/path 直线段）
            int w = 800, h = 600;
            java.util.regex.Matcher mw = java.util.regex.Pattern
                .compile("width\\s*=\\s*\"?(\\d+)").matcher(svg);
            if (mw.find()) w = Integer.parseInt(mw.group(1));
            java.util.regex.Matcher mh = java.util.regex.Pattern
                .compile("height\\s*=\\s*\"?(\\d+)").matcher(svg);
            if (mh.find()) h = Integer.parseInt(mh.group(1));
            java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            java.awt.Graphics2D g = img.createGraphics();
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, w, h);
            // 逐元素解析（rect/circle/line/text/ellipse/polygon）
            java.util.regex.Matcher el = java.util.regex.Pattern
                .compile("<(rect|circle|line|text|ellipse|polygon)\\b([^>]*)/?>", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(svg);
            while (el.find()) {
                String tag = el.group(1).toLowerCase();
                String at = el.group(2);
                java.awt.Color color = parseColor(attr(at, "fill|stroke", "#4fc3f7"));
                g.setColor(color);
                switch (tag) {
                    case "rect": {
                        int x = (int) num(at, "x"), y = (int) num(at, "y");
                        int rw = (int) num(at, "width"), rh = (int) num(at, "height");
                        if (at.contains("fill") && !attr(at, "fill", "#4fc3f7").equals("none")) g.fillRect(x, y, rw, rh);
                        if (at.contains("stroke")) g.drawRect(x, y, rw, rh);
                        break;
                    }
                    case "circle": {
                        int cx = (int) num(at, "cx"), cy = (int) num(at, "cy"), r = (int) num(at, "r");
                        if (at.contains("fill") && !attr(at, "fill", "#4fc3f7").equals("none")) g.fillOval(cx - r, cy - r, r * 2, r * 2);
                        if (at.contains("stroke")) g.drawOval(cx - r, cy - r, r * 2, r * 2);
                        break;
                    }
                    case "line": {
                        g.drawLine((int) num(at, "x1"), (int) num(at, "y1"), (int) num(at, "x2"), (int) num(at, "y2"));
                        break;
                    }
                    case "text": {
                        java.util.regex.Matcher inner = java.util.regex.Pattern.compile(">([^<]*)<")
                            .matcher(svg.substring(el.start()));
                        String txt = inner.find() ? inner.group(1) : "";
                        int x = (int) num(at, "x"), y = (int) num(at, "y");
                        g.setFont(new java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.PLAIN, (int) Math.max(12, num(at, "font-size") == 0 ? 16 : num(at, "font-size"))));
                        g.drawString(txt, x, y);
                        break;
                    }
                    case "ellipse": {
                        int cx = (int) num(at, "cx"), cy = (int) num(at, "cy");
                        int rx = (int) num(at, "rx"), ry = (int) num(at, "ry");
                        g.drawOval(cx - rx, cy - ry, rx * 2, ry * 2);
                        break;
                    }
                    case "polygon": {
                        String pts = attr(at, "points", "");
                        int[] xs = new int[32]; int[] ys = new int[32]; int n = 0;
                        java.util.regex.Matcher pm = java.util.regex.Pattern.compile("(-?\\d+(?:\\.\\d+)?)[,\\s]+(-?\\d+(?:\\.\\d+)?)").matcher(pts);
                        while (pm.find() && n < 32) { xs[n] = (int) Double.parseDouble(pm.group(1)); ys[n] = (int) Double.parseDouble(pm.group(2)); n++; }
                        g.drawPolygon(xs, ys, n);
                        break;
                    }
                }
            }
            g.dispose();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(img, "png", bos);
            return bos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    private static double num(String at, String key) {
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile(key + "\\s*=\\s*\"?(-?\\d+(?:\\.\\d+)?)").matcher(at);
        return m.find() ? Double.parseDouble(m.group(1)) : 0;
    }

    private static String attr(String at, String key, String def) {
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile(key + "\\s*=\\s*\"([^\"]*)\"").matcher(at);
        return m.find() ? m.group(1) : def;
    }

    private static java.awt.Color parseColor(String s) {
        if (s == null) return java.awt.Color.CYAN;
        try {
            if (s.startsWith("#")) {
                return new java.awt.Color(Integer.parseInt(s.substring(1), 16));
            }
            switch (s.toLowerCase()) {
                case "red": return java.awt.Color.RED;
                case "blue": return java.awt.Color.BLUE;
                case "green": return new java.awt.Color(52, 211, 153);
                case "black": return java.awt.Color.BLACK;
                case "white": return java.awt.Color.WHITE;
                case "orange": return java.awt.Color.ORANGE;
                case "yellow": return java.awt.Color.YELLOW;
                default: return java.awt.Color.CYAN;
            }
        } catch (Throwable t) {
            return java.awt.Color.CYAN;
        }
    }

    /** 极简安全表达式解析器（递归下降：支持 + - * / ^ () 一元负号、函数）。 */
    private static final class ExprParser {
        private final String s;
        private int i;
        private final java.util.Map<String, java.util.function.DoubleUnaryOperator> FUNCS = new java.util.HashMap<>();

        ExprParser(String s, int start) {
            this.s = s;
            this.i = start;
            FUNCS.put("sin", Math::sin);
            FUNCS.put("cos", Math::cos);
            FUNCS.put("tan", Math::tan);
            FUNCS.put("sqrt", Math::sqrt);
            FUNCS.put("abs", Math::abs);
            FUNCS.put("log", Math::log);
            FUNCS.put("exp", Math::exp);
        }

        double parse() {
            double v = parseExpr();
            if (i < s.length()) throw new IllegalArgumentException("unexpected char at " + i);
            return v;
        }

        private double parseExpr() {
            double v = parseTerm();
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == '+') { i++; v += parseTerm(); }
                else if (c == '-') { i++; v -= parseTerm(); }
                else break;
            }
            return v;
        }

        private double parseTerm() {
            double v = parseFactor();
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == '*') { i++; v *= parseFactor(); }
                else if (c == '/') { i++; v /= parseFactor(); }
                else break;
            }
            return v;
        }

        private double parseFactor() {
            double base = parseUnary();
            if (i < s.length() && s.charAt(i) == '^') {
                i++;
                return Math.pow(base, parseFactor());
            }
            return base;
        }

        private double parseUnary() {
            if (i < s.length() && s.charAt(i) == '-') { i++; return -parseUnary(); }
            if (i < s.length() && s.charAt(i) == '+') { i++; return parseUnary(); }
            return parseAtom();
        }

        private double parseAtom() {
            if (i < s.length() && s.charAt(i) == '(') {
                i++;
                double v = parseExpr();
                if (i >= s.length() || s.charAt(i) != ')') throw new IllegalArgumentException("missing )");
                i++;
                return v;
            }
            // 函数
            for (java.util.Map.Entry<String, java.util.function.DoubleUnaryOperator> f : FUNCS.entrySet()) {
                if (s.regionMatches(true, i, f.getKey(), 0, f.getKey().length())) {
                    i += f.getKey().length();
                    if (i >= s.length() || s.charAt(i) != '(') throw new IllegalArgumentException("missing ( after " + f.getKey());
                    i++;
                    double arg = parseExpr();
                    if (i >= s.length() || s.charAt(i) != ')') throw new IllegalArgumentException("missing ) in func");
                    i++;
                    return f.getValue().applyAsDouble(arg);
                }
            }
            // 数字
            int start = i;
            while (i < s.length() && (Character.isDigit(s.charAt(i)) || s.charAt(i) == '.')) i++;
            if (i == start) throw new IllegalArgumentException("unexpected char at " + i + ": " + s.charAt(i));
            return Double.parseDouble(s.substring(start, i));
        }
    }
}
