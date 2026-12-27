package agent.state;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 每群黑名单（AI 工具 + 入站消息过滤共用）。
 * 存储：plugins/HuHoBotPenguin/data/blacklist/<groupOpenid>.txt，每行一个 user_openid。
 * 写入原子替换；读取带缓存。
 */
public final class BlacklistStore {
    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();
    private static final Map<String, Set<String>> CACHE = new ConcurrentHashMap<>();
    private static volatile File baseDir;

    private BlacklistStore() { }

    private static File dir() {
        if (baseDir == null) {
            agent.HuHoBot plugin = agent.provider.BotShared.getPluginOrNull();
            File dataFolder = plugin != null ? plugin.getDataDirectory() : new File("plugins/HuHoBotPenguin");
            baseDir = new File(dataFolder, "data/blacklist");
            if (!baseDir.exists()) baseDir.mkdirs();
        }
        return baseDir;
    }


    private static Object lockFor(String group) {
        return LOCKS.computeIfAbsent(group, k -> new Object());
    }

    private static File fileFor(String group) {
        return new File(dir(), group.replaceAll("[^A-Za-z0-9_-]", "_") + ".txt");
    }

    public static boolean add(String group, String user) {
        if (group == null || user == null || user.trim().isEmpty()) return false;
        String u = user.trim();
        synchronized (lockFor(group)) {
            Set<String> set = CACHE.computeIfAbsent(group, k -> load(group));
            if (!set.add(u)) return false;
            save(group, set);
            return true;
        }
    }

    public static boolean remove(String group, String user) {
        if (group == null || user == null) return false;
        synchronized (lockFor(group)) {
            Set<String> set = CACHE.computeIfAbsent(group, k -> load(group));
            if (!set.remove(user.trim())) return false;
            save(group, set);
            return true;
        }
    }

    public static boolean isBlocked(String group, String user) {
        if (group == null || user == null) return false;
        Set<String> set = CACHE.computeIfAbsent(group, k -> load(group));
        return set.contains(user.trim());
    }

    public static List<String> list(String group) {
        if (group == null) return Collections.emptyList();
        Set<String> set = CACHE.computeIfAbsent(group, k -> load(group));
        List<String> out = new ArrayList<>(set);
        out.sort(Comparator.naturalOrder());
        return out;
    }

    public static void invalidate(String group) {
        if (group != null) CACHE.remove(group);
    }

    private static Set<String> load(String group) {
        File f = fileFor(group);
        Set<String> out = Collections.newSetFromMap(new ConcurrentHashMap<>());
        if (f.isFile()) {
            try {
                for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                    String t = line.trim();
                    if (!t.isEmpty() && !t.startsWith("#")) out.add(t);
                }
            } catch (IOException ignored) { }
        }
        return out;
    }

    private static void save(String group, Set<String> set) {
        try {
            File f = fileFor(group);
            File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
            List<String> lines = new ArrayList<>(set);
            lines.sort(Comparator.naturalOrder());
            Files.write(tmp.toPath(), lines, StandardCharsets.UTF_8);
            Files.move(tmp.toPath(), f.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException ignored) { }
    }
}
