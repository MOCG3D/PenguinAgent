package agent.state;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 极简 YAML 读写（受限子集：缩进嵌套 map / 标量 / {@code - item} 列表 / 空容器 {} []）。
 *
 * 供 permission-groups.yml / timed-tasks.yml / 群配置等 common 层配置文件共用，
 * 不依赖任何平台（Bukkit snakeyaml 在 common 层拿不到）。
 */
public final class SimpleYaml {
    private static final Pattern INT = Pattern.compile("-?\\d+");

    private SimpleYaml() { }

    public static Map<String, Object> read(File file) throws IOException {
        if (file.length() > 2L * 1024 * 1024) throw new IllegalArgumentException("YAML 超过 2 MiB");
        return parse(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
    }

    /** The small subset written by this class: block mappings, sequences and inline scalar lists. */
    public static Map<String, Object> parse(String text) {
        String cleaned = text.startsWith("\uFEFF") ? text.substring(1) : text;
        String[] rawLines = cleaned.split("\n", -1);
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < rawLines.length; i++) {
            String content = stripComment(rawLines[i]).replaceAll("\\r$", "");
            String trimmed = content.trim();
            if (trimmed.isEmpty() || trimmed.equals("---") || trimmed.equals("...")) continue;
            int indent = 0;
            while (indent < content.length() && content.charAt(indent) == ' ') indent++;
            if (indent < content.length() && content.charAt(indent) == '\t') {
                throw new IllegalArgumentException("第 " + (i + 1) + " 行缩进请用空格");
            }
            rows.add(new Row(indent, content.substring(indent), i + 1));
        }
        Cursor cur = new Cursor();
        if (rows.isEmpty()) return new LinkedHashMap<>();
        Object result = readBlock(rows, cur, rows.get(0).indent, 0);
        int at = cur.pos;
        if (cur.pos != rows.size() || !(result instanceof Map)) {
            int line = at < rows.size() ? rows.get(at).line : 1;
            throw new IllegalArgumentException("第 " + line + " 行的 YAML 结构不受支持");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) result;
        return out;
    }

    private static final class Row {
        final int indent;
        final String value;
        final int line;

        Row(int indent, String value, int line) {
            this.indent = indent;
            this.value = value;
            this.line = line;
        }
    }

    private static final class Cursor {
        int pos;
    }

    private static boolean isItem(String s) {
        return s.equals("-") || s.startsWith("- ");
    }

    private static void entry(List<Row> rows, Cursor cur, Row row, Map<String, Object> into, int depth) {
        int colon = delimiter(row.value, ':');
        if (colon <= 0) throw new IllegalArgumentException("第 " + row.line + " 行不是键值项");
        Object keyObj = parseScalar(row.value.substring(0, colon).trim());
        String key = String.valueOf(keyObj);
        if (into.containsKey(key)) throw new IllegalArgumentException("第 " + row.line + " 行存在重复键 " + key);
        String rest = row.value.substring(colon + 1).trim();
        Row next = cur.pos < rows.size() ? rows.get(cur.pos) : null;
        if (!rest.isEmpty()) {
            into.put(key, parseScalar(rest));
        } else if (next != null && (next.indent > row.indent || (next.indent == row.indent && isItem(next.value)))) {
            into.put(key, readBlock(rows, cur, next.indent, depth + 1));
        } else {
            into.put(key, null);
        }
    }

    private static Object readBlock(List<Row> rows, Cursor cur, int indent, int depth) {
        if (depth > 32) throw new IllegalArgumentException("YAML 嵌套超过 32 层");
        if (isItem(rows.get(cur.pos).value)) {
            List<Object> list = new ArrayList<>();
            while (cur.pos < rows.size() && rows.get(cur.pos).indent == indent
                    && isItem(rows.get(cur.pos).value)) {
                Row row = rows.get(cur.pos++);
                String item = row.value.substring(1).replaceFirst("^\\s+", "");
                if (item.isEmpty()) {
                    Row next = cur.pos < rows.size() ? rows.get(cur.pos) : null;
                    if (next != null && next.indent > indent) list.add(readBlock(rows, cur, next.indent, depth + 1));
                    else list.add(null);
                } else if (delimiter(item, ':') > 0) {
                    Map<String, Object> map = new LinkedHashMap<>();
                    int keyIndent = indent + firstNonDashIndex(row.value);
                    entry(rows, cur, new Row(keyIndent, item, row.line), map, depth);
                    while (cur.pos < rows.size() && rows.get(cur.pos).indent == keyIndent
                            && !isItem(rows.get(cur.pos).value)) {
                        entry(rows, cur, rows.get(cur.pos++), map, depth);
                    }
                    list.add(map);
                } else {
                    list.add(parseScalar(item));
                }
            }
            return list;
        }
        Map<String, Object> map = new LinkedHashMap<>();
        while (cur.pos < rows.size() && rows.get(cur.pos).indent == indent
                && !isItem(rows.get(cur.pos).value)) {
            entry(rows, cur, rows.get(cur.pos++), map, depth);
        }
        return map;
    }

    private static String pad(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append("  ");
        return sb.toString();
    }

