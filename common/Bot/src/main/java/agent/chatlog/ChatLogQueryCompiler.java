package agent.chatlog;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * 聊天记录高级筛选编译器。
 *
 * <p>把用户友好的查询语法编译成单个 {@link Pattern}，匹配目标为「玩家名: 消息」：</p>
 * <ul>
 *   <li><b>正则</b>（默认）：{@code 交易|出售}、{@code /交易|出售/i}（标志位 i/s/m）</li>
 *   <li><b>通配符</b>：{@code 通配:*交易*}、{@code glob:?钻石*}（* 任意串，? 单字符）</li>
 *   <li><b>运算式</b>：{@code 交易 && 钻石}（同时）、{@code 交易 || 出售}（任一）、
 *       {@code 交易 && !bot}（排除）；亦可用前缀 {@code 表达式:} / {@code expr:} 强制。</li>
 *   <li>变量（各模式通用）：{@code {玩家}{数字}{时间}{任意}}</li>
 *   <li>大小写：在任意模式前加 {@code i:}（如 {@code i:通配:*diamond*}）</li>
 * </ul>
 *
 * <p>运算式中每项默认按通配符解释，{@code re:} 前缀可显式写正则项。</p>
 */
public final class ChatLogQueryCompiler {

    /** 允许的最大输入长度（防灾难性回溯/超长模式）。 */
    public static final int MAX_LENGTH = 200;

    private ChatLogQueryCompiler() { }

    public static Pattern compile(String raw) throws PatternSyntaxException {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty()) throw new PatternSyntaxException("表达式为空", text, 0);
        if (text.length() > MAX_LENGTH) throw new PatternSyntaxException("表达式过长（上限 " + MAX_LENGTH + " 字符）", text, 0);

        int flags = 0;
        // 大小写前缀 i:
        if (text.length() > 2 && (text.startsWith("i:") || text.startsWith("I:"))) {
            flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
            text = text.substring(2).trim();
        }

        // /regex/flags 包裹
        if (text.length() > 2 && text.startsWith("/")) {
            int close = text.lastIndexOf('/');
            if (close > 0) {
                String inner = text.substring(1, close);
                String flagText = text.substring(close + 1).trim();
                for (char c : flagText.toCharArray()) {
                    switch (c) {
                        case 'i': flags |= Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE; break;
                        case 's': flags |= Pattern.DOTALL; break;
                        case 'm': flags |= Pattern.MULTILINE; break;
                        default: break;
                    }
                }
                return Pattern.compile(expandVariables(inner), flags);
            }
        }

        // 通配符前缀
        String body = text;
        boolean globMode = false;
        for (String prefix : new String[]{"通配:", "glob:", "GLOB:", "g:"}) {
            if (body.startsWith(prefix)) {
                globMode = true;
                body = body.substring(prefix.length()).trim();
                break;
            }
        }
        if (globMode) {
            if (body.isEmpty()) throw new PatternSyntaxException("通配符表达式为空", text, 0);
            return Pattern.compile(globToRegexFragment(body), flags);
        }

        // 运算式前缀或自动检测（要求带空格的 && / ||，避免误伤正则）
        boolean exprMode = false;
        for (String prefix : new String[]{"表达式:", "expr:", "e:"}) {
            if (body.startsWith(prefix)) {
                exprMode = true;
                body = body.substring(prefix.length()).trim();
                break;
            }
        }
        if (!exprMode && (body.contains(" && ") || body.contains(" || "))) exprMode = true;
        if (exprMode) {
            if (body.isEmpty()) throw new PatternSyntaxException("运算式为空", text, 0);
            return Pattern.compile(compileExpression(body), Pattern.DOTALL | flags);
        }

