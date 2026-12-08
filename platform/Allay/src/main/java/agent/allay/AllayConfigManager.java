package agent.allay;

import agent.config.AgentConfigReader;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;


/**
 * Allay 配置管理：继承 AgentConfigReader，获得与 Spigot 版完全一致的
 * 配置语义（含 ai.yml 优先回退与全字段 schema）。轻量 YAML 解析，无第三方依赖。
 */
public class AllayConfigManager extends AgentConfigReader {
    private final HuHoBotAllay plugin;
    public final File configFile;
    private Map<String, String> props = new LinkedHashMap<>();
    private Map<String, String> aiProps = new LinkedHashMap<>();

    public AllayConfigManager(HuHoBotAllay plugin) {
        this.plugin = plugin;
        this.configFile = new File(plugin.getPluginContainer().dataFolder().toFile(), "config.yml");
    }

    public void initialize() { reload(); }

    public void reload() {
        ensureFile(configFile);
        props = parseYaml(configFile);
        File aiFile = new File(plugin.getPluginContainer().dataFolder().toFile(), "ai.yml");
        ensureFile(aiFile);
        aiProps = parseYaml(aiFile);
    }

    private void ensureFile(File file) {
        if (file.exists()) return;
        if (file.getParentFile() != null) file.getParentFile().mkdirs();
        try (InputStream input = plugin.getClass().getClassLoader().getResourceAsStream(file.getName())) {
            if (input != null) {
                try (FileOutputStream out = new FileOutputStream(file)) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = input.read(buffer)) > 0) out.write(buffer, 0, n);
                }
            }
        } catch (Exception ignored) { }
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
    protected long rawLong(String path, long def) {
        String value = props.get(path);
        if (value == null) return def;
        try { return Long.parseLong(value.trim()); } catch (NumberFormatException e) { return def; }
    }

    @Override
    protected double rawDouble(String path, double def) {
        String value = props.get(path);
        if (value == null) return def;
        try { return Double.parseDouble(value.trim()); } catch (NumberFormatException e) { return def; }
    }

    @Override
    protected List<String> rawStrList(String path) { return getList(path); }

    @Override
    protected List<Map<?, ?>> rawMapList(String path) { return Collections.emptyList(); }

    @Override
    protected Object rawAny(String path) { return props.get(path); }

    @Override
    protected List<Object> rawAnyList(String path) {
        return new ArrayList<>(getList(path));
    }

    @Override
    protected boolean rawHas(String path, boolean ignoreCase) { return props.containsKey(path); }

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
    protected int fallbackServerPort() { return 19132; }

    /* ── 对外便捷读取（基础层为 protected） ── */

    public File dataDirectory() { return getDataDir(); }

    public int chatlogKeep() { return rawInt("chatlog.keep", 300); }

    public int webUiPort() { return rawInt("webui-port", 5678); }

    public String webUiBindAddress() { return rawStr("webui-bind-address", "127.0.0.1"); }

    @Override
    protected File getDataDir() { return new File(plugin.getPluginContainer().dataFolder().toFile(), "data"); }

    @Override
    protected Set<String> getChangedOnActivation() { return Collections.emptySet(); }

    /** YAML 解析栈层。 */
    private record Level(int indent, String prefix) { }

    /** 极简 YAML 解析：任意层级嵌套 + 数组；无第三方依赖。 */
    public static Map<String, String> parseYaml(File file) {
        Map<String, String> out = new LinkedHashMap<>();
        if (!file.exists()) return out;
        ArrayDeque<Level> stack = new ArrayDeque<>();
        stack.addLast(new Level(-1, ""));
        try (BufferedReader reader = new BufferedReader(
            new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String rawLine;
            while ((rawLine = reader.readLine()) != null) {
                String noComment = rawLine;
                int hash = noComment.indexOf('#');
                if (hash >= 0) noComment = noComment.substring(0, hash);
                if (noComment.trim().isEmpty()) continue;
                int indent = noComment.length() - noComment.stripLeading().length();
                String trimmed = noComment.trim();
                if (trimmed.startsWith("- ")) continue;
                int idx = trimmed.indexOf(':');
                if (idx <= 0) continue;
                while (stack.size() > 1 && stack.peekLast().indent() >= indent) stack.pollLast();
                String parentPrefix = stack.peekLast().prefix();
                String key = trimmed.substring(0, idx).trim();
                String value = trimmed.substring(idx + 1).trim();
                if (value.isEmpty()) {
                    stack.addLast(new Level(indent, parentPrefix + key + "."));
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
