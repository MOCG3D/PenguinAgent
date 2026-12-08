package agent.spigot;

import agent.tools.Cancelable;
import org.bukkit.scheduler.BukkitTask;

/** Bukkit 定时任务的可取消包装（原 KT class）。 */
public final class HuHoBotTask extends Cancelable {
    private final BukkitTask task;

    public HuHoBotTask(BukkitTask task) { this.task = task; }

    @Override
    public void cancel() { task.cancel(); }
}
