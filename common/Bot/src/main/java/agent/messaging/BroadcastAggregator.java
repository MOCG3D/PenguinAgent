package agent.messaging;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 进退服/死亡播报聚合器。
 *
 * 官方消息发送限制要求：一次性要发送多条消息时，在消息字数限额之内
 * 归于同一条消息发送，避免主动消息额度消耗过快、触发风控。
 *
 * 窗口内的 join/quit/death 播报先入缓冲区，窗口到期（或达到最大行数）时
 * 合并成一条 Markdown 统一发送。窗口 <=0 时退化为逐条即时发送。
 */
public final class BroadcastAggregator {

    /** 一条待播报条目：kind 仅用于日志，line 为已格式化好的 Markdown 行。 */
    public static final class Entry {
        public final String kind;
        public final String line;

        public Entry(String kind, String line) {
            this.kind = kind;
            this.line = line;
        }
    }

    private static final ScheduledExecutorService SCHEDULER =
        Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "HuHoBot-BroadcastAggregator");
            t.setDaemon(true);
            return t;
        });

    private static final Object LOCK = new Object();
    private static final List<Entry> BUFFER = new ArrayList<>();
    private static ScheduledFuture<?> pending;

    private BroadcastAggregator() { }

    /**
     * 入队一条播报。windowSeconds <=0 时立即逐条发送；否则缓冲等待窗口冲刷。
     * maxLines：缓冲达到该行数立即冲刷，避免单条消息超长。
     */
    public static void enqueue(agent.HuHoBot plugin, String kind, String line,
                               int windowSeconds, int maxLines) {
        if (line == null || line.trim().isEmpty()) return;
        if (windowSeconds <= 0) {
            agent.QClient.sendTextToGroups(line, "发送玩家" + kindLabel(kind) + "播报");
            return;
        }
        boolean flushNow = false;
        List<Entry> batch = null;
        synchronized (LOCK) {
            BUFFER.add(new Entry(kind, line));
            int cap = Math.max(maxLines, 2);
            if (BUFFER.size() >= cap) {
                flushNow = true;
            } else if (pending == null) {
                long delay = Math.min(Math.max(windowSeconds, 1), 60);
                pending = SCHEDULER.schedule(BroadcastAggregator::scheduledFlush, delay, TimeUnit.SECONDS);
            }
            if (flushNow) {
                batch = new ArrayList<>(BUFFER);
                BUFFER.clear();
                cancelPendingLocked();
            }
        }
        if (flushNow && batch != null && plugin != null) {
            sendBatch(plugin, batch);
        }
    }

    private static void scheduledFlush() {
        List<Entry> batch;
        synchronized (LOCK) {
            if (BUFFER.isEmpty()) {
                pending = null;
                return;
            }
            batch = new ArrayList<>(BUFFER);
            BUFFER.clear();
            cancelPendingLocked();
        }
        try {
            agent.HuHoBot plugin = agent.provider.BotShared.getPlugin();
            if (plugin != null) sendBatch(plugin, batch);
        } catch (Throwable ignored) {
            // 插件已禁用等场景：丢弃本批，避免异常打爆调度线程
        }
    }

    private static void cancelPendingLocked() {
        if (pending != null) {
            pending.cancel(false);
            pending = null;
        }
    }

    private static void sendBatch(agent.HuHoBot plugin, List<Entry> batch) {
        if (batch == null || batch.isEmpty()) return;
        StringBuilder sb = new StringBuilder("# 服务器动态\n");
        for (Entry e : batch) {
            String line = e.line == null ? "" : e.line.trim();
            if (line.isEmpty()) continue;
            if (sb.length() > "# 服务器动态\n".length()) sb.append('\n');
            sb.append(line);
        }
        if (sb.length() <= "# 服务器动态\n".length()) return;
        // 官方单条消息有字数限额；保险起见超长时按行拆分兜底
        String content = sb.toString();
        if (content.length() <= 3000) {
            agent.QClient.sendTextToGroups(content, "发送聚合播报");
            return;
        }
        StringBuilder part = new StringBuilder("# 服务器动态\n");
        for (Entry e : batch) {
            String line = e.line == null ? "" : e.line.trim();
            if (line.isEmpty()) continue;
            if (part.length() + line.length() + 1 > 3000) {
                agent.QClient.sendTextToGroups(part.toString(), "发送聚合播报");
                part = new StringBuilder("# 服务器动态\n");
            }
            if (part.length() > "# 服务器动态\n".length()) part.append('\n');
            part.append(line);
        }
        if (part.length() > "# 服务器动态\n".length()) {
            agent.QClient.sendTextToGroups(part.toString(), "发送聚合播报");
        }
    }

    private static String kindLabel(String kind) {
        if (kind == null) return "动态";
        switch (kind) {
            case "join": return "进服";
            case "quit": return "退服";
            case "death": return "死亡";
            default: return "动态";
        }
    }
}
