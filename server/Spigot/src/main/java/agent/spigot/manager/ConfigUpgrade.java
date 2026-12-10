package agent.spigot.manager;

import java.io.File;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;

/**
 * 配置升级只做三件事：安全引用服务器名、补齐缺少的默认项、更新结构版本。
 * 已有值、未知项、废弃项和服主注释都保留；任何解析错误都在写盘前抛出。
 */
public final class ConfigUpgrade {
    public static final int VERSION = 19;

    private static final class Field {
        final String path;
        final String key;
        final int keyLine;
        final Node value;
        final int indent;

        Field(String path, String key, int keyLine, Node value, int indent) {
            this.path = path;
            this.key = key;
            this.keyLine = keyLine;
            this.value = value;
            this.indent = indent;
        }
    }

    private static final class Document {
        final Node root;
        final Map<String, Field> fields;
        final Map<String, MappingNode> mappings;

        Document(Node root, Map<String, Field> fields, Map<String, MappingNode> mappings) {
            this.root = root;
            this.fields = fields;
            this.mappings = mappings;
        }
    }

    private static final Map<String, List<String>> ALIASES = new LinkedHashMap<>();
    static {
        ALIASES.put("online-list.custom-lines", java.util.Arrays.asList(
            "online-list.display.custom-lines", "online-list.render.custom-lines"));
        ALIASES.put("online-list.columns", java.util.Collections.singletonList("online-list.render.columns"));
        ALIASES.put("online-list.address", java.util.Collections.singletonList("online-list.display.address"));
        ALIASES.put("online-list.footer-text", java.util.Collections.singletonList("online-list.render.footer-text"));
        ALIASES.put("update-check", java.util.Collections.singletonList("update"));
        ALIASES.put("serverName", java.util.Arrays.asList("server-name", "server.name"));
        ALIASES.put("webui-port", java.util.Arrays.asList("webui.port", "webui.port.port"));
        ALIASES.put("motd.server-ip", java.util.Collections.singletonList("motd.serverIP"));
        ALIASES.put("language", java.util.Arrays.asList("lang", "locale"));
        ALIASES.put("command-sender", java.util.Collections.singletonList("sender-mode"));
    }

    private ConfigUpgrade() { }

    private static Document document(String text) {
        Node root;
        try {
            root = new Yaml().compose(new StringReader(text));
        } catch (MarkedYAMLException error) {
            org.yaml.snakeyaml.error.Mark mark = error.getProblemMark();
            int line = mark != null ? mark.getLine() + 1 : 1;
            int column = mark != null ? mark.getColumn() + 1 : 1;
            throw new IllegalArgumentException("YAML 语法错误（第 " + line + " 行，第 " + column
                + " 列）；请检查缩进、引号和括号");
        }
        if (root == null) throw new IllegalArgumentException("配置文件为空");
        Map<String, Field> fields = new LinkedHashMap<>();
        Map<String, MappingNode> mappings = new LinkedHashMap<>();
        int[] visits = {0};
        Set<Node> ancestors = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        require(root instanceof MappingNode, "配置文件顶层必须是键值映射，不能是列表或纯文本");
        visit(root, "", 0, fields, mappings, visits, ancestors);
        return new Document(root, fields, mappings);
    }

    private static void visit(Node node, String prefix, int depth, Map<String, Field> fields,
                              Map<String, MappingNode> mappings, int[] visits, Set<Node> ancestors) {
        visits[0]++;
        require(visits[0] < 10000 && depth < 64 && ancestors.add(node),
            "配置包含循环别名或嵌套过深：" + prefix);
        if (node instanceof MappingNode) {
            MappingNode mapping = (MappingNode) node;
            mappings.put(prefix, mapping);
            Set<String> keys = new HashSet<>();
            for (NodeTuple pair : mapping.getValue()) {
                if (!(pair.getKeyNode() instanceof ScalarNode)) continue;
                ScalarNode scalar = (ScalarNode) pair.getKeyNode();
                String key = scalar.getValue();
                require(keys.add(key), "配置重复键 " + key + "（第 " + (scalar.getStartMark().getLine() + 1)
                    + " 行），请合并后再重载");
                String path = prefix.isEmpty() ? key : prefix + "." + key;
                int line = scalar.getStartMark().getLine();
                fields.put(path, new Field(path, key, line, pair.getValueNode(),
                    Math.max(scalar.getStartMark().getColumn(), 0)));
                visit(pair.getValueNode(), path, depth + 1, fields, mappings, visits, ancestors);
            }
        } else if (node instanceof SequenceNode) {
            SequenceNode sequence = (SequenceNode) node;
            List<Node> children = sequence.getValue();
            for (int index = 0; index < children.size(); index++) {
                visit(children.get(index), prefix + "[" + index + "]", depth + 1,
                    fields, mappings, visits, ancestors);
            }
        }
        ancestors.remove(node);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }

