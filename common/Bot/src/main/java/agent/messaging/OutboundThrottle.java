package agent.messaging;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 出站消息节流器（按目标串行 + 频控 + 每日额度）。
 *
 * 官方限制（严格按 api-v2 概述）：
 * - 主动消息（群）：Bot 维度 60 条/分钟（认证）/30 条/分钟（未认证）；
 *   单群 20 条/分钟；每日 1000 条/群。
 * - 主动消息（单聊）：Bot 维度 10/qps（认证）/5/qps 且 30 条/分钟（未认证）；
 *   单用户 20 条/分钟；每日 1000 条/用户。
 * - 被动消息不消耗主动额度。
 * - 平台没有剩余额度查询接口，需按发送记录自行推算（自然日滚动）。
 * - 同一群/同一人严格串行排队；不同群/不同人互不阻塞。
 * - 不要在 1 秒内并发大量 sendMessage。
 *
 * 设计：
 * - 每个目标（group/user openid）一条串行 lane（单线程 worker + 队列）。
 * - 主动消息相邻发送保留随机延迟 0.6~1.8 秒；同目标冷却 3 秒。
 * - 被动消息串行但只保留小延迟 0.15~0.4 秒（保回复及时性，不做冷却与计数）。
 * - Bot 维度分钟窗口（可配置，默认 60/分钟，未认证可调 30）滑动计数，超限排队等待窗口重置。
 * - 每日 1000 条/目标 计数，达到即拒绝主动发送（submit 返回 false，调用方降级）。
 */
public final class OutboundThrottle {

    /** 同目标主动消息最小间隔（冷却）。 */
    public static final long ACTIVE_COOLDOWN_MS = 3000L;
    /** 主动消息相邻随机延迟下限。 */
    public static final long ACTIVE_DELAY_MIN_MS = 600L;
    /** 主动消息相邻随机延迟上限。 */
    public static final long ACTIVE_DELAY_MAX_MS = 1800L;
    /** 被动消息相邻随机延迟下限。 */
    public static final long PASSIVE_DELAY_MIN_MS = 150L;
    /** 被动消息相邻随机延迟上限。 */
    public static final long PASSIVE_DELAY_MAX_MS = 400L;
    /** 官方每日主动上限：1000 条/群、1000 条/用户。 */
    public static final int DAILY_ACTIVE_LIMIT = 1000;
    /** Bot 维度分钟窗口默认值（认证水平 60，未认证可调 30）。 */
    public static final int DEFAULT_BOT_PER_MINUTE = 60;
    /** 不可重试的主动额度错误码：单用户每日上限 40034145、单群每日上限 40034146。 */
    public static final String ERR_C2C_DAILY_LIMIT = "40034145";
    public static final String ERR_GROUP_DAILY_LIMIT = "40034146";

    private static final class Lane {
        final LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        volatile long lastSentAt = 0L;
        volatile Thread worker;

        void ensureWorker() {
            if (worker != null && worker.isAlive()) return;
            synchronized (this) {
                if (worker != null && worker.isAlive()) return;
                worker = new Thread(this::run, "HuHoBot-OutboundLane-" + Integer.toHexString(hashCode()));
                worker.setDaemon(true);
                worker.start();
            }
        }

