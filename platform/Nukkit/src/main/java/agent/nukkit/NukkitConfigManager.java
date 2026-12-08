package agent.nukkit;

import agent.config.AgentConfigReader;
import agent.provider.CustomCommandDetail;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import kotlin.Pair;

/**
 * Nukkit / PowerNukkitX 配置管理：继承 AgentConfigReader，
 * 获得与 Spigot 版完全一致的配置语义（含 ai.yml 优先回退与全字段 schema）。
 */
public class NukkitConfigManager extends AgentConfigReader {
    private final HuHoBotNukkit plugin;
    public final File configFile;
    private Map<String, String> props = new LinkedHashMap<>();
    /** ai.yml：独立文件，缺失时释放插件资源。 */
    private Map<String, String> aiProps = new LinkedHashMap<>();

    public NukkitConfigManager(HuHoBotNukkit plugin) {
        this.plugin = plugin;
        this.configFile = new File(plugin.getDataFolder(), "config.yml");
    }

    public void initialize() { reload(); }

    public void reload() {
        try {
            if (!configFile.exists()) {
                if (configFile.getParentFile() != null) configFile.getParentFile().mkdirs();
                plugin.saveResource("config.yml", false);
            }
            props = parseFlat(configFile);
            aiProps = parseFlat(new File(plugin.getDataFolder(), "ai.yml"));
        } catch (Exception e) {
            plugin.log_error("配置读取失败: " + e.getMessage());
        }
    }

    private String get(String key, String def) {
        String value = props.get(key);
        return value != null ? value : def;
    }

    private boolean getBool(String key, boolean def) {
        String value = props.get(key);
        if (value == null) return def;
        String lowered = value.toLowerCase();
        return lowered.equals("true") || lowered.equals("yes") || lowered.equals("on");
    }

    private int getInt(String key, int def) {
        String value = props.get(key);
        if (value == null) return def;
        try { return Integer.parseInt(value.trim()); } catch (NumberFormatException e) { return def; }
    }

    private long getLong(String key, long def) {
        String value = props.get(key);
        if (value == null) return def;
        try { return Long.parseLong(value.trim()); } catch (NumberFormatException e) { return def; }
    }

    private double getDouble(String key, double def) {
        String value = props.get(key);
        if (value == null) return def;
        try { return Double.parseDouble(value.trim()); } catch (NumberFormatException e) { return def; }
    }