    /** YAML treats an unquoted leading & as an anchor, not a Minecraft colour code. */
    private static String quoteServerName(String text) {
        String[] rows = text.split("\n", -1);
        // Only the real root key is eligible. Never rewrite prompt bodies or multiline YAML scalars.
        Pattern pattern = Pattern.compile("^(serverName[ \\t]*:[ \\t]*)(.*?)([ \\t]+#.*)?$");
        for (int i = 0; i < rows.length; i++) {
            Matcher matcher = pattern.matcher(rows[i]);
            if (!matcher.matches()) continue;
            String value = matcher.group(2).trim();
            if (!value.startsWith("&") || value.length() < 2
                || "0123456789abcdefklmnorx#".indexOf(Character.toLowerCase(value.charAt(1))) < 0) continue;
            rows[i] = matcher.group(1) + "'" + value.replace("'", "''") + "'"
                + (matcher.group(3) != null ? matcher.group(3) : "");
        }
        return String.join("\n", rows);
    }

    private static int indentAt(String line) {
        int count = 0;
        while (count < line.length() && line.charAt(count) == ' ') count++;
        return count;
    }

    /**
     * All line-oriented parsing below assumes LF. Windows-authored config files are CRLF, and a
     * trailing \r makes whole-line anchors such as `^key: value$` miss, which silently produced a
     * duplicate `config-version`. Normalise on the way in and restore the author's endings on the way out.
     */
    private static String[] splitEol(String text) {
        String eol = text.contains("\r\n") ? "\r\n" : "\n";
        return new String[]{text.replace("\r\n", "\n").replace('\r', '\n'), eol};
    }

    private static String withEol(String text, String eol) {
        return "\n".equals(eol) ? text : text.replace("\n", eol);
    }

    /** Return the source key plus its adjacent documentation comments and complete value block. */
    private static List<String> sourceBlock(List<String> lines, Field field) {
        int keyLine = Math.min(Math.max(field.keyLine, 0), lines.size() - 1);
        int keyIndent = indentAt(lines.get(keyLine));
        int start = keyLine;
        int cursor = keyLine - 1;
        while (cursor >= 0 && lines.get(cursor).trim().startsWith("#")
            && indentAt(lines.get(cursor)) == keyIndent) {
            start = cursor;
            cursor--;
        }
        int end = keyLine + 1;
        while (end < lines.size()) {
            String row = lines.get(end);
            if (!row.trim().isEmpty() && !row.trim().startsWith("#")) {
                int rowIndent = indentAt(row);
                if (rowIndent < keyIndent || (rowIndent == keyIndent && !row.trim().startsWith("- "))) break;
            }
            end++;
        }
        while (end > keyLine + 1 && (lines.get(end - 1).trim().isEmpty()
            || (lines.get(end - 1).trim().startsWith("#") && indentAt(lines.get(end - 1)) <= keyIndent))) end--;
        return new ArrayList<>(lines.subList(start, end));
    }

