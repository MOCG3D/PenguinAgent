package agent.chatlog;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * In-memory, bounded recent group chat shared by the chat AI tools（原 KT object 语义 1:1）.
 * Nothing is written to disk; a restart clears it.
 */
public final class GroupChatLog {
    private static final int MAX_PER_GROUP = 200;
    private static final int MAX_GROUPS = 256;
    private static final LinkedHashMap<String, ArrayDeque<Entry>> GROUPS = new LinkedHashMap<>();

    private GroupChatLog() { }

    /** 单条聊天记录（原 KT data class）。 */
    public static final class Entry {
        public final String name;
        public final String text;
        public final long at;

        public Entry(String name, String text, long at) {
            this.name = name;
            this.text = text;
            this.at = at;
        }

        public String getName() { return name; }
        public String getText() { return text; }
        public long getAt() { return at; }
    }

    public static synchronized void record(String groupOpenId, String name, String text) {
        if (groupOpenId == null || groupOpenId.trim().isEmpty() || text == null || text.trim().isEmpty()) return;
        ArrayDeque<Entry> queue = GROUPS.get(groupOpenId);
        if (queue == null) {
            queue = new ArrayDeque<>();
            GROUPS.put(groupOpenId, queue);
        }
        queue.addLast(new Entry(clip(name, 64), clip(text, 1000), System.currentTimeMillis()));
        while (queue.size() > MAX_PER_GROUP) queue.pollFirst();
        while (GROUPS.size() > MAX_GROUPS) {
            Iterator<String> it = GROUPS.keySet().iterator();
            if (it.hasNext()) { it.next(); it.remove(); } else break;
        }
    }

    public static synchronized List<Entry> recent(String groupOpenId, int limit) {
        ArrayDeque<Entry> queue = GROUPS.get(groupOpenId);
        if (queue == null) return new ArrayList<>();
        List<Entry> all = new ArrayList<>(queue);
        int capped = Math.min(Math.max(limit, 1), 50);
        List<Entry> out = new ArrayList<>();
        for (int i = all.size() - 1; i >= 0 && out.size() < capped; i--) out.add(all.get(i));
        return out;
    }

    /** Newest first; case-insensitive substring, bounded so a tool call cannot scan forever. */
    public static synchronized List<Entry> search(String groupOpenId, String keyword, int limit) {
        List<Entry> out = new ArrayList<>();
        if (keyword == null || keyword.trim().isEmpty()) return out;
        String needle = keyword.toLowerCase();
        ArrayDeque<Entry> queue = GROUPS.get(groupOpenId);
        if (queue == null) return out;
        List<Entry> all = new ArrayList<>(queue);
        int capped = Math.min(Math.max(limit, 1), 50);
        for (int i = all.size() - 1; i >= 0 && out.size() < capped; i--) {
            Entry entry = all.get(i);
            if (entry.text.toLowerCase().contains(needle) || entry.name.toLowerCase().contains(needle)) {
                out.add(entry);
            }
        }
        return out;
    }

    public static synchronized void clear() { GROUPS.clear(); }

    public static synchronized int groupCount() { return GROUPS.size(); }

    private static String clip(String value, int maxLength) {
        if (value == null) return "";
        return value.length() > maxLength ? value.substring(0, maxLength) : value;
    }
}
