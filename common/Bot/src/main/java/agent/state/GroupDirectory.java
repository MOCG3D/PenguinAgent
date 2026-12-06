package agent.state;

import agent.provider.BotShared;
import java.io.BufferedWriter;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * QQ 群 OpenID → 群名称缓存，持久化到插件 data/group-names.dat。
 *
 * 群名称仅用于 WebUI 展示，OpenID 仍是唯一标识；查询失败时保留上次结果。
 */
public final class GroupDirectory {
    private static final long CACHE_TTL_MILLIS = 30L * 60 * 1000;

    private static final class CachedEntry {
        final String name;
        final long fetchedAt;

        CachedEntry(String name, long fetchedAt) {
            this.name = name;
            this.fetchedAt = fetchedAt;
        }
    }

    private static final Map<String, CachedEntry> ENTRIES = new ConcurrentHashMap<>();

    private GroupDirectory() { }

    private static File getDataFile() {
        agent.HuHoBot plugin;
        try {
            plugin = BotShared.INSTANCE.getPlugin();
        } catch (Exception e) {
            return null;
        }
        try {
            File dir = plugin.getDataDirectory();
            return dir == null ? null : new File(dir, "group-names.dat");
        } catch (Exception e) {
            return null;
        }
    }

    public static void load() {
        File file = getDataFile();
        if (file == null || !file.exists()) return;
        try {
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                String[] parts = line.split("\t", 3);
                if (parts.length == 3) {
                    long at = 0;
                    try {
                        at = Long.parseLong(parts[2]);
                    } catch (NumberFormatException ignored) { }
                    ENTRIES.put(parts[0], new CachedEntry(parts[1], at));
                }
            }
        } catch (Exception ignored) { }
    }

    public static void save() {
        File file = getDataFile();
        if (file == null) return;
        try {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            try (BufferedWriter writer = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
                for (Map.Entry<String, CachedEntry> e : ENTRIES.entrySet()) {
                    writer.write(e.getKey() + "\t" + e.getValue().name + "\t" + e.getValue().fetchedAt);
                    writer.newLine();
                }
            }
        } catch (Exception ignored) { }
    }

    public static void put(String openId, String name) {
        if (openId.trim().isEmpty() || name.trim().isEmpty()) return;
        ENTRIES.put(openId, new CachedEntry(name, System.currentTimeMillis()));
    }

    /** 新增群时清掉旧名称，等待下次刷新重新获取。 */
    public static void markAdded(String openId) {
        ENTRIES.remove(openId);
        save();
    }

    public static String nameOf(String openId) {
        CachedEntry e = ENTRIES.get(openId);
        return e == null ? null : e.name;
    }

    public static Map<String, String> snapshot() {
        Map<String, String> out = new HashMap<>();
        for (Map.Entry<String, CachedEntry> e : ENTRIES.entrySet()) out.put(e.getKey(), e.getValue().name);
        return out;
    }

    public static boolean isStale(String openId) {
        CachedEntry e = ENTRIES.get(openId);
        if (e == null) return true;
        return System.currentTimeMillis() - e.fetchedAt >= CACHE_TTL_MILLIS;
    }

    public static Set<String> knownOpenIds() {
        return new LinkedHashSet<>(ENTRIES.keySet());
    }
}
