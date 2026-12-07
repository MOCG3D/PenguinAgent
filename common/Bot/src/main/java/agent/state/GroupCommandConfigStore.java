package agent.state;

import agent.provider.BotShared;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import kotlin.Pair;

/**
 * 按群存储「指令面板与可用指令」的覆盖配置（Java 手写版，原 KT object 语义 1:1）。
 * 存储位置：groups/<groupId>/config.yml；仅覆盖 command-panel 与 commands.* 相关键。
 */
public final class GroupCommandConfigStore {
    /** 允许按群覆盖的配置键。 */
    public static final Set<String> OVERRIDABLE_PATHS =
        new HashSet<>(Arrays.asList("command-panel.show-admin-commands"));
    public static final String COMMANDS_PREFIX = "commands.";

    private static final ConcurrentHashMap<String, Map<String, Object>> CACHE = new ConcurrentHashMap<>();
    private static volatile File groupsRoot;
    private static final Pattern SANITIZE_PATTERN = Pattern.compile("[^A-Za-z0-9._-]");
    private static final Pattern INT_PATTERN = Pattern.compile("-?\\d+");

    private GroupCommandConfigStore() { }

    /** 显式配置群配置目录根（.../groups）。 */
    public static void configure(File groupsDir) {
        groupsRoot = groupsDir;
    }

    /** 便捷：根据插件数据目录配置（dataDir/groups）。 */
    public static void configureDataDir(File dataDir) {
        groupsRoot = dataDir != null ? new File(dataDir, "groups") : null;
    }

    public static boolean isOverridable(String path) {
        return "command-panel.show-admin-commands".equals(path)
            || "commands".equals(path)
            || path.startsWith(COMMANDS_PREFIX)
            || "command-panel".equals(path)
            || path.startsWith("command-panel.");
    }

    private static File groupsDir() {
        File root = groupsRoot;
        if (root != null) return root;
        agent.HuHoBot plugin = BotShared.getPluginOrNull();
        if (plugin == null) return null;
        File dataDirectory = plugin.getDataDirectory();
        return dataDirectory != null ? new File(dataDirectory, "groups") : null;
    }

    private static void logError(String message) {
        agent.HuHoBot plugin = BotShared.getPluginOrNull();
        if (plugin != null) plugin.log_error(message);
        else System.err.println("[HuHoBot] " + message);
    }

    public static File groupDir(String groupId) {
        String id = sanitize(groupId);
        if (id.isEmpty()) return null;
        File root = groupsDir();
        return root != null ? new File(root, id) : null;
    }

    public static File configFile(String groupId) {
        File dir = groupDir(groupId);
        return dir != null ? new File(dir, "config.yml") : null;
    }

    public static String sanitize(String groupId) {
        return SANITIZE_PATTERN.matcher(groupId.trim()).replaceAll("_");
    }

    public static Map<String, Object> load(String groupId) {
        String id = groupId.trim();
        if (id.isEmpty()) return new LinkedHashMap<>();
        Map<String, Object> cached = CACHE.get(id);
        if (cached != null) return new LinkedHashMap<>(cached);
        File file = configFile(id);
        if (file == null) return new LinkedHashMap<>();
        Map<String, Object> values = file.isFile() ? readSimpleYaml(file) : new LinkedHashMap<>();
        CACHE.put(id, values);
        return new LinkedHashMap<>(values);
    }

    public static boolean save(String groupId, Map<String, Object> values) {
        String id = groupId.trim();
        File file = configFile(id);
        if (file == null) return false;
        Map<String, Object> normalized = normalizeForSave(values);
        try {
            if (file.getParentFile() != null) file.getParentFile().mkdirs();
            // 记录真实 openId，便于文件夹名被清洗时仍可识别
            normalized.put("group-open-id", id);
            writeSimpleYaml(file, normalized);
            CACHE.put(id, normalized);
            return true;
        } catch (Exception e) {
            logError("保存群配置失败 (" + id + "): " + e.getMessage());
            return false;
        }
    }

