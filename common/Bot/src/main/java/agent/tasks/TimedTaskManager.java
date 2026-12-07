package agent.tasks;

import agent.events.commands.CommandBlacklistGuard;
import agent.provider.BotShared;
import agent.QClient;
import agent.state.SimpleYaml;
import agent.tools.Cancelable;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 定时任务（插件 data/timed-tasks.yml）（Java 手写版，原 Kotlin object 语义 1:1）。
 *
 * 两种调度写法（二选一）：interval-seconds 或简版 5 段 cron。
 */
public final class TimedTaskManager {

    public static final class Task {
        public final String name;
        public final String cron;
        public final long intervalSeconds;
        public final String group;
        public final String message;
        public final String command;

        public Task(String name, String cron, long intervalSeconds, String group, String message, String command) {
            this.name = name;
            this.cron = cron;
            this.intervalSeconds = intervalSeconds;
            this.group = group;
            this.message = message;
            this.command = command;
        }

        public String getName() { return name; }
        public String getCron() { return cron; }
        public long getIntervalSeconds() { return intervalSeconds; }
        public String getGroup() { return group; }
        public String getMessage() { return message; }
        public String getCommand() { return command; }
    }

    private static final String FILE_NAME = "timed-tasks.yml";

    private static volatile List<Task> TASKS = new ArrayList<>();
    private static volatile File FILE = null;
    private static volatile boolean TIMER_RUNNING = false;
    private static volatile Cancelable TIMER_HANDLE = null;
    private static volatile long FILE_STAMP = -1L;

    private TimedTaskManager() { }

    public static void configure(File dataFolder) {
        File next = dataFolder != null ? new File(dataFolder, FILE_NAME) : null;
        long stamp = next != null && next.isFile() ? next.lastModified() : 0L;
        File cur = FILE;
        if (cur != null && next != null && cur.getAbsolutePath().equals(next.getAbsolutePath()) && FILE_STAMP == stamp) return;
        stop();
        FILE = next;
        FILE_STAMP = stamp;
        reload();
    }

    public static void reload() {
        File f = FILE;
        if (f == null) return;
        List<Task> loaded;
        try {
            loaded = loadTasks(f);
        } catch (Throwable error) {
            try {
                agent.HuHoBot plugin = BotShared.getPluginOrNull();
                if (plugin != null) plugin.log_error("定时任务配置加载失败: " + error.getMessage());
            } catch (Throwable ignored) { }
            loaded = new ArrayList<>();
        }
        TASKS = loaded;
        if (!TASKS.isEmpty()) startTimer(); else stop();
    }

    public static void stop() {
        if (TIMER_HANDLE != null) TIMER_HANDLE.cancel();
        TIMER_HANDLE = null;
        TIMER_RUNNING = false;
    }

    private static List<Task> loadTasks(File f) throws Exception {
        if (!f.isFile()) {
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("tasks", new ArrayList<>());
            List<String> comments = new ArrayList<>();
            comments.add("HuHoBot 定时任务配置");
            comments.add("调度：cron(\"分 时 日 月 周\"，支持 * , - */n) 或 interval-seconds(每 N 秒)，二选一");
            comments.add("动作：message(发群消息，group 空=全部群) 和/或 command(执行服务器命令)");
            SimpleYaml.write(f, root, comments);
            return new ArrayList<>();
        }
        Map<String, Object> root = SimpleYaml.read(f);
        Object rawObj = root.get("tasks");
        List<?> raw = rawObj instanceof List ? (List<?>) rawObj : new ArrayList<>();
        List<Task> out = new ArrayList<>();
        for (Object item : raw) {
            if (!(item instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) item;
            String name = String.valueOf(m.get("name") != null ? m.get("name") : "").trim();
            String cronRaw = String.valueOf(m.get("cron") != null ? m.get("cron") : "").trim();
            long intervalRaw = 0L;
            try {
                intervalRaw = Long.parseLong(String.valueOf(m.get("interval-seconds") != null ? m.get("interval-seconds") : "").trim());
            } catch (NumberFormatException ignored) { }
            if (name.isEmpty()) continue;
            if (cronRaw.isEmpty() && intervalRaw <= 0) continue;
            String cron = CronLite.isValid(cronRaw) ? cronRaw : null;
            out.add(new Task(name, cron, intervalRaw,
                String.valueOf(m.get("group") != null ? m.get("group") : "").trim(),
                String.valueOf(m.get("message") != null ? m.get("message") : ""),
                String.valueOf(m.get("command") != null ? m.get("command") : "").trim()));
        }
        return out;
    }

    public static List<Task> all() {
        return new ArrayList<>(TASKS);
    }

    /** 统一序列化格式：远端必须有 name/cron|interval-seconds 等键供 loadTasks 读回。 */
    private static Map<String, Object> toMap(Task task) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", task.name);
        if (task.cron != null) m.put("cron", task.cron);
        else m.put("interval-seconds", task.intervalSeconds);
        m.put("group", task.group);
        if (!task.message.trim().isEmpty()) m.put("message", task.message);
        if (!task.command.trim().isEmpty()) m.put("command", task.command);
        return m;
    }

    /** Agent 工具入口：写回文件并热更新。 */
    public static boolean upsert(Task task) {
        File f = FILE;
        if (f == null) return false;
        List<Task> existing = new ArrayList<>();
        for (Task t : all()) {
            if (!t.name.equalsIgnoreCase(task.name)) existing.add(t);
        }
        existing.add(task);
        Map<String, Object> root = new LinkedHashMap<>();
        List<Map<String, Object>> mapped = new ArrayList<>();
        for (Task t : existing) mapped.add(toMap(t));
        root.put("tasks", mapped);
        try {
            List<String> comments = new ArrayList<>();
            comments.add("HuHoBot 定时任务配置(可由 AI 通过工具维护)");
            SimpleYaml.write(f, root, comments);
        } catch (Exception e) {
            return false;
        }
        reload();
        return true;
    }

