package agent.spigot.monitor;

import agent.QClient;
import agent.tools.Cancelable;
import agent.spigot.HuHoBotSpigot;
import java.lang.reflect.Method;

/**
 * 性能预警：周期性检查 TPS / 内存，连续异常时主动通报 QQ 群，恢复后通报一次
 * （原 KT class 语义 1:1）。
 */
public class PerformanceWatcher {
    private final HuHoBotSpigot plugin;

    private Cancelable timer;
    private long lowSince = 0L;
    private boolean alerted = false;
    private long lastAlertAt = 0L;

    public PerformanceWatcher(HuHoBotSpigot plugin) { this.plugin = plugin; }

    public void start() {
        stop();
        // 每 20 秒检查一次（性能告警按连续 3 次判定；在线人数采样更实时）
        try {
            timer = plugin.submitTimer(400L, 400L, this::tick);
        } catch (Throwable ignored) { }
    }

    public void stop() {
        try { if (timer != null) timer.cancel(); } catch (Throwable ignored) { }
        timer = null;
    }

    private void tick() {
        try {
            // 在线人数采样（供查在线图片的趋势图）
            try {
                agent.monitor.OnlineHistoryStore.record(plugin.getServer().getOnlinePlayers().size());
            } catch (Throwable ignored) { }
            if (!plugin.isPerformanceNotifyEnabled()) return;
            Double tps = readTps();
            Runtime runtime = Runtime.getRuntime();
            double memRatio = runtime.maxMemory() > 0
                ? (double) (runtime.totalMemory() - runtime.freeMemory()) / runtime.maxMemory()
                : 0.0;
            boolean lowTps = tps != null && tps < plugin.getPerformanceTpsThreshold();
            boolean highMem = memRatio >= plugin.getPerformanceMemoryThreshold();
            if (lowTps || highMem) {
                if (lowSince == 0L) lowSince = System.currentTimeMillis();
                if (System.currentTimeMillis() - lowSince >= 180_000L) maybeAlert(tps, memRatio);
            } else {
                lowSince = 0L;
                if (alerted) {
                    alerted = false;
                    String tpsText = tps != null ? String.format("%.1f", tps) : "—";
                    QClient.sendTextToGroups(
                        "**服务器性能已恢复**\nTPS: " + tpsText + " · 内存占用: "
                            + (int) (memRatio * 100) + "%",
                        "性能恢复通知");
                }
            }
        } catch (Throwable t) {
            plugin.log_warning("性能检查失败: " + t.getMessage());
        }
    }

    private void maybeAlert(Double tps, double memRatio) {
        long now = System.currentTimeMillis();
        if (now - lastAlertAt < 30 * 60_000L) return;
        lastAlertAt = now;
        alerted = true;
        Runtime memory = Runtime.getRuntime();
        long memUsed = (memory.totalMemory() - memory.freeMemory()) / 1_048_576L;
        long memMax = memory.maxMemory() / 1_048_576L;
        plugin.log_warning("服务器性能持续异常：TPS=" + (tps != null ? tps : "?") + ", 内存=" + memUsed + "/" + memMax + " MB");
        String tpsText = tps != null ? String.format("%.1f", tps) : "—";
        QClient.sendTextToGroups(
            "**服务器性能预警**\n"
                + "TPS: " + tpsText + "（阈值 " + plugin.getPerformanceTpsThreshold() + "）\n"
                + "内存: " + memUsed + " / " + memMax + " MB（" + (int) (memRatio * 100) + "%）\n"
                + "已连续 3 分钟异常，请管理员检查服务器负载。若内存接近上限，插件可能随时因 OOM 停止运行。",
            "性能预警通知");
    }

    private Double readTps() {
        try {
            for (Method method : plugin.getServer().getClass().getMethods()) {
                if (method.getName().equals("getTPS")) {
                    Object result = method.invoke(plugin.getServer());
                    if (result instanceof double[] && ((double[]) result).length > 0) {
                        return ((double[]) result)[0];
                    }
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
