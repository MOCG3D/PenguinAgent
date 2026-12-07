package agent.provider

import agent.tools.Cancelable
import java.util.concurrent.CompletableFuture

/** 平台调度器接口（被 KT 接口 HuHoBot 继承，保持 KT 以确保编译器解析稳定）。 */
interface SchedulerProvider {
    fun submit(task: Runnable): Cancelable

    /** 提交不应阻塞服务器主线程的任务；默认使用 JVM 公共线程池。 */
    fun submitAsync(task: Runnable): Cancelable {
        val future = CompletableFuture.runAsync(task)
        return object : Cancelable() {
            override fun cancel() {
                future.cancel(true)
            }
        }
    }

    /** 延迟执行任务（delay 单位 tick，20 tick = 1 秒）。 */
    fun submitLater(delay: Long, task: Runnable): Cancelable

    /** 周期执行任务（delay/period 单位 tick）。 */
    fun submitTimer(delay: Long, period: Long, task: Runnable): Cancelable
}