    private static String insertChild(String text, List<String> defaultLines, String parentPath,
                                      Field child, Document current) {
        MappingNode parent = current.mappings.get(parentPath);
        if (parent == null) return text;
        List<String> rows = new ArrayList<>(java.util.Arrays.asList(text.split("\n", -1)));
        Field existingParentField = current.fields.get(parentPath);
        if (existingParentField != null && existingParentField.keyLine < rows.size()) {
            String valuePart = rows.get(existingParentField.keyLine);
            int colon = valuePart.indexOf(':');
            String after = colon >= 0 ? valuePart.substring(colon + 1).trim() : "";
            if (after.startsWith("{")) {
                // 内联映射：合并后整体重写（patch 语义保证只动该段值）
                org.bukkit.configuration.file.YamlConfiguration present =
                    new org.bukkit.configuration.file.YamlConfiguration();
                try { present.loadFromString(text); } catch (Exception ignored) { }
                org.bukkit.configuration.file.YamlConfiguration base =
                    new org.bukkit.configuration.file.YamlConfiguration();
                try { base.loadFromString(String.join("\n", defaultLines)); } catch (Exception ignored) { }
                Map<String, Object> merged = new LinkedHashMap<>(
                    flatten(present.getConfigurationSection(parentPath)));
                Object childValue = base.get(child.path);
                merged.put(child.key, childValue instanceof org.bukkit.configuration.ConfigurationSection
                    ? flatten((org.bukkit.configuration.ConfigurationSection) childValue) : childValue);
                Map<String, Object> changes = new LinkedHashMap<>();
                changes.put(parentPath, merged);
                return patch(text, changes);
            }
        }
        int parentIndent = parentPath.isEmpty() ? -1
            : current.fields.get(parentPath) != null ? current.fields.get(parentPath).indent : 0;
        int parentLine = parentPath.isEmpty() ? -1
            : current.fields.get(parentPath) != null ? current.fields.get(parentPath).keyLine : -1;
        int targetIndent = parentPath.isEmpty() ? 0 : (parentIndent < 0 ? 0 : parentIndent + 2);
        int at = parentPath.isEmpty() ? rows.size() : parentLine + 1;
        while (at < rows.size()) {
            String row = rows.get(at);
            if (!row.trim().isEmpty()) {
                int rowIndent = indentAt(row);
                if (row.trim().startsWith("#")) {
                    if (rowIndent <= parentIndent) break;
                } else if (rowIndent <= parentIndent) break;
            }
            at++;
        }
        Field sourceField = child;
        List<String> sourceLines = defaultLines;
        List<String> aliasList = ALIASES.get(child.path);
        if (aliasList != null) {
            for (String alias : aliasList) {
                Field legacy = current.fields.get(alias);
                if (legacy != null) {
                    sourceField = legacy;
                    sourceLines = rows;
                    break;
                }
            }
        }
        List<String> block = new ArrayList<>(sourceBlock(sourceLines, sourceField));
        if (sourceField != child) {
            int keyIndex = -1;
            for (int i = 0; i < block.size(); i++) {
                String row = block.get(i);
                if (!row.trim().startsWith("#") && !row.trim().isEmpty()) { keyIndex = i; break; }
            }
            if (keyIndex >= 0) {
                String row = block.get(keyIndex);
                int colon = row.indexOf(':');
                block.set(keyIndex, leadingSpaces(row) + child.key + (colon >= 0 ? row.substring(colon) : ":"));
            }
        }
        int shift = targetIndent - sourceField.indent;
        List<String> moved = new ArrayList<>();
        for (String row : block) {
            if (row.trim().isEmpty()) moved.add(row);
            else moved.add(" ".repeat(Math.max(indentAt(row) + shift, 0)) + row.substring(indentAt(row)));
        }
        if (at > 0 && at - 1 < rows.size() && !rows.get(at - 1).trim().isEmpty()
            && !moved.isEmpty() && moved.get(0).trim().startsWith("#")) {
            moved.add(0, "");
        }
        rows.addAll(at, moved);
        return String.join("\n", rows);
    }

    private static String leadingSpaces(String row) {
        int count = 0;
        while (count < row.length() && row.charAt(count) == ' ') count++;
        return row.substring(0, count);
    }