    private static Map<String, Object> normalizeForSave(Map<String, Object> values) {
        Map<String, Object> out = new LinkedHashMap<>();
        // 展开 dotted 键 + 保留嵌套结构
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            String k = entry.getKey();
            Object v = entry.getValue();
            if ("group-open-id".equals(k)) continue;
            if ("commands".equals(k) || k.startsWith(COMMANDS_PREFIX)) {
                if ("commands".equals(k) && v instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> dst = (Map<String, Object>) out.get("commands");
                    if (dst == null) {
                        dst = new LinkedHashMap<>();
                        out.put("commands", dst);
                    }
                    deepMerge(dst, asStringMap(v));
                } else if (k.startsWith(COMMANDS_PREFIX)) {
                    setDotted(out, k, v);
                }
            } else if ("command-panel.show-admin-commands".equals(k)
                || "command-panel".equals(k) || k.startsWith("command-panel.")) {
                if ("command-panel.show-admin-commands".equals(k)) {
                    setDotted(out, k, v);
                } else if ("command-panel".equals(k) && v instanceof Map) {
                    Object show = ((Map<?, ?>) v).get("show-admin-commands");
                    if (show != null) setDotted(out, "command-panel.show-admin-commands", show);
                }
            }
        }
        // 只保留实际允许的叶子，避免写入意外字段
        Map<String, Object> cleaned = new LinkedHashMap<>();
        Object commandsObj = out.get("commands");
        if (commandsObj instanceof Map && !((Map<?, ?>) commandsObj).isEmpty()) {
            cleaned.put("commands", sanitizeCommands((Map<?, ?>) commandsObj));
        }
        Object showAdmin = getDotted(out, "command-panel.show-admin-commands");
        if (showAdmin != null) {
            Map<String, Object> panel = new LinkedHashMap<>();
            panel.put("show-admin-commands", coerceBoolean(showAdmin));
            cleaned.put("command-panel", panel);
        }
        return cleaned;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asStringMap(Object value) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (value instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                if (entry.getKey() != null) out.put(entry.getKey().toString(), entry.getValue());
            }
        }
        return out;
    }

    private static Map<String, Object> sanitizeCommands(Map<?, ?> commands) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : commands.entrySet()) {
            String name = entry.getKey() != null ? entry.getKey().toString().trim() : "";
            if (name.isEmpty()) continue;
            Map<String, Object> item = new LinkedHashMap<>();
            Object raw = entry.getValue();
            if (raw instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) raw;
                if (m.get("enable") != null) item.put("enable", coerceBoolean(m.get("enable")));
                if (m.get("pushMenu") != null) item.put("pushMenu", coerceBoolean(m.get("pushMenu")));
                Integer priority = coerceInt(m.get("priority"));
                if (priority != null) item.put("priority", Math.min(Math.max(priority, 0), 999));
            } else if (raw instanceof Boolean) {
                item.put("enable", raw);
            }
            if (!item.isEmpty()) result.put(name, item);
        }
        return result;
    }

    @SuppressWarnings("unchecked")
    private static void deepMerge(Map<String, Object> dst, Map<String, Object> src) {
        for (Map.Entry<String, Object> entry : src.entrySet()) {
            String key = entry.getKey();
            if (key == null) continue;
            Object v = entry.getValue();
            Object existing = dst.get(key);
            if (existing instanceof Map && v instanceof Map) {
                deepMerge((Map<String, Object>) existing, asStringMap(v));
            } else if (v instanceof Map) {
                Map<String, Object> child = new LinkedHashMap<>();
                deepMerge(child, asStringMap(v));
                dst.put(key, child);
            } else {
                dst.put(key, v);
            }
        }
    }

    private static boolean coerceBoolean(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        if (v instanceof String) {
            String s = (String) v;
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
            return "1".equals(s);
        }
        return false;
    }

    private static Integer coerceInt(Object v) {
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try { return Integer.parseInt((String) v); } catch (NumberFormatException e) { return null; }
        }
        return null;
    }

    public static boolean applyChanges(String groupId, Map<String, Object> changes) {
        Map<String, Object> current = load(groupId);
        for (Map.Entry<String, Object> entry : changes.entrySet()) {
            if (isOverridable(entry.getKey())) setDotted(current, entry.getKey(), entry.getValue());
        }
        return save(groupId, current);
    }

    public static boolean clear(String groupId) {
        String id = groupId.trim();
        CACHE.remove(id);
        File dir = groupDir(id);
        if (dir == null) return false;
        try {
            deleteRecursively(dir);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static void clearCache(String groupId) {
        if (groupId == null) CACHE.clear();
        else CACHE.remove(groupId.trim());
    }

    /** 保证 bot.groups 中的群有目录，移除不在列表中的群目录。 */
    public static void syncFolders(Collection<String> groupIds) {
        File root = groupsDir();
        if (root == null) return;
        Set<String> wanted = new HashSet<>();
        for (String id : groupIds) {
            String trimmed = id.trim();
            if (!trimmed.isEmpty()) wanted.add(trimmed);
        }
        Set<String> wantedDirs = new HashSet<>();
        for (String id : wanted) wantedDirs.add(sanitize(id));
        root.mkdirs();
        for (String id : wanted) {
            File dir = groupDir(id);
            if (dir == null) continue;
            if (!dir.exists()) {
                dir.mkdirs();
                File file = new File(dir, "config.yml");
                if (!file.exists()) {
                    Map<String, Object> initial = new LinkedHashMap<>();
                    initial.put("group-open-id", id);
                    save(id, initial);
                }
            } else {
                // 确保记录 openId
                Map<String, Object> current = load(id);
                if (!id.equals(current.get("group-open-id"))) {
                    current.put("group-open-id", id);
                    save(id, current);
                }
            }
        }
        File[] children = root.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (!child.isDirectory()) continue;
            if (!wantedDirs.contains(child.getName())) {
                // 也检查目录内 config 的 group-open-id，避免误删手动重命名的
                File meta = new File(child, "config.yml");
                String owner = meta.isFile() ? asStringMap(readSimpleYaml(meta)).get("group-open-id") != null
                    ? String.valueOf(asStringMap(readSimpleYaml(meta)).get("group-open-id")) : null : null;
                if (owner == null || !wanted.contains(owner)) {
                    try { deleteRecursively(child); } catch (Exception ignored) { }
                    Iterator<String> keyIt = CACHE.keySet().iterator();
                    while (keyIt.hasNext()) {
                        String key = keyIt.next();
                        if (sanitize(key).equals(child.getName()) || key.equals(owner)) keyIt.remove();
                    }
                }
            }
        }
    }

    private static void deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteRecursively(child);
        }
        file.delete();
    }

    public static boolean hasOverrides(String groupId) {
        Map<String, Object> values = load(groupId);
        if (getDotted(values, "command-panel.show-admin-commands") != null) return true;
        Object commands = getDotted(values, "commands");
        return commands instanceof Map && !((Map<?, ?>) commands).isEmpty();
    }

    // ---------------- effective resolution helpers ----------------

    public static boolean effectiveBoolean(String groupId, String path, boolean global) {
        if (groupId == null || groupId.trim().isEmpty()) return global;
        Object v = getDotted(load(groupId), path);
        if (v == null) return global;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        if (v instanceof String) {
            String s = (String) v;
            if ("true".equalsIgnoreCase(s)) return true;
            if ("false".equalsIgnoreCase(s)) return false;
            return global;
        }
        return global;
    }

    public static int effectiveInt(String groupId, String path, int global, int min, int max) {
        if (groupId == null || groupId.trim().isEmpty()) return clamp(global, min, max);
        Object v = getDotted(load(groupId), path);
        if (v == null) return clamp(global, min, max);
        int n;
        if (v instanceof Number) n = ((Number) v).intValue();
        else if (v instanceof String) {
            try { n = Integer.parseInt((String) v); } catch (NumberFormatException e) { return clamp(global, min, max); }
        } else return clamp(global, min, max);
        return clamp(n, min, max);
    }

    public static int effectiveInt(String groupId, String path, int global) {
        return effectiveInt(groupId, path, global, Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    private static int clamp(int value, int min, int max) {
        return Math.min(Math.max(value, min), max);
    }

    public static Map<String, Boolean> effectiveCommandSwitches(String groupId, Map<String, Boolean> global) {
        if (groupId == null || groupId.trim().isEmpty()) return global;
        Map<String, Object> overrides = load(groupId);
        Object commandsObj = getDotted(overrides, "commands");
        if (!(commandsObj instanceof Map)) return global;
        Map<?, ?> commands = (Map<?, ?>) commandsObj;
        if (commands.isEmpty()) return global;
        Map<String, Boolean> result = new LinkedHashMap<>(global);
        for (Map.Entry<?, ?> entry : commands.entrySet()) {
            String name = entry.getKey() != null ? entry.getKey().toString() : null;
            if (name == null) continue;
            Boolean enabled = coerceSwitch(entry.getValue(), "enable");
            if (enabled != null) result.put(name, enabled);
        }
        return result;
    }

    public static Map<String, Boolean> effectiveCommandMenuSwitches(String groupId, Map<String, Boolean> global) {
        if (groupId == null || groupId.trim().isEmpty()) return global;
        Map<String, Object> overrides = load(groupId);
        Object commandsObj = getDotted(overrides, "commands");
        if (!(commandsObj instanceof Map)) return global;
        Map<?, ?> commands = (Map<?, ?>) commandsObj;
        if (commands.isEmpty()) return global;
        Map<String, Boolean> result = new LinkedHashMap<>(global);
        for (Map.Entry<?, ?> entry : commands.entrySet()) {
            String name = entry.getKey() != null ? entry.getKey().toString() : null;
            if (name == null || !(entry.getValue() instanceof Map)) continue;
            Map<?, ?> value = (Map<?, ?>) entry.getValue();
            if (value.get("pushMenu") == null) continue;
            Boolean push = coerceBooleanOrNull(value.get("pushMenu"));
            if (push != null) result.put(name, push);
        }
        return result;
    }

    public static Map<String, Integer> effectiveCommandMenuPriorities(String groupId, Map<String, Integer> global) {
        if (groupId == null || groupId.trim().isEmpty()) return global;
        Map<String, Object> overrides = load(groupId);
        Object commandsObj = getDotted(overrides, "commands");
        if (!(commandsObj instanceof Map)) return global;
        Map<?, ?> commands = (Map<?, ?>) commandsObj;
        if (commands.isEmpty()) return global;
        Map<String, Integer> result = new LinkedHashMap<>(global);
        for (Map.Entry<?, ?> entry : commands.entrySet()) {
            String name = entry.getKey() != null ? entry.getKey().toString() : null;
            if (name == null || !(entry.getValue() instanceof Map)) continue;
            Map<?, ?> value = (Map<?, ?>) entry.getValue();
            if (value.get("priority") == null) continue;
            Integer pr = coerceInt(value.get("priority"));
            if (pr != null) result.put(name, Math.min(Math.max(pr, 0), 999));
        }
        return result;
    }

    private static Boolean coerceSwitch(Object container, String key) {
        if (container instanceof Boolean) return (Boolean) container;
        if (container instanceof Map) {
            Object e = ((Map<?, ?>) container).get(key);
            return coerceBooleanOrNull(e);
        }
        return null;
    }

    private static Boolean coerceBooleanOrNull(Object v) {
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).intValue() != 0;
        if (v instanceof String) {
            String s = (String) v;
            if ("true".equalsIgnoreCase(s)) return Boolean.TRUE;
            if ("false".equalsIgnoreCase(s)) return Boolean.FALSE;
            return null;
        }
        return null;
    }

    // ---------------- dotted path helpers ----------------

    public static Object getDotted(Map<String, Object> map, String path) {
        if (map.containsKey(path)) return map.get(path);
        Object cur = map;
        for (String part : path.split("\\.")) {
            if (!(cur instanceof Map)) return null;
            cur = ((Map<?, ?>) cur).get(part);
            if (cur == null) return null;
        }
        return cur;
    }

    @SuppressWarnings("unchecked")
    public static void setDotted(Map<String, Object> map, String path, Object value) {
        String[] parts = path.split("\\.");
        Map<String, Object> cur = map;
        for (int i = 0; i < parts.length - 1; i++) {
            String part = parts[i];
            Object next = cur.get(part);
            if (next instanceof Map) {
                cur = (Map<String, Object>) next;
            } else {
                Map<String, Object> child = new LinkedHashMap<>();
                cur.put(part, child);
                cur = child;
            }
        }
        cur.put(parts[parts.length - 1], value);
    }

    // ---------------- minimal YAML (subset) ----------------

    private static Map<String, Object> readSimpleYaml(File file) {
        // 解析本 store 写出的受限 YAML：缩进嵌套、标量值、空 map/list 用 {} / []
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
            new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) lines.add(line);
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        ArrayDeque<Pair<Integer, Map<String, Object>>> stack = new ArrayDeque<>();
        stack.addLast(new Pair<>(-1, result));
        for (String raw : lines) {
            String trimmedLine = raw.trim();
            if (trimmedLine.isEmpty() || raw.startsWith("#")) continue;
            int indent = 0;
            while (indent < raw.length() && Character.isWhitespace(raw.charAt(indent))) indent++;
            String content = raw.trim();
            int colon = content.indexOf(':');
            if (colon <= 0) continue;
            String key = content.substring(0, colon).trim();
            String rest = content.substring(colon + 1).trim();
            while (stack.size() > 1 && indent <= stack.peekLast().getFirst()) stack.pollLast();
            Map<String, Object> parent = stack.peekLast().getSecond();
            if (rest.isEmpty()) {
                Map<String, Object> child = new LinkedHashMap<>();
                parent.put(key, child);
                stack.addLast(new Pair<>(indent, child));
            } else {
                parent.put(key, parseScalar(rest));
            }
        }
        return result;
    }

    private static Object parseScalar(String s) {
        if ("true".equals(s)) return Boolean.TRUE;
        if ("false".equals(s)) return Boolean.FALSE;
        if ("null".equals(s) || "~".equals(s)) return null;
        if ("{}".equals(s)) return new LinkedHashMap<String, Object>();
        if ("[]".equals(s)) return new ArrayList<Object>();
        if (INT_PATTERN.matcher(s).matches()) {
            try {
                long value = Long.parseLong(s);
                if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) return (int) value;
                return value;
            } catch (NumberFormatException ignored) { }
            return s;
        }
        if ((s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2)
            || (s.startsWith("'") && s.endsWith("'") && s.length() >= 2)) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static void writeSimpleYaml(File file, Map<String, Object> values) {
        StringBuilder sb = new StringBuilder();
        sb.append("# HuHoBot 群配置（指令面板与可用指令覆盖）。\n");
        sb.append("# 删除本文件或通过 WebUI 选择「全局配置」后保存空覆盖，可恢复使用全局设置。\n");
        writeYamlMap(sb, values, 0);
        try (BufferedWriter writer = new BufferedWriter(
            new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8))) {
            writer.write(sb.toString());
        } catch (Exception e) {
            logError("写入群配置失败: " + e.getMessage());
        }
    }

    private static void writeYamlMap(StringBuilder sb, Map<String, Object> map, int indent) {
        String pad = repeat("  ", indent);
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            String k = entry.getKey();
            Object v = entry.getValue();
            if (v instanceof Map) {
                Map<?, ?> m = (Map<?, ?>) v;
                if (m.isEmpty()) sb.append(pad).append(k).append(": {}\n");
                else {
                    sb.append(pad).append(k).append(":\n");
                    writeYamlMap(sb, asStringMap(m), indent + 1);
                }
            } else if (v instanceof List) {
                List<?> list = (List<?>) v;
                if (list.isEmpty()) sb.append(pad).append(k).append(": []\n");
                else {
                    sb.append(pad).append(k).append(":\n");
                    for (Object item : list) sb.append(pad).append("  - ").append(formatScalar(item)).append('\n');
                }
            } else {
                sb.append(pad).append(k).append(": ").append(formatScalar(v)).append('\n');
            }
        }
    }

    private static String formatScalar(Object v) {
        if (v == null) return "null";
        if (v instanceof Boolean || v instanceof Number) return v.toString();
        if (v instanceof String) {
            String s = (String) v;
            if (s.isEmpty() || "true".equals(s) || "false".equals(s)
                || INT_PATTERN.matcher(s).matches()
                || s.contains(":") || s.contains("#") || s.contains("\n")
                || s.startsWith(" ") || s.endsWith(" ")) {
                return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
            }
            return s;
        }
        return "\"" + v.toString().replace("\"", "\\\"") + "\"";
    }

    private static String repeat(String unit, int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) sb.append(unit);
        return sb.toString();
    }
}