        private void run() {
            while (true) {
                Runnable task;
                try {
                    task = queue.poll(60, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                if (task == null) continue;
                try {
                    task.run();
                } catch (Throwable ignored) {
                    // 单条任务失败不拖垮 lane；退避与日志由调用方负责
                }
                lastSentAt = System.currentTimeMillis();
            }
        }
    }

    /** Bot 维度分钟窗口：窗口起点 + 已发送条数。 */
    private static final Object BOT_WINDOW_LOCK = new Object();
    private static long botWindowStart = System.currentTimeMillis();
    private static int botWindowCount = 0;
    private static volatile int botPerMinute = DEFAULT_BOT_PER_MINUTE;

    /** 每目标自然日主动计数（key = 目标 openid，value = [dayKey, count]）。 */
    private static final ConcurrentMap<String, AtomicLong[]> DAILY_ACTIVE = new ConcurrentHashMap<>();

    private static final ConcurrentMap<String, Lane> LANES = new ConcurrentHashMap<>();

    private OutboundThrottle() { }

    /** 设置 Bot 维度每分钟上限（未认证场景调 30）。 */
    public static void setBotPerMinute(int limit) {
        botPerMinute = Math.max(1, Math.min(limit, 60));
    }

    public static int getBotPerMinute() { return botPerMinute; }

    /**
     * 提交一条出站发送。
     *
     * @param target  群 openid 或用户 openid（lane 键，严格按目标串行）
     * @param passive 是否为被动消息（不计数、不冷却、延迟更小）
     * @param send    实际发送动作（阻塞调用；内部失败退避由调用方处理）
     * @return true=已排队或已发送；false=每日主动额度耗尽，已拒绝（调用方应降级）
     */
    public static boolean submit(String target, boolean passive, Runnable send) {
        return submit(target, passive, send, null);
    }

    /**
     * 带拒绝回调的提交：每日主动额度耗尽时 onRejected 被调用（发送不执行）。
     */
    public static boolean submit(String target, boolean passive, Runnable send, Runnable onRejected) {
        if (target == null || target.trim().isEmpty() || send == null) return false;
        if (!passive) {
            if (!tryConsumeDailyActive(target.trim())) {
                if (onRejected != null) onRejected.run();
                return false;
            }
            awaitBotMinuteWindow();
        }
        Lane lane = LANES.computeIfAbsent(target.trim(), k -> new Lane());
        lane.queue.offer(() -> {
            long wait = pacingDelay(lane.lastSentAt, passive);
            if (wait > 0) {
                try { Thread.sleep(wait); } catch (InterruptedException ignored) { }
            }
            send.run();
        });
        lane.ensureWorker();
        return true;
    }

    /**
     * 被动/主动在发送时才确定的变体（广播场景：attachPassive 之后才知道是否拿到被动槽位）。
     * probe 在 lane 工作线程内、发送前一刻执行。
     */
    public static void submitAuto(String target, java.util.function.BooleanSupplier passiveProbe,
                                  Runnable send, Runnable onRejected) {
        if (target == null || target.trim().isEmpty() || send == null) return;
        Lane lane = LANES.computeIfAbsent(target.trim(), k -> new Lane());
        lane.queue.offer(() -> {
            boolean passive;
            try {
                passive = passiveProbe.getAsBoolean();
            } catch (Throwable t) {
                passive = false;
            }
            if (!passive) {
                if (!tryConsumeDailyActive(target.trim())) {
                    if (onRejected != null) onRejected.run();
                    return;
                }
                awaitBotMinuteWindow();
            }
            long wait = pacingDelay(lane.lastSentAt, passive);
            if (wait > 0) {
                try { Thread.sleep(wait); } catch (InterruptedException ignored) { }
            }
            send.run();
        });
        lane.ensureWorker();
    }

    /** 查询目标今日剩余主动额度（0 = 已耗尽）。 */
    public static int remainingDailyActive(String target) {
        if (target == null || target.trim().isEmpty()) return DAILY_ACTIVE_LIMIT;
        AtomicLong[] slot = DAILY_ACTIVE.get(target.trim());
        if (slot == null) return DAILY_ACTIVE_LIMIT;
        long used = dayKeyMatch(slot[0].get()) ? slot[1].get() : 0;
        return (int) Math.max(0, DAILY_ACTIVE_LIMIT - used);
    }

    /** 官方主动额度错误码（40034145/40034146）命中时强制拉满当日计数，防止重试风暴。 */
    public static void markDailyLimitHit(String target) {
        if (target == null || target.trim().isEmpty()) return;
        AtomicLong[] slot = DAILY_ACTIVE.computeIfAbsent(target.trim(),
            k -> new AtomicLong[]{new AtomicLong(dayKey()), new AtomicLong(0)});
        if (!dayKeyMatch(slot[0].get())) {
            slot[0].set(dayKey());
            slot[1].set(0);
        }
        slot[1].set(DAILY_ACTIVE_LIMIT);
    }

    /** 清空状态（reload / 关闭时）。 */
    public static void reset() {
        LANES.clear();
        DAILY_ACTIVE.clear();
        synchronized (BOT_WINDOW_LOCK) {
            botWindowStart = System.currentTimeMillis();
            botWindowCount = 0;
        }
    }

    // ── 内部 ──

    private static boolean tryConsumeDailyActive(String target) {
        AtomicLong[] slot = DAILY_ACTIVE.computeIfAbsent(target,
            k -> new AtomicLong[]{new AtomicLong(dayKey()), new AtomicLong(0)});
        if (!dayKeyMatch(slot[0].get())) {
            // 自然日滚动：重置计数
            slot[0].set(dayKey());
            slot[1].set(0);
        }
        long used = slot[1].incrementAndGet();
        if (used > DAILY_ACTIVE_LIMIT) {
            // 回退计数并拒绝：达到上限后降级为不发送（被动仍可用）
            slot[1].decrementAndGet();
            return false;
        }
        return true;
    }

    /** Bot 维度分钟窗口节流：超限则阻塞等待到窗口重置（最多 1 分钟）。 */
    private static void awaitBotMinuteWindow() {
        while (true) {
            long sleepMs;
            synchronized (BOT_WINDOW_LOCK) {
                long now = System.currentTimeMillis();
                if (now - botWindowStart >= 60_000L) {
                    botWindowStart = now;
                    botWindowCount = 0;
                }
                if (botWindowCount < botPerMinute) {
                    botWindowCount++;
                    return;
                }
                sleepMs = 60_000L - (now - botWindowStart);
            }
            if (sleepMs > 0) {
                try { Thread.sleep(Math.min(sleepMs + 50, 61_000)); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private static long pacingDelay(long lastSentAt, boolean passive) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        if (passive) {
            long delay = rnd.nextLong(PASSIVE_DELAY_MIN_MS, PASSIVE_DELAY_MAX_MS + 1);
            long since = System.currentTimeMillis() - lastSentAt;
            return Math.max(0, delay - since);
        }
        long since = System.currentTimeMillis() - lastSentAt;
        long cooldown = since < ACTIVE_COOLDOWN_MS ? ACTIVE_COOLDOWN_MS - since : 0;
        long jitter = rnd.nextLong(ACTIVE_DELAY_MIN_MS, ACTIVE_DELAY_MAX_MS + 1);
        return cooldown + jitter;
    }

    /** 自然日 key：本地时区 yyyyDDD。 */
    private static long dayKey() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        return c.get(java.util.Calendar.YEAR) * 1000L + c.get(java.util.Calendar.DAY_OF_YEAR);
    }

    private static boolean dayKeyMatch(long stored) {
        return stored == dayKey();
    }
}
