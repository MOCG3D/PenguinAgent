package agent.monitor;

import com.alibaba.fastjson.JSON;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 在线历史采样存储（Java 手写版，原 Kotlin object 语义 1:1）。
 * 进出服立即追加样本，不覆盖峰值；周期采样只做心跳。磁盘写入在单独线程合并进行。
 */
public final class OnlineHistoryStore {
    private static final class Point {
        final long at;
        final int online;

        Point(long at, int online) {
            this.at = at;
            this.online = online;
        }
    }

    private static final ArrayDeque<Point> POINTS = new ArrayDeque<>();
    private static volatile File file = null;
    private static final AtomicBoolean PENDING = new AtomicBoolean();
    private static volatile boolean closed = false;
    private static volatile ExecutorService writer = newWriter();
    private static final long KEEP = 72L * 3600000;
    private static volatile long configureGeneration = 0L;

    private OnlineHistoryStore() { }

    private static ExecutorService newWriter() {
        return Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Agent-History");
            t.setDaemon(true);
            return t;
        });
    }

    /** 同步加载只供确定性单元测试和离线工具使用。 */
    public static synchronized void configure(File dataFolder) {
        File[] setup = beginConfigure(dataFolder);
        if (setup == null) return;
        List<Point> loaded = parse(setup[0]);
        synchronized (OnlineHistoryStore.class) {
            POINTS.clear();
            POINTS.addAll(loaded);
        }
        // The synchronous/offline API promises that legacy migration is complete before return.
        if (setup[1] != null && !POINTS.isEmpty()) save();
    }

    /** 服务端启动/重载使用：磁盘读取与 JSON 解析在历史记录工作线程完成。 */
    public static synchronized void configureAsync(File dataFolder) {
        File[] setup = beginConfigure(dataFolder);
        if (setup == null) return;
        final File source = setup[0];
        final boolean migrate = setup[1] != null;
        final long generation = configureGeneration;
        try {
            writer.execute(() -> {
                List<Point> loaded = parse(source);
                synchronized (OnlineHistoryStore.class) {
                    if (generation != configureGeneration || closed) return;
                    for (Point point : loaded) {
                        boolean exists = false;
                        for (Point p : POINTS) if (p.at == point.at) { exists = true; break; }
                        if (!exists) POINTS.add(point);
                    }
                    List<Point> ordered = new ArrayList<>(POINTS);
                    ordered.sort((a, b) -> Long.compare(a.at, b.at));
                    List<Point> last = ordered.subList(Math.max(0, ordered.size() - 10000), ordered.size());
                    POINTS.clear();
                    POINTS.addAll(last);
                    if (migrate && !POINTS.isEmpty()) writer.execute(OnlineHistoryStore::save);
                }
            });
        } catch (Throwable ignored) { }
    }

    /** 返回 {source, legacy?(非 null 表示需要迁移)}；路径未变时返回 null。 */
    private static File[] beginConfigure(File dataFolder) {
        if (writer.isShutdown()) writer = newWriter();
        closed = false;
        File next = new File(dataFolder, "online-history.json");
        if (file != null && file.getAbsolutePath().equals(next.getAbsolutePath())) return null;
        configureGeneration++;
        synchronized (OnlineHistoryStore.class) {
            POINTS.clear();
            file = next;
        }
        File oldNested = new File(dataFolder, "data/online-history.json");
        File oldRoot = dataFolder.getParentFile() == null ? null : new File(dataFolder.getParentFile(), "online-history.json");
        File source = next;
        if (!next.isFile()) {
            if (oldNested != null && oldNested.isFile()) source = oldNested;
            else if (oldRoot != null && oldRoot.isFile()) source = oldRoot;
        }
        boolean legacy = !source.equals(next) && source.isFile();
        return new File[]{source, legacy ? source : null};
    }

    private static List<Point> parse(File source) {
        if (!source.isFile() || source.length() > 4L * 1024 * 1024) return new ArrayList<>();
        try {
            String text = new String(Files.readAllBytes(source.toPath()), StandardCharsets.UTF_8);
            com.alibaba.fastjson.JSONArray array = JSON.parseArray(text);
            if (array == null) return new ArrayList<>();
            long now = System.currentTimeMillis();
            List<Point> out = new ArrayList<>();
            for (int i = 0; i < array.size(); i++) {
                com.alibaba.fastjson.JSONArray row = array.getJSONArray(i);
                if (row == null || row.size() < 2) continue;
                long at = row.getLongValue(0);
                int online = row.getIntValue(1);
                if (at >= now - KEEP && at <= now + 60000 && online >= 0 && online <= 1000000) {
                    out.add(new Point(at, online));
                }
            }
            out.sort((a, b) -> Long.compare(a.at, b.at));
            List<Point> last = out.subList(Math.max(0, out.size() - 10000), out.size());
            return new ArrayList<>(last);
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    public static synchronized void record(int online) {
        record(online, System.currentTimeMillis());
    }

    public static synchronized void record(int online, long at) {
        if (closed || online < 0) return;
        Point last = POINTS.peekLast();
        // 同人数仅周期心跳，人数变化永不覆写已有采样，连进连退也保留峰值。
        if (last != null && last.online == online && at - last.at < 60000) return;
        long at2 = Math.max(at, (last != null ? last.at : at - 1) + 1);
        POINTS.add(new Point(at2, online));
        while (POINTS.peekFirst() != null && POINTS.peekFirst().at < at - KEEP) POINTS.pollFirst();
        if (POINTS.size() > 10000) compact();
        File f = file;
        if (f != null && PENDING.compareAndSet(false, true)) {
            try {
                writer.execute(() -> {
                    try {
                        save();
                    } finally {
                        PENDING.set(false);
                    }
                });
            } catch (Throwable t) {
                PENDING.set(false);
            }
        }
    }

    private static synchronized void compact() {
        List<Point> all = new ArrayList<>(POINTS);
        List<Point> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i += 8) {
            List<Point> bucket = all.subList(i, Math.min(i + 8, all.size()));
            Point min = bucket.get(0);
            Point max = bucket.get(0);
            for (Point p : bucket) {
                if (p.online < min.online) min = p;
                if (p.online > max.online) max = p;
            }
            List<Point> picked = new ArrayList<>();
            picked.add(bucket.get(0));
            picked.add(min);
            picked.add(max);
            picked.add(bucket.get(bucket.size() - 1));
            picked.sort((a, b) -> Long.compare(a.at, b.at));
            Point prev = null;
            for (Point p : picked) {
                if (p == prev) continue;
                if (prev != null && p.at == prev.at && p.online == prev.online) continue;
                out.add(p);
                prev = p;
            }
        }
        POINTS.clear();
        POINTS.addAll(out);
    }

    public static synchronized List<kotlin.Pair<Long, Integer>> recent() {
        return recent(48);
    }

    /** 返回 (时间戳, 在线人数) 的 kotlin.Pair 列表，保持与 Kotlin 调用方属性访问兼容。 */
    public static synchronized List<kotlin.Pair<Long, Integer>> recent(int hours) {
        long cutoff = System.currentTimeMillis() - Math.min(Math.max(hours, 1), 72) * 3600000L;
        List<kotlin.Pair<Long, Integer>> out = new ArrayList<>();
        for (Point p : POINTS) {
            if (p.at >= cutoff) out.add(new kotlin.Pair<>(p.at, p.online));
        }
        return out;
    }

    private static void save() {
        File target;
        List<long[]> snapshot = new ArrayList<>();
        synchronized (OnlineHistoryStore.class) {
            target = file;
            if (target == null) return;
            for (Point p : POINTS) snapshot.add(new long[]{p.at, p.online});
        }
        try {
            File parent = target.getParentFile();
            if (parent != null) parent.mkdirs();
            java.nio.file.Path tmp = Files.createTempFile(parent.toPath(), "history-", ".tmp");
            try {
                Files.write(tmp, JSON.toJSONString(snapshot).getBytes(StandardCharsets.UTF_8));
                Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (Throwable ignored) { }
    }

    public static void flush() {
        save();
    }

    /** Hot reload uses this non-blocking shutdown; queued flush completes on the daemon writer. */
    public static void closeAsync() {
        closed = true;
        ExecutorService active = writer;
        try {
            active.execute(OnlineHistoryStore::save);
        } catch (Throwable ignored) { }
        active.shutdown();
    }

    public static void close() {
        closed = true;
        ExecutorService active = writer;
        try {
            active.execute(OnlineHistoryStore::save);
        } catch (Throwable ignored) { }
        active.shutdown();
        try {
            active.awaitTermination(3, TimeUnit.SECONDS);
        } catch (Throwable ignored) { }
    }
}
