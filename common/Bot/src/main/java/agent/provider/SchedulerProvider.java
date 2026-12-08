package agent.provider;

import agent.tools.Cancelable;
import java.util.concurrent.CompletableFuture;

/** 平台调度器接口（原 KT interface 语义 1:1）。 */
public interface SchedulerProvider {

    Cancelable submit(Runnable task);

    /** 提交不应阻塞服务器主线程的任务；默认使用 JVM 公共线程池。 */
    default Cancelable submitAsync(Runnable task) {
        CompletableFuture<Void> future = CompletableFuture.runAsync(task);
        return new Cancelable() {
            @Override
            public void cancel() {
                future.cancel(true);
            }
        };
    }

    /** 延迟执行任务（delay 单位 tick，20 tick = 1 秒）。 */
    Cancelable submitLater(long delay, Runnable task);

    /** 周期执行任务（delay/period 单位 tick）。 */
    Cancelable submitTimer(long delay, long period, Runnable task);
}
