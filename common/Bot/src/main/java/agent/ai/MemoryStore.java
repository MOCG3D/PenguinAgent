package agent.ai;

import agent.provider.BotShared;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * AI 长期记忆（按群存储，YAML 行格式持久化，适配面板服——不依赖数据库）。
 *
 * 文件位置：data/agent-memory 目录，每个群一个 YAML 文件。
 * 用户可在 QQ 群里用「记忆」命令分页查看、「记忆删除」削减；AI 通过
 * save_memory / recall_memory 工具随时写入和调取远古记忆。
 *
 * 文件格式（YAML 子集，零依赖手写解析）：
 *   - 第一行：条目文本（转义后）
 */
public final class MemoryStore {
    /** 一条记忆（原 Kotlin data class，component1/2 支持解构）。 */
    public static final class Entry {
        public final String text;
        public final long at;

        public Entry(String text, long at) {
            this.text = text;
            this.at = at;
        }

        public String getText() { return text; }
        public long getAt() { return at; }
        public String component1() { return text; }
        public long component2() { return at; }
    }

    private static final Map<String, List<Entry>> CACHE = new ConcurrentHashMap<>();
    private static final Object LOCK = new Object();

    private MemoryStore() { }

    private static int maxItems() {
        try {
            int v = BotShared.getPlugin().getAgentMemoryMaxItems();
            return Math.max(10, Math.min(v, 2000));
        } catch (Throwable t) {
            return 200;
        }
    }

    public static File file(String groupId) {
        File dataDir = BotShared.getPlugin().getDataDirectory();
        File dir = dataDir != null ? new File(dataDir, "agent-memory") : new File("agent-memory");
        if (!dir.isDirectory()) dir.mkdirs();
        String safe = groupId.replaceAll("[^A-Za-z0-9_-]", "_");
        return new File(dir, safe + ".yml");
    }

    public static List<Entry> list(String groupId) {
        synchronized (LOCK) {
            List<Entry> existing = CACHE.get(groupId);
            if (existing != null) return existing;
            List<Entry> loaded = new ArrayList<>(load(groupId));
            CACHE.put(groupId, loaded);
            return loaded;
        }
    }

    public static boolean add(String groupId, String text) {
        String clean = text.trim();
        if (clean.isEmpty()) return false;
        synchronized (LOCK) {
            List<Entry> items = list(groupId);
            for (Entry e : items) {
                if (e.text.equals(clean)) return false;
            }
            items.add(new Entry(clean.length() > 500 ? clean.substring(0, 500) : clean, System.currentTimeMillis()));
            int max = maxItems();
            while (items.size() > max) items.remove(0);
            save(groupId);
            return true;
        }
    }

    public static boolean removeAt(String groupId, int index1Based) {
        synchronized (LOCK) {
            List<Entry> items = list(groupId);
            int idx = index1Based - 1;
            if (idx < 0 || idx >= items.size()) return false;
            items.remove(idx);
            save(groupId);
            return true;
        }
    }

    public static void clear(String groupId) {
        synchronized (LOCK) {
            list(groupId).clear();
            save(groupId);
        }
    }

    public static List<Entry> search(String groupId, String keyword) {
        List<Entry> out = new ArrayList<>();
        if (keyword == null || keyword.trim().isEmpty()) return out;
        for (Entry e : list(groupId)) {
            if (e.text.toLowerCase().contains(keyword.toLowerCase())) out.add(e);
        }
        return out;
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "");
    }

    private static String unescape(String s) {
        return s.replace("\\n", "\n").replace("\\\\", "\\");
    }

    private static List<Entry> load(String groupId) {
        try {
            File f = file(groupId);
            if (!f.isFile()) return new ArrayList<>();
            List<Entry> out = new ArrayList<>();
            for (String line : Files.readAllLines(f.toPath(), StandardCharsets.UTF_8)) {
                String t = line.trim();
                if (t.startsWith("-")) {
                    String body = t.startsWith("- ") ? t.substring(2).trim() : t.substring(1).trim();
                    if (!body.isEmpty()) {
                        int sep = body.lastIndexOf('|');
                        long at = 0;
                        String text;
                        if (sep > 0) {
                            try {
                                at = Long.parseLong(body.substring(sep + 1));
                            } catch (NumberFormatException ignored) {
                                at = 0;
                            }
                            text = unescape(body.substring(0, sep));
                        } else {
                            text = unescape(body);
                        }
                        if (!text.trim().isEmpty()) out.add(new Entry(text, at));
                    }
                }
            }
            return out;
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    private static void save(String groupId) {
        try {
            StringBuilder sb = new StringBuilder("# HuHoBot AI 记忆（每行一条；文本|时间戳）\n");
            for (Entry e : list(groupId)) {
                sb.append("- ").append(escape(e.text)).append('|').append(e.at).append('\n');
            }
            Files.write(file(groupId).toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) { }
    }
}