    private static int firstNonDashIndex(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c != '-' && !Character.isWhitespace(c)) return i;
        }
        return value.length();
    }

    private static String stripComment(String text) {
        int at = delimiter(text, '#');
        return at < 0 ? text : text.substring(0, at);
    }

    private static int delimiter(String text, char wanted) {
        Character quote = null;
        boolean ignoreNext = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (ignoreNext) {
                ignoreNext = false;
                continue;
            }
            if (quote != null) {
                if (quote == '"' && c == '\\') ignoreNext = true;
                else if (c == quote) quote = null;
            } else if ((c == '\'' || c == '"')
                    && (i == 0 || Character.isWhitespace(text.charAt(i - 1)) || " [,:\"'".indexOf(text.charAt(i - 1)) >= 0 && false || text.charAt(i - 1) == ':' || text.charAt(i - 1) == ',')) {
                quote = c;
            } else if (c == wanted && delimiterMatches(text, i, wanted)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean delimiterMatches(String text, int i, char wanted) {
        switch (wanted) {
            case '#':
                return i == 0 || Character.isWhitespace(text.charAt(i - 1));
            case ':':
                return i == text.length() - 1 || Character.isWhitespace(text.charAt(i + 1));
            default:
                return true;
        }
    }

    private static List<Object> inlineScalars(String text) {
        String rest = text.trim();
        List<Object> values = new ArrayList<>();
        while (!rest.isEmpty()) {
            int at = delimiter(rest, ',');
            if (at < 0) {
                values.add(parseScalar(rest));
                break;
            }
            values.add(parseScalar(rest.substring(0, at).trim()));
            rest = rest.substring(at + 1).replaceFirst("^\\s+", "");
        }
        return values;
    }

    public static void write(File file, Map<String, Object> values) throws IOException {
        write(file, values, null);
    }

    public static void write(File file, Map<String, Object> values, List<String> header) throws IOException {
        StringBuilder sb = new StringBuilder();
        if (header != null) for (String h : header) sb.append("# ").append(h).append('\n');
        writeMap(sb, values, 0);
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        Files.write(file.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    @SuppressWarnings("unchecked")
    private static void writeMap(StringBuilder sb, Map<String, Object> map, int indent) {
        String pad = pad(indent);
        for (Map.Entry<String, Object> e : map.entrySet()) {
            Object v = e.getValue();
            if (v instanceof Map) {
                Map<String, Object> m = (Map<String, Object>) v;
                if (m.isEmpty()) sb.append(pad).append(e.getKey()).append(": {}\n");
                else {
                    sb.append(pad).append(e.getKey()).append(":\n");
                    writeMap(sb, m, indent + 1);
                }
            } else if (v instanceof List) {
                List<Object> list = (List<Object>) v;
                if (list.isEmpty()) sb.append(pad).append(e.getKey()).append(": []\n");
                else {
                    sb.append(pad).append(e.getKey()).append(":\n");
                    for (Object item : list) {
                        if (item instanceof Map) {
                            Map<String, Object> m = (Map<String, Object>) item;
                            Map.Entry<String, Object> first = m.isEmpty() ? null : m.entrySet().iterator().next();
                            if (first == null) sb.append(pad).append("  - {}\n");
                            else {
                                sb.append(pad).append("  - ").append(first.getKey()).append(": ")
                                  .append(formatScalar(first.getValue())).append('\n');
                                for (Map.Entry<String, Object> ie : m.entrySet()) {
                                    if (ie.getKey().equals(first.getKey())) continue;
                                    writeEntry(sb, pad + "    ", ie.getKey(), ie.getValue());
                                }
                            }
                        } else {
                            sb.append(pad).append("  - ").append(formatScalar(item)).append('\n');
                        }
                    }
                }
            } else {
                writeEntry(sb, pad, e.getKey(), v);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void writeEntry(StringBuilder sb, String pad, String key, Object value) {
        if (value instanceof Map) {
            Map<String, Object> m = (Map<String, Object>) value;
            if (m.isEmpty()) sb.append(pad).append(key).append(": {}\n");
            else {
                sb.append(pad).append(key).append(":\n");
                writeMap(sb, m, pad.length() / 2 + 1);
            }
        } else if (value instanceof List) {
            List<Object> list = (List<Object>) value;
            if (list.isEmpty()) sb.append(pad).append(key).append(": []\n");
            else {
                sb.append(pad).append(key).append(":\n");
                for (Object it : list) sb.append(pad).append("  - ").append(formatScalar(it)).append('\n');
            }
        } else {
            sb.append(pad).append(key).append(": ").append(formatScalar(value)).append('\n');
        }
    }

    public static Object parseScalar(String s) {
        switch (s) {
            case "true": return Boolean.TRUE;
            case "false": return Boolean.FALSE;
            case "null":
            case "~": return null;
            case "{}": return new LinkedHashMap<String, Object>();
            case "[]": return new ArrayList<Object>();
            default: break;
        }
        if (INT.matcher(s).matches()) {
            try {
                long v = Long.parseLong(s);
                return (v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE) ? (Object) (int) v : (Object) v;
            } catch (NumberFormatException ignored) {
                return s;
            }
        }
        if (s.startsWith("[") && s.endsWith("]") && s.length() >= 2) {
            return inlineScalars(s.substring(1, s.length() - 1));
        }
        if (s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2) {
            try {
                Object parsed = com.alibaba.fastjson2.JSON.parse(s);
                return parsed instanceof String ? parsed : s.substring(1, s.length() - 1);
            } catch (Throwable t) {
                return s.substring(1, s.length() - 1);
            }
        }
        if (s.startsWith("'") && s.endsWith("'") && s.length() >= 2) {
            return s.substring(1, s.length() - 1).replace("''", "'");
        }
        return s;
    }

    public static String formatScalar(Object v) {
        if (v == null) return "null";
        if (v instanceof Boolean || v instanceof Number) return String.valueOf(v);
        if (v instanceof String) {
            String s = (String) v;
            if (s.isEmpty() || s.equals("true") || s.equals("false") || INT.matcher(s).matches()
                    || s.contains(":") || s.contains("#") || s.contains("\n")
                    || s.startsWith(" ") || s.endsWith(" ")) {
                return com.alibaba.fastjson2.JSON.toJSONString(s);
            }
            return s;
        }
        return "\"" + v.toString().replace("\"", "\\\"") + "\"";
    }
}