    private List<String> getList(String key) {
        List<String> out = new ArrayList<>();
        String value = props.get(key);
        if (value == null) return out;
        for (String part : value.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    /* ── AgentConfigReader 基础读取层 ── */

    @Override
    protected String rawStr(String path, String def) { return get(path, def); }

    @Override
    protected boolean rawBool(String path, boolean def) { return getBool(path, def); }

    @Override
    protected int rawInt(String path, int def) { return getInt(path, def); }

    @Override
    protected long rawLong(String path, long def) { return getLong(path, def); }

    @Override
    protected double rawDouble(String path, double def) { return getDouble(path, def); }

    @Override
    protected List<String> rawStrList(String path) { return getList(path); }

    @Override
    protected List<Map<?, ?>> rawMapList(String path) { return Collections.emptyList(); }

    @Override
    protected Object rawAny(String path) { return props.get(path); }

    @Override
    protected List<Object> rawAnyList(String path) {
        List<Object> out = new ArrayList<>();
        String raw = props.get(path);
        if (raw == null) return out;
        if (raw.startsWith("[")) raw = raw.substring(1);
        if (raw.endsWith("]")) raw = raw.substring(0, raw.length() - 1);
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (trimmed.length() >= 2
                && ((trimmed.startsWith("'") && trimmed.endsWith("'"))
                || (trimmed.startsWith("\"") && trimmed.endsWith("\"")))) {
                trimmed = trimmed.substring(1, trimmed.length() - 1);
            }
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    @Override
    protected boolean rawHas(String path, boolean ignoreCase) {
        if (!ignoreCase) return props.containsKey(path);
        for (String key : props.keySet()) {
            if (key.equalsIgnoreCase(path)) return true;
        }
        return false;
    }

    @Override
    protected boolean rawIsList(String path) {
        String value = props.get(path);
        return value != null && value.startsWith("[");
    }

    @Override
    protected List<String> rawSectionKeys(String path) {
        Set<String> out = new HashSet<>();
        String prefix = path + ".";
        for (String key : props.keySet()) {
            if (key.startsWith(prefix)) {
                String rest = key.substring(prefix.length());
                int dot = rest.indexOf('.');
                out.add(dot > 0 ? rest.substring(0, dot) : rest);
            }
        }
        return new ArrayList<>(out);
    }

    @Override
    protected Map<String, Object> rawSectionValues(String path) {
        Map<String, Object> out = new LinkedHashMap<>();
        String prefix = path + ".";
        for (Map.Entry<String, String> entry : props.entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                out.put(entry.getKey().substring(prefix.length()), entry.getValue());
            }
        }
        return out;
    }

    @Override
    protected String aiStr(String path, String def) {
        String value = aiProps.get(path);
        return value != null ? value : def;
    }

    @Override
    protected boolean aiBool(String path, boolean def) {
        String value = aiProps.get(path);
        if (value == null) return def;
        return value.toLowerCase().equals("true");
    }

    @Override
    protected int aiInt(String path, int def) {
        String value = aiProps.get(path);
        if (value == null) return def;
        try { return Integer.parseInt(value.trim()); } catch (NumberFormatException e) { return def; }
    }

    @Override
    protected List<String> aiStrList(String path) {
        List<String> out = new ArrayList<>();
        String value = aiProps.get(path);
        if (value == null) return out;
        for (String part : value.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    @Override
    protected List<String> aiSectionKeys(String path) {
        Set<String> out = new HashSet<>();
        String prefix = path + ".";
        for (String key : aiProps.keySet()) {
            if (key.startsWith(prefix)) {
                String rest = key.substring(prefix.length());
                int dot = rest.indexOf('.');
                out.add(dot > 0 ? rest.substring(0, dot) : rest);
            }
        }
        return new ArrayList<>(out);
    }

    @Override
    protected Map<String, Object> aiSectionValues(String path) {
        Map<String, Object> out = new LinkedHashMap<>();
        String prefix = path + ".";
        for (Map.Entry<String, String> entry : aiProps.entrySet()) {
            if (entry.getKey().startsWith(prefix)) {
                out.put(entry.getKey().substring(prefix.length()), entry.getValue());
            }
        }
        return out;
    }

    @Override
    protected boolean aiHas(String path) { return aiProps.containsKey(path); }

    @Override
    protected void cfgWarn(String msg) { plugin.log_warning(msg); }

    @Override
    protected void cfgInfo(String msg) { plugin.log_info(msg); }

    @Override
    protected int fallbackServerPort() { return plugin.getServer().getPort(); }

    @Override
    protected File getDataDir() { return new File(plugin.getDataFolder(), "data"); }

    @Override
    protected Set<String> getChangedOnActivation() { return Collections.emptySet(); }

    /* ── 对外便捷读取（基础层为 protected） ── */

    public int chatlogKeep() { return rawInt("chatlog.keep", 300); }

    public File dataDirectory() { return getDataDir(); }

    public int webUiPort() { return getInt("webui-port", 5678); }

    public String webUiBindAddress() { return get("webui-bind-address", "127.0.0.1"); }

    /* ── Nukkit 专属 ── */

    @Override
    public List<CustomCommandDetail> customCommands() {
        List<CustomCommandDetail> out = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            String key = rawStr("custom-commands." + i + ".key", "");
            if (key.isEmpty()) continue;
            out.add(new CustomCommandDetail(
                key,
                rawStr("custom-commands." + i + ".command", ""),
                rawInt("custom-commands." + i + ".permission", 0),
                rawBool("custom-commands." + i + ".push-menu", true)));
        }
        return out;
    }

    /** 极简 YAML 解析：任意层级嵌套 + 数组；无第三方依赖。 */
    public static Map<String, String> parseFlat(File file) {
        Map<String, String> out = new LinkedHashMap<>();
        if (!file.exists()) return out;
        ArrayDeque<Pair<Integer, String>> stack = new ArrayDeque<>();
        stack.addLast(new Pair<>(-1, ""));
        try (BufferedReader reader = new BufferedReader(
            new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String rawLine;
            while ((rawLine = reader.readLine()) != null) {
                String line = rawLine;
                int hash = line.indexOf('#');
                if (hash >= 0) line = line.substring(0, hash);
                if (line.trim().isEmpty()) continue;
                int indent = line.length() - line.stripLeading().length();
                String trimmed = line.trim();
                if (trimmed.startsWith("- ")) continue;
                int idx = trimmed.indexOf(':');
                if (idx <= 0) continue;
                while (stack.size() > 1 && stack.peekLast().getFirst() >= indent) stack.pollLast();
                String parentPrefix = stack.peekLast().getSecond();
                String key = trimmed.substring(0, idx).trim();
                String value = trimmed.substring(idx + 1).trim();
                if (value.isEmpty()) {
                    stack.addLast(new Pair<>(indent, parentPrefix + key + "."));
                    continue;
                }
                if (value.length() >= 2
                    && ((value.startsWith("'") && value.endsWith("'"))
                    || (value.startsWith("\"") && value.endsWith("\"")))) {
                    value = value.substring(1, value.length() - 1);
                }
                out.put(parentPrefix + key, value);
            }
        } catch (Exception ignored) { }
        return out;
    }
}
