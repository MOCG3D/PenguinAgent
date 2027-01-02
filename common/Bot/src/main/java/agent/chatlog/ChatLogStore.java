package agent.chatlog;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * 有界内存公开聊天历史（Java 手写版，原 Kotlin object 语义 1:1）。
 * 什么都不持久化：日志留在所有者选择的地方。
 */
public final class ChatLogStore {
    /** 一条公开聊天（display 含称号/后缀等格式化名）。 */
    public static final class Entry {
        public final String name;
        public final String display;
        public final String message;
        public final long at;

        public Entry(String name, String display, String message, long at) {
            this.name = name;
            this.display = display;
            this.message = message;
            this.at = at;
        }

        public String getName() { return name; }
        public String getDisplay() { return display; }
        public String getMessage() { return message; }
        public long getAt() { return at; }
    }

    /** 分页结果（原 Kotlin data class Result）。 */
    public static final class Result {
        public final List<Entry> entries;
        public final int page;
        public final int totalPages;
        public final int totalEntries;

        public Result(List<Entry> entries, int page, int totalPages, int totalEntries) {
            this.entries = entries;
            this.page = page;
            this.totalPages = totalPages;
            this.totalEntries = totalEntries;
        }

        public List<Entry> getEntries() { return entries; }
        public int getPage() { return page; }
        public int getTotalPages() { return totalPages; }
        public int getTotalEntries() { return totalEntries; }
    }

    private static final ArrayDeque<Entry> ENTRIES = new ArrayDeque<>();
    private static volatile int maximum = 300;

    private ChatLogStore() { }

    public static synchronized void configure(int keep) {
        maximum = Math.max(30, Math.min(keep, 5000));
        while (ENTRIES.size() > maximum) ENTRIES.removeFirst();
    }

    /** 公共聊天监听器：Addon 可订阅新聊天（回调在记录线程上，禁止阻塞）。 */
    public interface Listener {
        void onChat(Entry entry);
    }

    private static final java.util.List<Listener> LISTENERS =
        new java.util.concurrent.CopyOnWriteArrayList<>();

    /** 订阅公共聊天（Addon 生态 API；旧代码零影响）。 */
    public static void addListener(Listener listener) {
        if (listener != null && !LISTENERS.contains(listener)) LISTENERS.add(listener);
    }

    public static void removeListener(Listener listener) {
        LISTENERS.remove(listener);
    }

    /** 最近聊天快照（旧→新），供 Addon 只读分析。 */
    public static synchronized List<Entry> snapshot(int limit) {
        List<Entry> all = new ArrayList<>(ENTRIES);
        int from = Math.max(0, all.size() - Math.max(0, limit));
        return new ArrayList<>(all.subList(from, all.size()));
    }

    public static synchronized void record(Entry entry) {
        ENTRIES.addLast(entry);
        while (ENTRIES.size() > maximum) ENTRIES.removeFirst();
        for (Listener listener : LISTENERS) {
            try {
                listener.onChat(entry);
            } catch (Throwable ignored) {
                // Addon 异常隔离：绝不影响聊天主链路
            }
        }
    }

    public static synchronized void clear() {
        ENTRIES.clear();
    }

    public static synchronized int size() {
        return ENTRIES.size();
    }

    /**
     * 最新在前。一条长消息占两个视觉槽，保证一页不变成满墙文字、渲染图可读。
     */
    public static synchronized Result page(String playerFilter, int requestedPage, int pageSize, int maxLength) {
        return pageFiltered(playerFilter == null ? null
            : e -> e.name.equalsIgnoreCase(playerFilter), requestedPage, pageSize, maxLength);
    }

    /**
     * 通用过滤分页：filter 为 null 表示不过滤。
     * 供「聊天记录排除」（排除多玩家）与「聊天记录高级」（正则筛选）复用。
     */
    public static synchronized Result pageFiltered(java.util.function.Predicate<Entry> filter,
                                                   int requestedPage, int pageSize, int maxLength) {
        List<Entry> filtered = new ArrayList<>();
        for (Entry e : ENTRIES) {
            boolean keep;
            try {
                keep = filter == null || filter.test(e);
            } catch (Throwable error) {
                keep = false; // 单条谓词异常不拖垮整次查询
            }
            if (keep) filtered.add(e);
        }
        java.util.Collections.reverse(filtered);
        return paginate(filtered, requestedPage, pageSize, maxLength);
    }

    private static Result paginate(List<Entry> filtered, int requestedPage, int pageSize, int maxLength) {
        if (filtered.isEmpty()) return new Result(new ArrayList<>(), 0, 1, 0);
        List<List<Entry>> pages = new ArrayList<>();
        List<Entry> current = new ArrayList<>();
        int slots = 0;
        for (Entry entry : filtered) {
            int cost = entry.message.length() <= maxLength ? 1 : 2;
            if (!current.isEmpty() && slots + cost > pageSize) {
                pages.add(current);
                current = new ArrayList<>();
                slots = 0;
            }
            current.add(entry);
            slots += cost;
        }
        if (!current.isEmpty()) pages.add(current);
        // 病态的单条消息也恰好属于一页，绝不丢弃。
        int total = Math.max(pages.size(), 1);
        int index = Math.min(Math.max(requestedPage - 1, 0), total - 1);
        List<Entry> pageEntries = index < pages.size() ? pages.get(index) : new ArrayList<>();
        return new Result(pageEntries, index + 1, total, filtered.size());
    }
}
