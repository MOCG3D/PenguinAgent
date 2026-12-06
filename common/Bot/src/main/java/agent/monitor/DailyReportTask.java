package agent.monitor;

import agent.tools.Cancelable;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.ArrayList;
import java.time.LocalTime;
import java.util.List;

/**
 * 每日群报：到设定时间向所有配置群推送过去 24 小时的服务器摘要
 * （在线峰值/均值/当前在线/TPS/内存/运行时长）。
 * 调度每分钟检查一次，一天只发一次；重启后当日内不会重复发。
 */
public final class DailyReportTask {
    private static final String CONFIG_FILE = "daily-report-state.properties";
    private static volatile Cancelable task;

    private DailyReportTask() { }

    public static void start(agent.HuHoBot plugin) {
        stop();
        task = plugin.submitTimer(60_000L, 60_000L, () -> tick(plugin));
    }

    public static void stop() {
        Cancelable t = task;
        if (t != null) t.cancel();
        task = null;
    }

    private static void tick(agent.HuHoBot plugin) {
        try {
            if (!plugin.isDailyReportEnabled()) return;
            LocalTime target;
            try {
                target = LocalTime.parse(plugin.getDailyReportTime());
            } catch (Throwable t) {
                return;
            }
            if (target == null) return;
            LocalTime now = LocalTime.now().withSecond(0);
            if (now.isBefore(target) || now.isAfter(target.plusMinutes(2))) return;
            String today = LocalDate.now().toString();
            File dir = plugin.getDataDirectory();
            if (dir == null) return;
            File state = new File(dir, CONFIG_FILE);
            if (state.isFile() && new String(Files.readAllBytes(state.toPath()), StandardCharsets.UTF_8).trim().equals(today)) return;
            String text = buildReport(plugin, today);
            if (text == null) return;
            agent.QClient.INSTANCE.sendTextToGroups(text, "发送每日群报");
            try {
                Files.write(state.toPath(), today.getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) { }
            plugin.log_info("每日群报已发送");
        } catch (Throwable error) {
            plugin.log_warning("每日群报生成失败: " + error.getMessage());
        }
    }

    public static String buildReport(agent.HuHoBot plugin, String today) {
        List<kotlin.Pair<Long, Integer>> all = OnlineHistoryStore.recent(48);
        long cutoff = System.currentTimeMillis() - 24L * 3600_000L;
        List<kotlin.Pair<Long, Integer>> history = new ArrayList<>();
        for (kotlin.Pair<Long, Integer> p : all) if (p.getFirst() >= cutoff) history.add(p);
        long peak = -1;
        double avg = 0.0;
        for (kotlin.Pair<Long, Integer> p : history) {
            if (p.getSecond() > peak) peak = p.getSecond();
            avg += p.getSecond();
        }
        if (!history.isEmpty()) avg /= history.size();
        String diagnostics = plugin.getServerDiagnostics();
        StringBuilder sb = new StringBuilder();
        sb.append("**📊 每日群报 · ").append(today).append("**\n");
        if (peak >= 0) {
            sb.append("过去 24 小时在线峰值：**").append(peak).append(" 人**\n");
            sb.append(String.format("平均在线：%.1f 人%n", avg));
        }
        sb.append("当前在线：").append(plugin.getOnlineList().size()).append(" 人\n");
        if (diagnostics != null) {
            for (String line : diagnostics.split("\n")) {
                if (line.startsWith("TPS") || line.startsWith("平均")
                        || line.startsWith("内存") || line.startsWith("运行时长")) {
                    sb.append(line).append('\n');
                }
            }
        }
        sb.append("—— Powered by HuHoBot");
        return sb.toString().trim();
    }
}
