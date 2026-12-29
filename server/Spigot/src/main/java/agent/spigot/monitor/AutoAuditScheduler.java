package agent.spigot.monitor;

import agent.spigot.HuHoBotSpigot;
import org.bukkit.Bukkit;
import org.bukkit.scheduler.BukkitTask;

/**
 * 定时群管审查 + 自动群报调度器。
 *
 * <p>读取 ai.yml 三开关：</p>
 * <ul>
 *   <li>{@code chat-ai.auto-audit.enabled} + {@code auto-audit.interval-minutes}
 *       （默认 60 分钟）：定时对每个已接入群执行 {@code GroupAuditTools.audit_group_messages}，
 *       发现违规时推送到群；</li>
 *   <li>{@code chat-ai.auto-digest.enabled} + {@code auto-digest.hour}
 *       （默认 20 点）：每天定时生成 {@code GroupAuditTools.generate_server_digest} 推送到群。</li>
 * </ul>
 *
 * <p>全部走 QClient.sendTextToGroups（受群白名单与频控约束），
 * 报告内容经 GroupAuditTools.maskServerInternals 屏蔽。</p>
 */
public final class AutoAuditScheduler {

    private HuHoBotSpigot plugin;
    private BukkitTask auditTask;
    private BukkitTask digestTask;
    private int digestHour = -1; // 记录上次群报触发的小时，防止同小时重复

    public void start(HuHoBotSpigot plugin) {
        this.plugin = plugin;
        stop(); // 防重复挂载

        boolean auditOn = plugin.getChatAiAutoAuditEnabled();
        boolean digestOn = plugin.getChatAiAutoDigestEnabled();
        if (!auditOn && !digestOn) return;

        if (auditOn) {
            long intervalTicks = intervalMinutes() * 60L * 20L;
            auditTask = Bukkit.getScheduler().runTaskTimer(plugin, this::runAudit, intervalTicks, intervalTicks);
            plugin.getLogger().info("[群管审查] 定时审查已启用，间隔 " + intervalMinutes() + " 分钟");
        }
        if (digestOn) {
            // 每 5 分钟检查一次是否到达群报时刻
            digestTask = Bukkit.getScheduler().runTaskTimer(plugin, this::runDigestCheck, 100L, 100L);
            plugin.getLogger().info("[自动群报] 已启用，每天 " + digestHourConfig() + " 点推送");
        }
    }

    public void stop() {
        if (auditTask != null) { auditTask.cancel(); auditTask = null; }
        if (digestTask != null) { digestTask.cancel(); digestTask = null; }
    }

    /** reload 时重启调度（读新配置）。 */
    public void reload(HuHoBotSpigot plugin) {
        start(plugin);
    }

    private long intervalMinutes() {
        try {
            int v = plugin.getAiConfigInt("chat-ai.auto-audit.interval-minutes", 60);
            return Math.min(Math.max(v, 5), 24 * 60);
        } catch (Throwable t) {
            return 60;
        }
    }

    private int digestHourConfig() {
        try {
            return plugin.getAiConfigInt("chat-ai.auto-digest.hour", 20);
        } catch (Throwable t) {
            return 20;
        }
    }

    /** 定时审查：每个接入群跑一遍敏感词审查，违规推报告。 */
    private void runAudit() {
        try {
            if (!plugin.getChatAiAutoAuditEnabled()) return;
            java.util.List<String> groups = plugin.getGroupOpenIdList();
            if (groups == null || groups.isEmpty()) return;
            for (String gid : groups) {
                try {
                    String report = agent.ai.GroupAuditTools.execute(plugin, gid,
                        agent.ai.GroupAuditTools.TOOL_AUDIT_REPORT, null);
                    if (report == null || report.isEmpty()) continue;
                    // 只在有违规时打扰群（报告含 "⚠️"）
                    if (report.contains("⚠️")) {
                        agent.QClient.sendTextToGroup(gid, "[定时审查] " + report);
                    }
                } catch (Throwable t) {
                    plugin.getLogger().warning("[群管审查] 群 " + gid + " 审查失败: " + t.getMessage());
                }
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("[群管审查] 调度失败: " + t.getMessage());
        }
    }

    /** 群报检查：到达配置小时后推送一次（同小时只推一次）。 */
    private void runDigestCheck() {
        try {
            if (!plugin.getChatAiAutoDigestEnabled()) return;
            int now = java.time.LocalTime.now().getHour();
            if (now != digestHourConfig() || now == digestHour) return;
            digestHour = now;
            java.util.List<String> groups = plugin.getGroupOpenIdList();
            if (groups == null || groups.isEmpty()) return;
            for (String gid : groups) {
                try {
                    String digest = agent.ai.GroupAuditTools.execute(plugin, gid,
                        agent.ai.GroupAuditTools.TOOL_GENERATE_DIGEST, null);
                    if (digest != null && !digest.isEmpty()) {
                        agent.QClient.sendTextToGroup(gid, digest);
                    }
                } catch (Throwable t) {
                    plugin.getLogger().warning("[自动群报] 群 " + gid + " 生成失败: " + t.getMessage());
                }
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("[自动群报] 调度失败: " + t.getMessage());
        }
    }
}
