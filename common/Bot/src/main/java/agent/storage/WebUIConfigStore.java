package agent.storage;

import agent.HuHoBot;
import agent.provider.BotShared;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.locks.ReentrantLock;

/**
 * WebUI 配置统一存储。
 *
 * 后端由配置文件的 {@code storage.type} 决定：
 * <ul>
 *   <li>{@code sqlite}：优先写入/读取 SQLite {@code kv_sections} 表（{@code agent-webui} section）；</li>
 *   <li>其它值：写入/读取数据目录下的 {@code agent-webui.properties} 文件。</li>
 * </ul>
 *
 * 思考等级、联网搜索、计费地址等用户在 WebUI 修改的配置，统一持久化到这里，
 * 不再独立写 {@code data/agent-webui.json}，避免配置分散在多处。
 */
public final class WebUIConfigStore {
    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final String SECTION = "agent-webui";
    private static final String PROPS_FILE_NAME = "agent-webui.properties";

    private WebUIConfigStore() { }

    /** 数据目录。 */
    private static File dataDir() {
        agent.HuHoBot plugin = BotShared.getPluginOrNull();
        if (plugin == null) return null;
        java.io.File dd = plugin.getDataDirectory();
        return dd == null ? null : dd;
    }

    /** 当前是否启用 SQLite 后端。 */
    public static boolean useSqlite() {
        agent.HuHoBot plugin = BotShared.getPluginOrNull();
        if (plugin == null) return false;
        String t = plugin.getStorageType();
        return t != null && "sqlite".equalsIgnoreCase(t);
    }

    /** 读取全部 WebUI 配置。 */
    public static Map<String, String> readAll() {
        LOCK.lock();
        try {
            if (useSqlite()) {
                return SqliteStateStore.readSection(SECTION);
            }
            return readPropertiesFile();
        } finally {
            LOCK.unlock();
        }
    }

    /** 批量写入全部 WebUI 配置。 */
    public static boolean writeAll(Map<String, String> values) {
        LOCK.lock();
        try {
            if (useSqlite()) {
                return SqliteStateStore.writeSection(SECTION, values);
            }
            return writePropertiesFile(values);
        } finally {
            LOCK.unlock();
        }
    }

    /** 读取单个键。 */
    public static String get(String key) {
        return readAll().getOrDefault(key, "");
    }

    /** 写入单个键（会重写全部 section）。 */
    public static boolean put(String key, String value) {
        Map<String, String> all = readAll();
        all.put(key, value == null ? "" : value);
        return writeAll(all);
    }

    // ---------------- 文件后端 ----------------

    private static Map<String, String> readPropertiesFile() {
        File f = propsFile();
        Map<String, String> out = new LinkedHashMap<>();
        if (f == null || !f.isFile()) return out;
        try (InputStream in = new FileInputStream(f)) {
            Properties p = new Properties();
            p.load(in);
            for (String name : p.stringPropertyNames()) {
                out.put(name, p.getProperty(name));
            }
        } catch (Throwable ignored) { }
        return out;
    }

    private static boolean writePropertiesFile(Map<String, String> values) {
        File f = propsFile();
        if (f == null) return false;
        try {
            if (f.getParentFile() != null) f.getParentFile().mkdirs();
            Properties p = new Properties();
            for (Map.Entry<String, String> e : values.entrySet()) {
                p.setProperty(e.getKey(), e.getValue());
            }
            try (OutputStream out = new FileOutputStream(f)) {
                p.store(out, "HuHoBot WebUI configuration");
            }
            return true;
        } catch (Throwable ignored) { return false; }
    }

    private static File propsFile() {
        File d = dataDir();
        return d == null ? null : new File(d, PROPS_FILE_NAME);
    }

    // ---------------- 便捷访问器 ----------------

    public static String thinkLevel() { return get("think.level"); }
    public static boolean putThinkLevel(String v) { return put("think.level", v); }

    public static String thinkParam() { return get("think.param"); }
    public static boolean putThinkParam(String v) { return put("think.param", v); }

    public static String searchProvider() { return get("search.provider"); }
    public static boolean putSearchProvider(String v) { return put("search.provider", v); }

    public static String searchApiUrl() { return get("search.api.url"); }
    public static boolean putSearchApiUrl(String v) { return put("search.api.url", v); }

    public static String searchApiKey() { return get("search.api.key"); }
    public static boolean putSearchApiKey(String v) { return put("search.api.key", v); }

    public static String billingUrl() { return get("billing.url"); }
    public static boolean putBillingUrl(String v) { return put("billing.url", v); }

    public static String billingCurrency() { return get("billing.currency"); }
    public static boolean putBillingCurrency(String v) { return put("billing.currency", v); }

    public static String usedAmount() { return get("billing.used.amount"); }
    public static boolean putUsedAmount(String v) { return put("billing.used.amount", v); }

    public static String remainingBalance() { return get("billing.remaining.balance"); }
    public static boolean putRemainingBalance(String v) { return put("billing.remaining.balance", v); }
}
