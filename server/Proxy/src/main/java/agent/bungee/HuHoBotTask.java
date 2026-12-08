package agent.bungee;

import agent.tools.Cancelable;
import net.md_5.bungee.api.scheduler.ScheduledTask;

/** BungeeCord 定时任务的可取消包装（原 KT class）。 */
public final class HuHoBotTask extends Cancelable {
    private final ScheduledTask task;

    public HuHoBotTask(ScheduledTask task) { this.task = task; }

    @Override
    public void cancel() { task.cancel(); }
}
