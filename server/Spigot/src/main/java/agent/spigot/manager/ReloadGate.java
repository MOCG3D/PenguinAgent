package agent.spigot.manager;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 重载轮次闸门（原 KT class 语义 1:1）。
 *
 * 保存类调用方把改动写进配置文件后，必须等到"包含自己改动的这一轮重载"
 * 真正把新快照切到内存里才能回复成功。同一时间只有一轮重载在跑，
 * 中途到达的请求合并到下一轮：只有在该等待者之后才开始的轮次才能结算它。
 */
public class ReloadGate {
    private final AtomicLong started = new AtomicLong(0);
    private final ConcurrentLinkedQueue<Entry> waiters = new ConcurrentLinkedQueue<>();

    private static final class Entry {
        final long afterRound;
        final CompletableFuture<Boolean> future;

        Entry(long afterRound, CompletableFuture<Boolean> future) {
            this.afterRound = afterRound;
            this.future = future;
        }
    }

    /** 登记等待者时应记录的轮次起点：早于等于它的轮次不会覆盖本次改动。 */
    public long snapshot() { return started.get(); }

    /** 一轮重载真正开始准备文件，返回该轮编号；必须在重载线程上调用。 */
    public long markStarted() { return started.incrementAndGet(); }

    /** 登记等待者，afterRound 取自 snapshot()。 */
    public void track(long afterRound, CompletableFuture<Boolean> future) {
        waiters.add(new Entry(afterRound, future));
    }

    /** 结算编号为 round 的轮次，只完成登记时早于该轮的等待者。 */
    public void settle(long round, boolean success) {
        List<Entry> pending = new ArrayList<>();
        Entry entry;
        while ((entry = waiters.poll()) != null) pending.add(entry);
        for (Entry item : pending) {
            if (item.afterRound < round) item.future.complete(success);
            else waiters.add(item);
        }
    }

    /** 停机或无法提交重载时一次性释放所有等待者，避免调用方白等到超时。 */
    public void cancelAll() { settle(Long.MAX_VALUE, false); }
}
