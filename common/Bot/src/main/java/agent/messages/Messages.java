package agent.messages;

import agent.provider.BotShared;
import agent.state.SimpleYaml;
import java.io.File;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 插件消息文案（i18n）（Java 手写版，原 Kotlin object 语义 1:1）。
 *
 * 内置 zh_CN / en_US 两套资源；启动时解压到 translations/（不覆盖用户改动）；
 * 缺键时回退 zh_CN，再缺回退键名本身。
 */
public final class Messages {
    private static final String FALLBACK = "zh_CN";
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z0-9_-]+)}");

    private static volatile String LANGUAGE = FALLBACK;
    private static volatile Map<String, String> PRIMARY = new LinkedHashMap<>();
    private static volatile Map<String, String> FALLBACK_MAP = new LinkedHashMap<>();

    private Messages() { }

    /** 启动/重载时调用。 */
    public static void initialize(String language) {
        String locale = language == null ? "" : language.trim().replace('-', '_');
        String[] parts = locale.split("_");
        String normalized = FALLBACK;
        if (parts.length > 0 && parts[0].matches("[A-Za-z]{2,3}")) {
            StringBuilder sb = new StringBuilder(parts[0].toLowerCase());
            if (parts.length > 1 && parts[1].matches("[A-Za-z]{2}")) {
                sb.append("_").append(parts[1].toUpperCase());
            }
            normalized = sb.toString();
        }
        LANGUAGE = normalized;
        Map<String, String> fb = new LinkedHashMap<>();
        Map<String, String> loaded = loadBundled(FALLBACK);
        if (loaded != null) fb.putAll(loaded);
        Map<String, String> extracted = extractBundledToDisk(FALLBACK);
        if (extracted != null) fb.putAll(extracted);
        FALLBACK_MAP = fb;
        if (LANGUAGE.equals(FALLBACK)) {
            PRIMARY = fb;
        } else {
            Map<String, String> primary = new LinkedHashMap<>();
            Map<String, String> p1 = loadBundled(LANGUAGE);
            if (p1 != null) primary.putAll(p1);
            Map<String, String> p2 = extractBundledToDisk(LANGUAGE);
            if (p2 != null) primary.putAll(p2);
            PRIMARY = primary;
        }
    }

    public static String t(String key, Object... args) {
        Map<String, Object> named = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) named.put(String.valueOf(i), args[i]);
        return named(key, named);
    }

    @SuppressWarnings("unchecked")
    public static String named(String key, Map<String, ? extends Object> args) {
        String text = PRIMARY.get(key);
        if (text == null) text = FALLBACK_MAP.get(key);
        if (text == null) {
            Map<String, String> bundled = loadBundled(FALLBACK);
            if (bundled != null) text = bundled.get(key);
        }
        if (text == null) return key;
        Matcher m = PLACEHOLDER.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String name = m.group(1);
            if (args.containsKey(name) && args.get(name) != null) {
                m.appendReplacement(sb, Matcher.quoteReplacement(String.valueOf(args.get(name))));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group()));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public static String currentLanguage() {
        return LANGUAGE;
    }

    private static InputStream bundledStream(String lang) {
        return Messages.class.getResourceAsStream("/messages/messages_" + lang + ".yml");
    }

    private static Map<String, String> loadBundled(String lang) {
        InputStream stream = bundledStream(lang);
        if (stream == null) return null;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) > 0) out.write(buf, 0, n);
            stream.close();
            return parse(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    /** 解压到插件目录（translations/），便于服主自定义；存在则直接读取磁盘版本。 */
    private static Map<String, String> extractBundledToDisk(String lang) {
        try {
            agent.HuHoBot plugin = BotShared.getPluginOrNull();
            if (plugin == null) return null;
            File dataDir = plugin.getDataDirectory();
            if (dataDir == null) return null;
            File dir = new File(dataDir, "translations");
            File target = new File(dir, "messages_" + lang + ".yml");
            if (!target.isFile()) {
                InputStream stream = bundledStream(lang);
                if (stream == null) return null;
                dir.mkdirs();
                FileOutputStream fos = new FileOutputStream(target);
                byte[] buf = new byte[8192];
                int n;
                while ((n = stream.read(buf)) > 0) fos.write(buf, 0, n);
                fos.close();
                stream.close();
            }
            return parse(new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> parse(String text) {
        Map<String, String> out = new LinkedHashMap<>();
        flatten("", (Map<String, Object>) (Map<?, ?>) SimpleYaml.parse(text), out);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static void flatten(String prefix, Map<String, Object> map, Map<String, String> out) {
        for (Map.Entry<String, Object> e : map.entrySet()) {
            String path = prefix.isEmpty() ? e.getKey() : prefix + "." + e.getKey();
            Object v = e.getValue();
            if (v instanceof Map) {
                flatten(path, (Map<String, Object>) v, out);
            } else if (v instanceof List) {
                StringBuilder sb = new StringBuilder();
                List<Object> list = (List<Object>) v;
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) sb.append('\n');
                    Object item = list.get(i);
                    if (item != null) sb.append(item);
                }
                out.put(path, sb.toString());
            } else {
                out.put(path, v != null ? String.valueOf(v) : "");
            }
        }
    }
}
