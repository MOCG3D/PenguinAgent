package agent.messaging;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import kotlin.Pair;

/**
 * Bounded, process-local group passive-reply accounting（Java 手写版）。
 * The 2026-11-17 API change gives group messages a fixed 60-minute lifetime;
 * the quota remains 5 unless the developer is the group's owner/admin (then 50).
 */
public class PassiveReplyLedger {
    public static final long TTL_MS = 60 * 60_000L;

    private static final int DEFAULT_MAX_GROUPS = 512;
    private static final int DEFAULT_MAX_MESSAGES_PER_GROUP = 32;

    private final java.util.function.LongSupplier clock;
    private final int maxGroups;
    private final int maxMessagesPerGroup;
    private final LinkedHashMap<String, LinkedHashMap<String, Window>> groups = new LinkedHashMap<>();

    private static final class Window {
        final long arrivedAt;
        int sequence;

        Window(long arrivedAt) {
            this.arrivedAt = arrivedAt;
            this.sequence = 0;
        }
    }

    public PassiveReplyLedger() {
        this(() -> System.nanoTime() / 1_000_000L, DEFAULT_MAX_GROUPS, DEFAULT_MAX_MESSAGES_PER_GROUP);
    }

    public PassiveReplyLedger(java.util.function.LongSupplier clock) {
        this(clock, DEFAULT_MAX_GROUPS, DEFAULT_MAX_MESSAGES_PER_GROUP);
    }

    public PassiveReplyLedger(java.util.function.LongSupplier clock, int maxGroups, int maxMessagesPerGroup) {
        this.clock = clock != null ? clock : () -> System.nanoTime() / 1_000_000L;
        this.maxGroups = maxGroups;
        this.maxMessagesPerGroup = maxMessagesPerGroup;
    }

    public synchronized void note(String group, String messageId) {
        if (group == null || group.trim().isEmpty() || messageId == null || messageId.trim().isEmpty()) return;
        long now = clock.getAsLong();
        prune(now);
        LinkedHashMap<String, Window> messages = groups.get(group);
        if (messages == null) {
            messages = new LinkedHashMap<>();
            groups.put(group, messages);
        }
        if (!messages.containsKey(messageId)) messages.put(messageId, new Window(now));
        int perGroupLimit = Math.max(maxMessagesPerGroup, 1);
        while (messages.size() > perGroupLimit) {
            Iterator<String> it = messages.keySet().iterator();
            if (it.hasNext()) { it.next(); it.remove(); } else break;
        }
        int groupLimit = Math.max(maxGroups, 1);
        while (groups.size() > groupLimit) {
            Iterator<String> it = groups.keySet().iterator();
            if (it.hasNext()) { it.next(); it.remove(); } else break;
        }
    }

    /** 取一个可用的被动回复名额，返回 messageId 与递增序号；无可用时返回 null。 */
    public synchronized Pair<String, Integer> take(String group, int maximum, String messageId) {
        long now = clock.getAsLong();
        LinkedHashMap<String, Window> messages = groups.get(group);
        if (messages == null) return null;
        int quota = Math.min(Math.max(maximum, 1), 50);
        Map.Entry<String, Window> candidate = null;
        if (messageId == null) {
            // 倒序找最新的可用窗口（LinkedHashMap 无反向迭代，这里线性扫描保留最后一个可用的）
            for (Map.Entry<String, Window> entry : messages.entrySet()) {
                Window window = entry.getValue();
                if (now - window.arrivedAt < TTL_MS && window.sequence < quota) candidate = entry;
            }
        } else {
            for (Map.Entry<String, Window> entry : messages.entrySet()) {
                if (entry.getKey().equals(messageId)
                    && now - entry.getValue().arrivedAt < TTL_MS
                    && entry.getValue().sequence < quota) {
                    candidate = entry;
                    break;
                }
            }
        }
        if (candidate == null) {
            prune(now);
            return null;
        }
        candidate.getValue().sequence++;
        return new Pair<>(candidate.getKey(), candidate.getValue().sequence);
    }

    public synchronized Pair<String, Integer> take(String group, int maximum) {
        return take(group, maximum, null);
    }

    public synchronized void clear() { groups.clear(); }

    private void prune(long now) {
        for (LinkedHashMap<String, Window> messages : groups.values()) {
            Iterator<Map.Entry<String, Window>> it = messages.entrySet().iterator();
            while (it.hasNext()) {
                if (now - it.next().getValue().arrivedAt >= TTL_MS) it.remove();
            }
        }
        Iterator<Map.Entry<String, LinkedHashMap<String, Window>>> groupIt = groups.entrySet().iterator();
        while (groupIt.hasNext()) {
            if (groupIt.next().getValue().isEmpty()) groupIt.remove();
        }
    }
}