    private static Map<String, Object> flatten(org.bukkit.configuration.ConfigurationSection section) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (section == null) return out;
        for (Map.Entry<String, Object> entry : section.getValues(false).entrySet()) {
            Object value = entry.getValue();
            if (value instanceof org.bukkit.configuration.ConfigurationSection) {
                out.put(entry.getKey(), flatten((org.bukkit.configuration.ConfigurationSection) value));
            } else {
                out.put(entry.getKey(), value);
            }
        }
        return out;
    }

    private static String mergeMissing(String raw, String defaults) {
        String text = raw;
        Document defaultDoc = document(defaults);
        List<String> defaultLines = java.util.Arrays.asList(defaults.split("\n", -1));
        // Recompose after each insertion so source positions remain correct. The default tree is small.
        for (int pass = 0; pass < 512; pass++) {
            Document current = document(text);
            String[] missing = findMissing("", defaultDoc.root, current.root, defaultDoc);
            if (missing == null) return text;
            text = insertChild(text, defaultLines, missing[0], defaultDoc.fields.get(missing[1]), current);
        }
        throw new IllegalStateException("补齐配置默认项超过安全上限");
    }

    /** {parentPath, fieldPath} 或 null。 */
    private static String[] findMissing(String parentPath, Node defaultParent, Node currentParent,
                                        Document defaultDoc) {
        if (!(defaultParent instanceof MappingNode) || !(currentParent instanceof MappingNode)) return null;
        MappingNode defaultMapping = (MappingNode) defaultParent;
        MappingNode currentMapping = (MappingNode) currentParent;
        for (NodeTuple pair : defaultMapping.getValue()) {
            if (!(pair.getKeyNode() instanceof ScalarNode)) continue;
            String key = ((ScalarNode) pair.getKeyNode()).getValue();
            String path = parentPath.isEmpty() ? key : parentPath + "." + key;
            Node existing = null;
            for (NodeTuple candidate : currentMapping.getValue()) {
                if (candidate.getKeyNode() instanceof ScalarNode
                    && key.equals(((ScalarNode) candidate.getKeyNode()).getValue())) {
                    existing = candidate.getValueNode();
                    break;
                }
            }
            Field sourceField = defaultDoc.fields.get(path);
            if (sourceField == null) continue;
            if (existing == null) return new String[]{parentPath, path};
            if (pair.getValueNode() instanceof MappingNode && existing instanceof MappingNode) {
                String[] nested = findMissing(path, pair.getValueNode(), existing, defaultDoc);
                if (nested != null) return nested;
            }
            // Explicit scalar/list/section values belong to the administrator. Never replace them.
        }
        return null;
    }

    private static String attachDefaultComments(String raw, String defaults) {
        Document defaultDoc = document(defaults);
        String text = raw;
        List<Field> candidates = new ArrayList<>(defaultDoc.fields.values());
        candidates.removeIf(field -> field.path.isEmpty() || field.path.contains("["));
        candidates.sort((a, b) -> Integer.compare(b.keyLine, a.keyLine));
        for (Field field : candidates) {
            List<String> lines = new ArrayList<>(java.util.Arrays.asList(text.split("\n", -1)));
            Document current;
            try { current = document(text); } catch (Throwable ignored) { continue; }
            Field existing = current.fields.get(field.path);
            if (existing == null) continue;
            List<String> defaultBlock = sourceBlock(
                java.util.Arrays.asList(defaults.split("\n", -1)), field);
            int keyIndent = field.indent;
            List<String> comments = new ArrayList<>();
            for (String row : defaultBlock) {
                if (row.trim().startsWith("#")) comments.add(row);
                else break;
            }
            if (comments.isEmpty()) continue;
            int cursor = existing.keyLine - 1;
            while (cursor >= 0 && lines.get(cursor).trim().isEmpty()) cursor--;
            if (cursor >= 0 && lines.get(cursor).trim().startsWith("#")) continue;
            List<String> moved = new ArrayList<>();
            for (String row : comments) moved.add(" ".repeat(keyIndent) + row.trim());
            lines.addAll(Math.min(existing.keyLine, lines.size()), moved);
            text = String.join("\n", lines);
        }
        return text;
    }

    private static String setVersion(String text) {
        List<String> rows = new ArrayList<>(java.util.Arrays.asList(text.split("\n", -1)));
        int line = -1;
        Pattern keyPattern = Pattern.compile("^\\s*['\"]?config-version['\"]?\\s*:.*$");
        for (int i = 0; i < rows.size(); i++) {
            if (keyPattern.matcher(rows.get(i)).matches()) { line = i; break; }
        }
        if (line < 0) return "config-version: " + VERSION + "\n" + text;
        String old = rows.get(line);
        Matcher matcher = Pattern.compile("^(\\s*['\"]?config-version['\"]?\\s*:\\s*)([^#]*?)(\\s+#.*)?$")
            .matcher(old);
        rows.set(line, !matcher.matches() ? "config-version: " + VERSION
            : matcher.group(1) + VERSION + (matcher.group(3) != null ? matcher.group(3) : ""));
        return String.join("\n", rows);
    }

    public static String transform(String raw, String defaults) {
        String[] rawSplit = splitEol(raw);
        String[] defaultsSplit = splitEol(defaults);
        return withEol(transformLf(rawSplit[0], defaultsSplit[0]), rawSplit[1]);
    }

    private static String transformLf(String raw, String defaults) {
        // Protect only Minecraft colour prefixes. All other syntax errors fail closed before any write.
        String safeRaw = quoteServerName(raw);
        Document current = document(safeRaw);
        Field versionField = current.fields.get("config-version");
        int version = versionField != null && versionField.value instanceof ScalarNode
            ? parseIntSafe(((ScalarNode) versionField.value).getValue()) : 0;
        if (version > VERSION) return raw;
        String merged = mergeMissing(safeRaw, defaults);
        merged = setVersion(merged);
        // 1.24: the old default omitted the dead player's name; custom formats stay untouched.
        Field deathFormat = current.fields.get("player-events.death.format");
        if (deathFormat != null && deathFormat.value instanceof ScalarNode
            && "[游戏] {message}".equals(((ScalarNode) deathFormat.value).getValue())) {
            Map<String, Object> changes = new LinkedHashMap<>();
            changes.put("player-events.death.format", "[游戏] {name} {message}");
            merged = patch(merged, changes);
        }
        merged = attachDefaultComments(merged, defaults);
        document(merged); // Validate the final document too.
        return merged;
    }

    private static int parseIntSafe(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (Exception ignored) {
            return 0;
        }
    }

    /** Patch only requested value spans; all other text and comments remain byte-for-byte intact. */
    public static String patch(String raw, Map<String, Object> changes) {
        String[] split = splitEol(raw);
        return withEol(patchLf(split[0], changes), split[1]);
    }

    /**
     * 默认配置里命令开关是简写 commands.<命令>: true，WebUI 却按 commands.<命令>.enable / pushMenu / priority
     * 逐项保存；父项还是标量时子键无处可写，整次保存会失败。这里把同一命令的子键合并成一个映射整体写入，
     * 原来的布尔值作为 enable 的默认值（与 ConfigManager 读取时 commands.X.enable 回退到 commands.X 一致）。
     */
    private static Map<String, Object> foldScalarCommandSwitches(String raw, Map<String, Object> changes) {
        boolean hasCommand = false;
        for (String key : changes.keySet()) {
            if (key.startsWith("commands.")) { hasCommand = true; break; }
        }
        if (!hasCommand) return changes;
        Document doc = document(raw);
        Map<String, Object> result = new LinkedHashMap<>();
        Map<String, LinkedHashMap<String, Object>> folded = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : changes.entrySet()) {
            String path = entry.getKey();
            String[] parts = path.split("\\.", -1);
            String parent = parts.length > 1 ? "commands." + parts[1] : "commands.";
            ScalarNode scalar = null;
            if (parts.length == 3 && "commands".equals(parts[0])
                && doc.fields.get(parent) != null && doc.fields.get(parent).value instanceof ScalarNode) {
                scalar = (ScalarNode) doc.fields.get(parent).value;
            }
            if (scalar == null) {
                result.put(path, entry.getValue());
                continue;
            }
            LinkedHashMap<String, Object> children = folded.get(parent);
            if (children == null) {
                Boolean enabled = parseBooleanSafe(scalar.getValue().trim());
                children = new LinkedHashMap<>();
                children.put("enable", enabled != null ? enabled : true);
                folded.put(parent, children);
            }
            children.put(parts[2], entry.getValue());
        }
        result.putAll(folded);
        return result;
    }

    private static Boolean parseBooleanSafe(String value) {
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        return null;
    }

    /** 把一个键值写成 YAML 块：非空映射逐层展开成多行，其余值（含列表）写成 JSON 兼容的行内值。 */
    private static List<String> blockLines(String key, Object value, int indent) {
        String yamlKey = key.matches("[A-Za-z0-9_-]+") ? key
            : com.alibaba.fastjson.JSON.toJSONString(key);
        String prefix = " ".repeat(indent) + yamlKey + ":";
        if (value instanceof Map && !((Map<?, ?>) value).isEmpty()) {
            List<String> out = new ArrayList<>();
            out.add(prefix);
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                out.addAll(blockLines(String.valueOf(entry.getKey()), entry.getValue(), indent + 2));
            }
            return out;
        }
        out0(value);
        List<String> out = new ArrayList<>();
        out.add(prefix + " " + com.alibaba.fastjson.JSON.toJSONString(value));
        return out;
    }

    private static void out0(Object value) { }

    private static String patchLf(String raw, Map<String, Object> changes) {
        String text = quoteServerName(raw);
        for (Map.Entry<String, Object> entry : foldScalarCommandSwitches(text, changes).entrySet()) {
            String path = entry.getKey();
            require(!path.trim().isEmpty(), "配置路径无效：" + path);
            for (String part : path.split("\\.", -1)) {
                require(!part.trim().isEmpty(), "配置路径无效：" + path);
            }
            Document doc = document(text);
            Field field = doc.fields.get(path);
            String json = com.alibaba.fastjson.JSON.toJSONString(entry.getValue());
            if (field != null) {
                require(field.value.getStartMark().getLine() >= field.keyLine,
                    "不能直接覆盖 YAML 别名引用：" + path);
                // 单行标量换成映射时写成多行块，而不是一行 JSON，后续逐项修改子键也能原位替换。
                List<String> textRows = java.util.Arrays.asList(text.split("\n", -1));
                String keyRow = field.keyLine < textRows.size() ? textRows.get(field.keyLine) : "";
                if (entry.getValue() instanceof Map && !((Map<?, ?>) entry.getValue()).isEmpty()
                    && field.value instanceof ScalarNode
                    && ((ScalarNode) field.value).getEndMark().getLine() == field.keyLine
                    && indentAt(keyRow) == field.indent) {
                    List<String> rows = new ArrayList<>(textRows);
                    rows.set(field.keyLine, " ".repeat(field.indent) + field.key + ":");
                    List<String> childLines = new ArrayList<>();
                    for (Map.Entry<?, ?> child : ((Map<?, ?>) entry.getValue()).entrySet()) {
                        childLines.addAll(blockLines(String.valueOf(child.getKey()),
                            child.getValue(), field.indent + 2));
                    }
                    rows.addAll(field.keyLine + 1, childLines);
                    text = String.join("\n", rows);
                    document(text);
                    continue;
                }
                // Block sequences/maps/scalars (including zero-indent lists emitted by other tools)
                // cannot be replaced by an inline value at their first character.
                if (field.value.getEndMark().getLine() > field.keyLine) {
                    List<String> rows = new ArrayList<>(java.util.Arrays.asList(text.split("\n", -1)));
                    int keyLine = Math.min(Math.max(field.keyLine, 0), rows.size() - 1);
                    int endLine = Math.min(Math.max(field.value.getEndMark().getLine(), keyLine), rows.size() - 1);
                    int indent = indentAt(rows.get(keyLine));
                    rows.set(keyLine, " ".repeat(indent) + field.key + ": " + json);
                    for (int line = endLine; line >= keyLine + 1; line--) rows.remove(line);
                    text = String.join("\n", rows);
                    document(text);
                    continue;
                }
                int start = text.offsetByCodePoints(0, field.value.getStartMark().getIndex());
                int end = text.offsetByCodePoints(0, field.value.getEndMark().getIndex());
                // A block scalar/map can consume the newline before the next key. Preserve that boundary.
                String suffix = end > start && text.substring(start, end).endsWith("\n") ? "\n" : "";
                text = text.substring(0, start) + json + suffix + text.substring(end);
            } else {
                String[] parts = path.split("\\.", -1);
                String parentPath = String.join(".", java.util.Arrays.copyOfRange(parts, 0, parts.length - 1));
                while (!parentPath.isEmpty() && !doc.mappings.containsKey(parentPath)) {
                    require(!doc.fields.containsKey(parentPath), "配置父项不是映射：" + parentPath);
                    int dot = parentPath.lastIndexOf('.');
                    parentPath = dot >= 0 ? parentPath.substring(0, dot) : "";
                }
                int consumed = parentPath.isEmpty() ? 0 : parentPath.split("\\.", -1).length;
                List<String> remainder = new ArrayList<>();
                for (int i = consumed; i < parts.length; i++) remainder.add(parts[i]);
                Object nested = entry.getValue();
                for (int i = remainder.size() - 1; i >= 1; i--) {
                    Map<String, Object> wrap = new LinkedHashMap<>();
                    wrap.put(remainder.get(i), nested);
                    nested = wrap;
                }
                MappingNode parentNode = doc.mappings.get(parentPath);
                require(parentNode != null, "配置父项不是映射：" + parentPath);
                List<String> rows = new ArrayList<>(java.util.Arrays.asList(text.split("\n", -1)));
                Field parentField = doc.fields.get(parentPath);
                require(parentPath.isEmpty()
                    || (parentField != null && parentField.keyLine < rows.size()
                        && valueAfterColon(rows.get(parentField.keyLine)).trim().isEmpty()),
                    "请先将内联配置段改为多行 YAML 后再新增子项：" + parentPath);
                int indent = parentPath.isEmpty() ? 0 : (parentField != null ? parentField.indent + 2 : 0);
                int at = parentPath.isEmpty() ? rows.size()
                    : (parentField != null ? parentField.keyLine + 1 : rows.size());
                while (at < rows.size()) {
                    if (!rows.get(at).trim().isEmpty() && indentAt(rows.get(at)) < indent) break;
                    at++;
                }
                // 新增的嵌套段写成多行块：写成一行 JSON 的话，紧接着再给它加子项（WebUI 对同一命令
                // 连续写 enable / pushMenu / priority）会因为父项是内联映射而失败。
                rows.addAll(at, blockLines(remainder.get(0), nested, indent));
                text = String.join("\n", rows);
            }
            document(text);
        }
        return text;
    }

    private static String valueAfterColon(String row) {
        int colon = row.indexOf(':');
        return colon >= 0 ? row.substring(colon + 1) : "";
    }

    public static synchronized void apply(File file, String defaults) throws Exception {
        String raw = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        writeIfChanged(file, raw, transform(raw, defaults));
    }

    public static synchronized void update(File file, String defaults, Map<String, Object> changes)
            throws Exception {
        String raw = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        writeIfChanged(file, raw, transform(patch(raw, changes), defaults));
    }

    private static void writeIfChanged(File file, String raw, String next) throws Exception {
        if (raw.equals(next)) return;
        File backupDir = new File(file.getParentFile(), "data/backups");
        backupDir.mkdirs();
        Path backup = Files.createTempFile(backupDir.toPath(), "config-", ".yml");
        Files.write(backup, raw.getBytes(StandardCharsets.UTF_8));
        Path tmp = Files.createTempFile(file.getParentFile().toPath(), "config-", ".tmp");
        try {
            Files.write(tmp, next.getBytes(StandardCharsets.UTF_8));
            String current = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            if (!current.equals(raw)) {
                throw new IllegalStateException("配置在后台准备期间被修改，已保留最新原文件，请重试");
            }
            try {
                Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }
}
