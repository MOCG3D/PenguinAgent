package agent.state;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 群命令使用量统计（内存计数 + 定期落盘由调用方决定）。
 * 用于指令面板「按使用量排序」：某群内命令使用次数达到阈值时，
 * 面板按使用次数降序排列（使用量不足的群保持默认排版）。
 */
public final class CommandUsageTracker {
    /** 使用量排序生效阈值：群内累计使用达到该值才切换为按使用量排序。 */
    public static final int SORT_THRESHOLD = 10;

    private static final Map<String, Map<String, AtomicLong>> USAGE = new ConcurrentHashMap<>();
    private static final int MAX_GROUPS = 256;
    private static final int MAX_CMDS_PER_GROUP = 64;

    private CommandUsageTracker() { }

    /** 记录一次命令使用（群 openid + 命令名）。 */
    public static void record(String groupOpenId, String command) {
        if (groupOpenId == null || groupOpenId.trim().isEmpty()
            || command == null || command.trim().isEmpty()) return;
        Map<String, AtomicLong> cmds = USAGE.computeIfAbsent(groupOpenId,
            k -> new ConcurrentHashMap<>());
        if (cmds.size() >= MAX_CMDS_PER_GROUP && !cmds.containsKey(command.trim())) return;
        AtomicLong total = cmds.computeIfAbsent(command.trim(), k -> new AtomicLong());
        long now = total.incrementAndGet();
        if (now == 1 && USAGE.size() > MAX_GROUPS) {
            // 粗略限组数：超限时清掉最旧的一组（简单 LRU 近似）
            String oldest = null;
            for (String g : USAGE.keySet()) { oldest = g; break; }
            if (oldest != null) USAGE.remove(oldest);
        }
    }

    /** 该群累计使用总数。 */
    public static long totalFor(String groupOpenId) {
        Map<String, AtomicLong> cmds = USAGE.get(groupOpenId);
        if (cmds == null) return 0;
        long sum = 0;
        for (AtomicLong v : cmds.values()) sum += v.get();
        return sum;
    }

    /** 该群每条命令的使用次数快照（降序）。 */
    public static Map<String, Long> usageSnapshot(String groupOpenId) {
        Map<String, AtomicLong> cmds = USAGE.get(groupOpenId);
        Map<String, Long> out = new LinkedHashMap<>();
        if (cmds == null) return out;
        for (Map.Entry<String, AtomicLong> e : cmds.entrySet()) {
            out.put(e.getKey(), e.getValue().get());
        }
        return out;
    }

    /** 是否应对该群启用使用量排序。 */
    public static boolean shouldSortByUsage(String groupOpenId) {
        return totalFor(groupOpenId) >= SORT_THRESHOLD;
    }

    /** 恢复（从持久化加载；由调用方在启动/重载时调用）。 */
    public static void restore(String groupOpenId, Map<String, Long> counts) {
        if (counts == null || counts.isEmpty()) return;
        Map<String, AtomicLong> cmds = USAGE.computeIfAbsent(groupOpenId,
            k -> new ConcurrentHashMap<>());
        for (Map.Entry<String, Long> e : counts.entrySet()) {
            cmds.computeIfAbsent(e.getKey(), k -> new AtomicLong()).set(e.getValue() == null ? 0 : e.getValue());
        }
    }
}