        // 默认：正则
        return Pattern.compile(expandVariables(body), flags);
    }

    // ==================== 运算式 ====================

    /**
     * 编译 AND/OR/NOT 运算式为锚定正则：
     * {@code \A(?:(?=[\s\S]*?A)(?![\s\S]*?B)...|...)[\s\S]*}。
     * 每个 OR 组是一串零宽断言；find() 在 pos0 一次性判定。
     */
    static String compileExpression(String expression) throws PatternSyntaxException {
        List<String> orGroups = splitTop(expandVariables(expression), "||");
        StringBuilder out = new StringBuilder("\\A(?:");
        boolean firstGroup = true;
        for (String group : orGroups) {
            String g = group.trim();
            if (g.isEmpty()) continue;
            List<String> andItems = splitTop(g, "&&");
            StringBuilder assertions = new StringBuilder();
            boolean hasItem = false;
            for (String item : andItems) {
                String it = item.trim();
                if (it.isEmpty()) continue;
                boolean negated = it.startsWith("!");
                if (negated) it = it.substring(1).trim();
                if (it.isEmpty()) throw new PatternSyntaxException("! 后缺少内容", expression, 0);
                String fragment;
                if (it.startsWith("re:")) {
                    fragment = expandVariables(it.substring(3).trim());
                    if (fragment.isEmpty()) throw new PatternSyntaxException("re: 后缺少正则", expression, 0);
                } else {
                    fragment = globToRegexFragment(it); // 运算式项默认按通配符解释
                }
                // 校验片段合法性：交给 Pattern 编译时统一报错
                assertions.append(negated ? "(?![\\s\\S]*?(?:" : "(?=[\\s\\S]*?(?:").append(fragment).append("))");
                hasItem = true;
            }
            if (!hasItem) continue;
            if (!firstGroup) out.append('|');
            out.append(assertions);
            firstGroup = false;
        }
        if (firstGroup) throw new PatternSyntaxException("运算式没有有效项", expression, 0);
        out.append(")[\\s\\S]*");
        return out.toString();
    }

    /** 按分隔符拆分（顶层；运算式语法不支持括号嵌套，保持简单）。 */
    static List<String> splitTop(String text, String sep) {
        List<String> parts = new ArrayList<>();
        int from = 0;
        int idx;
        while ((idx = text.indexOf(sep, from)) >= 0) {
            parts.add(text.substring(from, idx));
            from = idx + sep.length();
        }
        parts.add(text.substring(from));
        return parts;
    }

    // ==================== 通配符 ====================

    /** 通配符 → 正则片段：* → .*，? → .，其余正则元字符转义；变量片段保留原样。 */
    static String globToRegexFragment(String glob) {
        // 变量先替换为占位符，转义后再还原，避免变量产物被转义
        StringBuilder withTokens = new StringBuilder();
        String work = glob;
        List<String> tokens = new ArrayList<>();
        String[][] vars = {
            {"{玩家}", "[A-Za-z0-9_]{1,16}"}, {"{player}", "[A-Za-z0-9_]{1,16}"},
            {"{数字}", "\\d+"}, {"{number}", "\\d+"},
            {"{时间}", "\\d{1,2}:\\d{2}(?::\\d{2})?"}, {"{time}", "\\d{1,2}:\\d{2}(?::\\d{2})?"},
            {"{任意}", "[\\s\\S]*"}, {"{any}", "[\\s\\S]*"}
        };
        for (String[] pair : vars) {
            int at;
            while ((at = work.indexOf(pair[0])) >= 0) {
                withTokens.append(work, 0, at).append('\u0001').append(tokens.size()).append('\u0002');
                tokens.add(pair[1]);
                work = work.substring(at + pair[0].length());
            }
        }
        withTokens.append(work);
        String escaped = escapeGlob(withTokens.toString());
        for (int i = 0; i < tokens.size(); i++) {
            escaped = escaped.replace("\u0001" + i + "\u0002", tokens.get(i));
        }
        return escaped;
    }

    private static String escapeGlob(String glob) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '\u0001') {
                // 占位符原样保留
                int end = glob.indexOf('\u0002', i);
                if (end < 0) { sb.append(c); continue; }
                sb.append(glob, i, end + 1);
                i = end;
                continue;
            }
            switch (c) {
                case '*': sb.append("[\\s\\S]*"); break;
                case '?': sb.append('.'); break;
                case '\\': case '.': case '^': case '$': case '|': case '(': case ')':
                case '[': case ']': case '{': case '}': case '+':
                    sb.append('\\').append(c); break;
                default: sb.append(c); break;
            }
        }
        return sb.toString();
    }

    // ==================== 变量 ====================

    /** 变量展开（正则模式用）：中文/英文两种写法。 */
    public static String expandVariables(String expr) {
        String out = expr;
        out = out.replace("{玩家}", "[A-Za-z0-9_]{1,16}").replace("{player}", "[A-Za-z0-9_]{1,16}");
        out = out.replace("{数字}", "\\d+").replace("{number}", "\\d+");
        out = out.replace("{时间}", "\\d{1,2}:\\d{2}(?::\\d{2})?").replace("{time}", "\\d{1,2}:\\d{2}(?::\\d{2})?");
        out = out.replace("{任意}", "[\\s\\S]*").replace("{any}", "[\\s\\S]*");
        return out;
    }
}
