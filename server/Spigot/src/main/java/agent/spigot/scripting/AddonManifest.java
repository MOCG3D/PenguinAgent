package agent.spigot.scripting;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code metadata.yaml}，学 AstrBot 的插件元数据声明。只解析顶层的
 * {@code key: value}，不引入 YAML 库：
 *
 * <pre>
 * name: onebot
 * version: 1.0.0
 * author: HuHoBot
 * description: OneBot v11 正向 WebSocket
 * entry: main.lua        # 可省略，默认按 main.js / main.lua / Main.java 找
 * </pre>
 *
 * 缺省时：名字与作者用目录名，版本 1.0.0，描述为空。
 */
public final class AddonManifest {

    private final String name;
    private final String version;
    private final String author;
    private final String description;
    private final String entry;
    private final String apiVersion;
    private final String source;

    private AddonManifest(String name, String version, String author, String description, String entry) {
        this(name, version, author, description, entry, null, "none");
    }

    AddonManifest(String name, String version, String author, String description,
                  String entry, String apiVersion, String source) {
        this.name = name;
        this.version = version;
        this.author = author;
        this.description = description;
        this.entry = entry;
        this.apiVersion = apiVersion;
        this.source = source;
    }

    public String name() { return name; }

    public String version() { return version; }

    public String author() { return author; }

    public String description() { return description; }

    /** 入口文件名，没有声明时返回 null。 */
    public String entry() { return entry; }

    /**
     * 读目录下的元数据，兼容从扩展最初出现到今天的全部包名与格式：
     * <ol>
     *   <li>metadata.yaml / metadata.yml —— 本分支现行格式（简单键值）</li>
     *   <li>addon.yaml / addon.yml —— 早期社区别名</li>
     *   <li>addon.json —— JSON 元数据（部分第三方发布格式）</li>
     *   <li>package.json —— DSH 式 npm 包（main = 入口，name/version/author/description）</li>
     *   <li>plugin.yml —— 旧 Bukkit 发行版包名（name/version/author/description/main）</li>
     * </ol>
     * 解析失败一律回退默认值，插件照常加载；读取到的 api-version 供调用方协商。
     */
    public static AddonManifest from(File dir) {
        Map<String, String> values = new LinkedHashMap<>();
        String source = readSimpleYaml(dir, "metadata.yaml", values)
                || readSimpleYaml(dir, "metadata.yml", values)
                || readSimpleYaml(dir, "addon.yaml", values)
                || readSimpleYaml(dir, "addon.yml", values)
                ? "yaml"
                : readJsonManifest(dir, "addon.json", values)
                || readJsonManifest(dir, "package.json", values)
                || readPluginYmlManifest(dir, values) ? "structured" : "none";
        // 键名别名归一：老包名扩展常用 main/plugin_main/plugin-main 指代入口，
        // api-version/apiVersion/apiversion 指代 API 版本。
        if (!values.containsKey("entry")) {
            String entry = firstNonBlank(values.remove("main"), values.remove("plugin_main"),
                values.remove("plugin-main"), values.remove("script"));
            if (entry != null) values.put("entry", entry);
        }
        if (!values.containsKey("api-version")) {
            String api = firstNonBlank(values.remove("apiVersion"), values.remove("apiversion"),
                values.remove("api_version"));
            if (api != null) values.put("api-version", api);
        }
        values.put("_source", source);
        String dirName = dir.getName();
        return new AddonManifest(
                orDefault(values.get("name"), dirName),
                orDefault(values.get("version"), "1.0.0"),
                orDefault(values.get("author"), dirName),
                orDefault(values.get("description"), ""),
                emptyToNull(values.get("entry")),
                emptyToNull(values.get("api-version")),
                values.getOrDefault("_source", "none"));
    }

    /** 扩展声明的 API 版本（未声明返回 null；调用方按"能跑就跑"兼容，不因版本拒绝加载）。 */
    public String apiVersion() { return apiVersion; }

    /** 元数据来源（metadata.yaml/addon.json/package.json/plugin.yml/none），诊断用。 */
    public String source() { return source; }

    private static boolean readSimpleYaml(File dir, String fileName, Map<String, String> values) {
        File file = new File(dir, fileName);
        if (!file.isFile()) return false;
        try {
            List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                int colon = trimmed.indexOf(':');
                if (colon <= 0) continue;
                String key = trimmed.substring(0, colon).trim();
                String value = unquote(trimmed.substring(colon + 1).trim());
                if (!key.isEmpty() && !values.containsKey(key)) values.put(key, value);
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** JSON 元数据（addon.json / package.json），只取顶层标量字段。 */
    private static boolean readJsonManifest(File dir, String fileName, Map<String, String> values) {
        File file = new File(dir, fileName);
        if (!file.isFile()) return false;
        try {
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            com.alibaba.fastjson.JSONObject json = com.alibaba.fastjson.JSON.parseObject(text);
            if (json == null) return false;
            for (String key : new String[]{"name", "version", "author", "description",
                "entry", "main", "plugin_main", "script", "api-version", "apiVersion"}) {
                Object v = json.get(key);
                if (v != null && !values.containsKey(key)) values.put(key, String.valueOf(v));
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    /** 旧 Bukkit 发行版包名 plugin.yml（name/version/author/description/main）。 */
    private static boolean readPluginYmlManifest(File dir, Map<String, String> values) {
        return readSimpleYaml(dir, "plugin.yml", values);
    }

    private static String firstNonBlank(String... candidates) {
        for (String c : candidates) {
            if (c != null && !c.trim().isEmpty()) return c.trim();
        }
        return null;
    }

    private static String unquote(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isEmpty() ? fallback : value;
    }

    private static String emptyToNull(String value) {
        return value == null || value.isEmpty() ? null : value;
    }
}