    public static boolean remove(String name) {
        File f = FILE;
        if (f == null) return false;
        List<Task> remaining = new ArrayList<>();
        for (Task t : all()) {
            if (!t.name.equalsIgnoreCase(name)) remaining.add(t);
        }
        if (remaining.size() == TASKS.size()) return false;
        Map<String, Object> root = new LinkedHashMap<>();
        List<Map<String, Object>> mapped = new ArrayList<>();
        for (Task t : remaining) mapped.add(toMap(t));
        root.put("tasks", mapped);
        try {
            SimpleYaml.write(f, root, new ArrayList<>());
        } catch (Exception e) {
            return false;
        }
        reload();
        return true;
    }

    /** 轻量秒级巡检：每 30 秒检查一次任务是否到期（cron 到分钟粒度）。 */
    private static void startTimer() {
        if (TIMER_RUNNING) return;
        agent.HuHoBot plugin = BotShared.getPluginOrNull();
        if (plugin == null) return;
        TIMER_RUNNING = true;
        final long[] lastMinuteKey = {0L};
        final List<String> tickerNames = new ArrayList<>();
        final List<Long> tickerNext = new ArrayList<>();
        TIMER_HANDLE = plugin.submitTimer(600L, 600L, () -> {
            List<Task> tasks = TASKS;
            if (tasks.isEmpty()) return;
            long now = System.currentTimeMillis();
            // cron 任务：每分钟检查一次
            long minuteKey = now / 60_000L;
            if (minuteKey != lastMinuteKey[0]) {
                lastMinuteKey[0] = minuteKey;
                Calendar calendar = Calendar.getInstance();
                int[] fields = new int[] {
                    calendar.get(Calendar.MINUTE),
                    calendar.get(Calendar.HOUR_OF_DAY),
                    calendar.get(Calendar.DAY_OF_MONTH),
                    calendar.get(Calendar.MONTH) + 1,
                    calendar.get(Calendar.DAY_OF_WEEK) - 1 // 0=周日
                };
                for (Task t : tasks) {
                    if (t.cron != null && CronLite.matches(t.cron, fields)) run(t);
                }
            }
            // interval 任务
            for (Task t : tasks) {
                if (t.cron == null && t.intervalSeconds >= 10) {
                    int idx = tickerNames.indexOf(t.name);
                    if (idx < 0) {
                        tickerNames.add(t.name);
                        tickerNext.add(now + t.intervalSeconds * 1000);
                    } else if (now >= tickerNext.get(idx)) {
                        tickerNext.set(idx, now + t.intervalSeconds * 1000);
                        run(t);
                    }
                }
            }
        });
    }

    private static void run(Task task) {
        agent.HuHoBot plugin = BotShared.getPluginOrNull();
        if (plugin == null) return;
        try {
            if (!task.command.trim().isEmpty()) {
                if (CommandBlacklistGuard.INSTANCE.isBlocked(plugin, task.command)) {
                    plugin.log_warning("定时任务「" + task.name + "」命令被黑名单拦截: " + task.command);
                } else {
                    plugin.log_info("定时任务「" + task.name + "」执行命令: " + task.command);
                    plugin.sendCommand(task.command);
                }
            }
            if (!task.message.trim().isEmpty()) {
                List<String> groups;
                if (!task.group.trim().isEmpty()) {
                    groups = new ArrayList<>();
                    groups.add(task.group);
                } else {
                    groups = plugin.getGroupOpenIdList();
                }
                for (String g : groups) QClient.sendMarkdownToGroup(g, task.message);
            }
        } catch (Throwable error) {
            plugin.log_error("定时任务「" + task.name + "」执行失败: " + error.getMessage());
        }
    }
}

/** 极简 5 段 cron 匹配：分 时 日 月 周(0=周日)。支持 `*`、数字、`,`、`-`、`星号/n`。 */
final class CronLite {
    private CronLite() { }

    static boolean isValid(String expr) {
        if (expr == null) return false;
        return expr.trim().split("\\s+").length == 5;
    }

    static boolean matches(String expr, int[] fields) {
        String[] parts = expr.trim().split("\\s+");
        if (parts.length != 5 || fields.length != 5) return false;
        int week = fields[4] == 0 ? 7 : fields[4];
        int[] values = new int[] { fields[0], fields[1], fields[2], fields[3], week };
        for (int i = 0; i < 5; i++) {
            if (!fieldMatches(parts[i], values[i], i == 2 || i == 3)) return false;
        }
        return true;
    }

    private static boolean fieldMatches(String part, int value, boolean allowDomWeek) {
        String upper = part.trim();
        if ("*".equals(upper)) return true;
        if (upper.startsWith("*/")) {
            int step;
            try {
                step = Integer.parseInt(upper.substring(2));
            } catch (NumberFormatException e) {
                return false;
            }
            return step > 0 && value % step == 0;
        }
        for (String single : upper.split(",")) {
            String[] range = single.split("-");
            if (range.length == 1) {
                try {
                    if (Integer.parseInt(range[0]) == value) return true;
                } catch (NumberFormatException ignored) { }
            } else if (range.length == 2) {
                try {
                    int lo = Integer.parseInt(range[0]);
                    int hi = Integer.parseInt(range[1]);
                    if (value >= lo && value <= hi) return true;
                } catch (NumberFormatException ignored) { }
            }
        }
        return false;
    }
}
