package agent.adapter.config;

import agent.provider.AdminMode;
import agent.provider.ChatFormat;
import agent.provider.CustomCommandDetail;
import agent.provider.Motd;
import agent.provider.PlayerEventFormat;
import agent.provider.WhiteList;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import kotlin.jvm.functions.Function0;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

/**
 * Allay、Nukkit 与代理端共享的轻量 YAML 配置读取器（Java 手写版）。
 *
 * 平台适配器保持同一套配置键；首次启动直接复制带注释的默认配置，重载时只读取文件，
 * 不会为了补全默认值而重写用户文件。缺失的新配置项由强类型 getter 的默认值兜底。
 */
public class YamlConfig {
    public final File file;
    private final int defaultPort;
    private final java.util.function.Consumer<String> logger;
    private volatile Map<String, Object> values = new LinkedHashMap<>();

    public YamlConfig(File file, int defaultPort, java.util.function.Consumer<String> logger) {
        this.file = file;
        this.defaultPort = defaultPort;
        this.logger = logger != null ? logger : msg -> { };
    }

    public interface DefaultConfigSupplier {
        InputStream open() throws Exception;
    }

    public void initialize(DefaultConfigSupplier defaultConfig) {
        try {
            if (!file.exists()) {
                if (file.getParentFile() != null) file.getParentFile().mkdirs();
                InputStream input = defaultConfig.open();
                if (input == null) throw new IllegalStateException("找不到默认配置资源 config.yml");
                try (InputStream source = input; FileOutputStream out = new FileOutputStream(file)) {
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = source.read(buffer)) > 0) out.write(buffer, 0, n);
                }
            }
            reload();
        } catch (Exception e) {
            throw new IllegalStateException("初始化配置失败: " + file, e);
        }
    }

    public synchronized void reload() {
        try (InputStream input = new FileInputStream(file)) {
            DumperOptions options = new DumperOptions();
            options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
            Yaml yaml = new Yaml(options);
            Object loaded = yaml.load(input);
            values = normalizeMap(loaded instanceof Map ? (Map<?, ?>) loaded : new LinkedHashMap<>());
        } catch (Exception e) {
            throw new IllegalStateException("读取配置失败: " + file, e);
        }
    }

    public Map<String, Object> webUiValues() { return normalizeMap(values); }

    public Map<String, Object> snapshotValues(String text) {
        try {
            if (text.getBytes(StandardCharsets.UTF_8).length > 512 * 1024) {
                throw new IllegalArgumentException("配置快照过大");
            }
            Object loaded = new Yaml().load(text);
            if (!(loaded instanceof Map)) throw new IllegalArgumentException("无效的配置快照");
            return normalizeMap((Map<?, ?>) loaded);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("无效的配置快照", e);
        }
    }

    public synchronized boolean updateWebUiValues(JSONObject changes, String expectedRevision, Function0<Boolean> guard) {
        try {
            if (expectedRevision != null
                && !agent.remote.RemoteCrypto.sha256(new String(Files_readAllBytes(file), StandardCharsets.UTF_8))
                    .equals(expectedRevision)) {
                return false;
            }
            if (guard != null && !Boolean.TRUE.equals(guard.invoke())) return false;
            Map<String, Object> next = mutableCopy(values);
            for (String path : changes.keySet()) {
                String[] parts = path.split("\\.");
                for (String part : parts) {
                    if (part.trim().isEmpty() || part.equals("__proto__")
                        || part.equals("prototype") || part.equals("constructor")) {
                        return false;
                    }
                }
                Object value = changes.get(path);
                Map<String, Object> node = next;
                for (int i = 0; i < parts.length - 1; i++) {
                    Object child = node.get(parts[i]);
                    if (child instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> casted = (Map<String, Object>) child;
                        node = casted;
                    } else {
                        Map<String, Object> created = new LinkedHashMap<>();
                        node.put(parts[i], created);
                        node = created;
                    }
                }
                if (value == null) node.remove(parts[parts.length - 1]);
                else node.put(parts[parts.length - 1], mutableCopyOf(value));
            }
            DumperOptions options = new DumperOptions();
            options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
            String text = new Yaml(options).dump(next);
            agent.remote.RemoteCrypto.atomic(file, text);
            values = normalizeMap(next);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean updateWebUiValues(JSONObject changes) {
        return updateWebUiValues(changes, null, null);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mutableCopy(Map<String, Object> source) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            out.put(entry.getKey(), mutableCopyOf(entry.getValue()));
        }
        return out;
    }

    private static Object mutableCopyOf(Object value) {
        if (value instanceof Map) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
                out.put(String.valueOf(entry.getKey()), mutableCopyOf(entry.getValue()));
            }
            return out;
        }
        if (value instanceof List) {
            List<Object> out = new ArrayList<>();
            for (Object item : (List<?>) value) out.add(mutableCopyOf(item));
            return out;
        }
        return value;
    }

    private static byte[] Files_readAllBytes(File file) throws java.io.IOException {
        return java.nio.file.Files.readAllBytes(file.toPath());
    }

    public String botAppId() { return string("bot.app-id", ""); }

    public String botSecret() { return string("bot.secret", ""); }

    public String botName() { return string("bot.name", "HuHoBot"); }

    public String serverName() { return string("serverName", botName()); }

    public List<String> groupOpenIds() { return stringList("bot.groups"); }

    public boolean suppressQqBotConsoleOutput() { return bool("bot.suppress-console-output", true); }

    public boolean redisEnabled() { return bool("redis.enabled", false); }

    public String redisHost() { return string("redis.host", "localhost"); }

    public int redisPort() { return integer("redis.port", 6379); }

    public String redisPassword() {
        String value = string("redis.password", "");
        return value.trim().isEmpty() ? null : value;
    }

    public String redisChannel() { return string("redis.channel", "HuHoBotChannel"); }

    public ChatFormat chatFormat() {
        return new ChatFormat(
            string("chat-format.from-game", "[游戏] {message}"),
            string("chat-format.from-group", "[QQ] {name}: {message}"),
            bool("chat-format.post-chat", true),
            string("chat-format.start-with", ""));
    }

    public PlayerEventFormat playerEventFormat() {
        return new PlayerEventFormat(
            bool("player-events.join.enabled", true),
            string("player-events.join.format", "[游戏] {name} 加入了服务器"),
            bool("player-events.quit.enabled", true),
            string("player-events.quit.format", "[游戏] {name} 离开了服务器"),
            bool("player-events.always-forward", false),
            bool("player-events.death.enabled", true),
            string("player-events.death.format", "[游戏] {name} {message}"),
            bool("player-events.death.use-plugin-message", false),
            integer("player-events.broadcast.aggregate-window-seconds", 5),
            integer("player-events.broadcast.aggregate-max-lines", 10));
    }

    /** Bot 维度主动消息每分钟上限（官方：认证 60/分钟，未认证 30/分钟）。 */
    public int botActivePerMinute() { return integer("bot.active-per-minute", 60); }

    public Map<String, String> markdownFiles() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("queryOnline", "online.md");
        Object node = node("markdown");
        if (node instanceof Map) {
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) node).entrySet()) {
                String name = entry.getKey() != null ? entry.getKey().toString().trim() : "";
                if (!name.isEmpty() && entry.getValue() != null) out.put(name, entry.getValue().toString());
            }
        }
        return out;
    }

    public Motd motd() {
        return new Motd(
            string("motd.server-ip", "127.0.0.1"),
            integer("motd.server-port", defaultPort),
            string("motd.api", ""),
            string("motd.text", ""),
            bool("motd.post-img", false),
            bool("motd.use-markdown", false));
    }

    public WhiteList whiteList() {
        return new WhiteList(
            string("whitelist.add-command", "whitelist add {name}"),
            string("whitelist.del-command", "whitelist remove {name}"));
    }

    public List<String> filterRegexList() { return stringList("filter-regex"); }

    public AdminMode adminMode() {
        AdminMode mode = AdminMode.from(string("admin.mode", "both"));
        return mode != null ? mode : AdminMode.BOTH;
    }

    public List<String> adminOpenIds() { return stringList("admin.openids"); }

    public boolean fullForwardingByDefault() { return bool("features.full-amount", false); }

    public Map<String, Boolean> commandSwitches() {
        Map<String, Boolean> out = new LinkedHashMap<>();
        Object node = node("commands");
        if (!(node instanceof Map)) return out;
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) node).entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object value = entry.getValue();
            boolean enabled;
            if (value instanceof Boolean) enabled = (Boolean) value;
            else {
                Boolean parsed = parseBooleanStrict(value == null ? null : value.toString());
                enabled = parsed != null ? parsed : true;
            }
            out.put(key, enabled);
        }
        return out;
    }

    public String auditBaseUrl() {
        String value = string("audit.base-url", "");
        return value.trim().isEmpty() ? null : value;
    }

    public String auditApiKey() {
        String value = string("audit.api-key", "");
        return value.trim().isEmpty() ? null : value;
    }

    public String auditModel() {
        String value = string("audit.model", "");
        return value.trim().isEmpty() ? null : value;
    }

    public List<CustomCommandDetail> customCommands() {
        List<CustomCommandDetail> out = new ArrayList<>();
        Object node = node("custom-commands");
        if (!(node instanceof List)) return out;
        for (Object raw : (List<?>) node) {
            if (!(raw instanceof Map)) continue;
            Map<?, ?> map = (Map<?, ?>) raw;
            Object keyObj = map.get("key");
            String key = keyObj != null ? keyObj.toString().trim() : "";
            Object commandObj = map.get("command");
            String command = commandObj != null ? commandObj.toString().trim() : "";
            Object permissionObj = map.get("permission");
            int permission = 0;
            if (permissionObj != null) {
                try { permission = Integer.parseInt(permissionObj.toString().trim()); } catch (NumberFormatException ignored) { }
            }
            if (key.isEmpty() || command.isEmpty()) {
                logger.accept("忽略缺少 key 或 command 的自定义命令配置: " + map);
                continue;
            }
            out.add(new CustomCommandDetail(key, command, permission));
        }
        return out;
    }

    private String string(String path, String def) {
        Object value = node(path);
        return value != null ? value.toString() : def;
    }

    private boolean bool(String path, boolean def) {
        Object value = node(path);
        if (value instanceof Boolean) return (Boolean) value;
        if (value instanceof Number) return ((Number) value).intValue() != 0;
        if (value instanceof String) {
            Boolean parsed = parseBooleanStrict((String) value);
            return parsed != null ? parsed : def;
        }
        return def;
    }

    private int integer(String path, int def) {
        Object value = node(path);
        if (value instanceof Number) return ((Number) value).intValue();
        if (value instanceof String) {
            try { return Integer.parseInt((String) value); } catch (NumberFormatException ignored) { }
        }
        return def;
    }

    private List<String> stringList(String path) {
        List<String> out = new ArrayList<>();
        Object value = node(path);
        if (value instanceof Iterable) {
            for (Object item : (Iterable<?>) value) {
                if (item != null) out.add(item.toString());
            }
        }
        return out;
    }

    private Object node(String path) {
        Object current = values;
        for (String part : path.split("\\.")) {
            if (!(current instanceof Map)) return null;
            current = ((Map<?, ?>) current).get(part);
            if (current == null) return null;
        }
        return current;
    }

    private Map<String, Object> normalizeMap(Map<?, ?> source) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            String key = String.valueOf(entry.getKey());
            Object value = entry.getValue();
            if (value instanceof Map) out.put(key, normalizeMap((Map<?, ?>) value));
            else if (value instanceof List) {
                List<Object> list = new ArrayList<>();
                for (Object item : (List<?>) value) {
                    list.add(item instanceof Map ? normalizeMap((Map<?, ?>) item) : item);
                }
                out.put(key, list);
            } else out.put(key, value);
        }
        return out;
    }

    private static Boolean parseBooleanStrict(String value) {
        if (value == null) return null;
        if ("true".equalsIgnoreCase(value)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(value)) return Boolean.FALSE;
        return null;
    }
}
