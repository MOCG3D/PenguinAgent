package agent.spigot.manager;

import agent.QClient;
import agent.spigot.HuHoBotSpigot;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.util.Properties;
import org.bukkit.Bukkit;

/**
 * 服务器关机 / 重启 / 意外关闭的 QQ 群通知。
 *
 * Bukkit 里「服务器停止」和「插件被重载」都会走一次 onDisable，只看 onDisable 无法区分；
 * 「关机」和「重启」在插件视角下也完全一样（都是先 onDisable，再由新进程 onEnable）。
 * 所以这里用一个状态文件跨进程记录上一次运行是怎么结束的：
 *
 * - 每次 onEnable 写入 clean=false，表示「这次运行还没正常收尾」；
 * - onDisable 写入 clean=true：真实关服时同时记录停止时间，插件重载则停止时间留空；
 * - 下次启动时读取：
 *   - clean=false → 上次是崩溃 / kill -9 / 断电，发「意外关闭」；
 *   - clean=true 且距停止时间不超过判定窗口 → 视为重启，发「重启完成」；
 *   - 其他情况 → 普通开机，不发送。
 *
 * 崩溃通知只能在下次启动时补发，这是进程已经死掉后唯一可行的时机。
 */
public class ServerNotifyManager {
    private static final String STATE_FILE_NAME = "server-notify-state.properties";
    private static final String KEY_JVM_START = "jvm-start";
    private static final String KEY_STOP_TIME = "stop-time";
    private static final String KEY_CLEAN = "clean";
    /** 等待 QQ 鉴权的轮询间隔。 */
    private static final long RETRY_INTERVAL_MS = 2000L;
    /** 最多等待 60 秒让 QQ 完成鉴权。 */
    private static final int READY_MAX_ATTEMPTS = 30;
    /** 鉴权成功后发送失败时的重试次数。 */
    private static final int SEND_MAX_ATTEMPTS = 3;

    private final HuHoBotSpigot plugin;
    private final ConfigManager config;

    /** 当前实例是否还需要继续等待 QQ 就绪；插件重载或服务器停止时置为 false。 */
    private volatile boolean active = true;
    private volatile Thread startupNotifier;

    public ServerNotifyManager(HuHoBotSpigot plugin, ConfigManager config) {
        this.plugin = plugin;
        this.config = config;
    }

    private File stateFile() {
        return new File(plugin.getDataDirectory(), STATE_FILE_NAME);
    }

    /** Paper 等平台提供 Server#isStopping()；Spigot 没有，只能退到 NMS 的 isRunning()。 */
    private volatile Method isStoppingMethod;

    /** Spigot 的 CraftServer#getServer() 返回 NMS 服务端实例，其 isRunning() 在停止时已是 false。 */
    private volatile Object nmsServerHandle;
    private volatile Method nmsIsRunningMethod;

    private void ensureReflectionHandles() {
        if (isStoppingMethod != null) return;
        synchronized (this) {
            if (isStoppingMethod != null) return;
            try {
                isStoppingMethod = Bukkit.getServer().getClass().getMethod("isStopping");
            } catch (Throwable ignored) {
                isStoppingMethod = null;
            }
            try {
                nmsServerHandle = Bukkit.getServer().getClass().getMethod("getServer").invoke(Bukkit.getServer());
            } catch (Throwable ignored) {
                nmsServerHandle = null;
            }
            try {
                nmsIsRunningMethod = nmsServerHandle != null
                    ? nmsServerHandle.getClass().getMethod("isRunning") : null;
            } catch (Throwable ignored) {
                nmsIsRunningMethod = null;
            }
        }
    }

    /** 服务器启动完成、QQ 客户端已开始异步登录后调用。 */
    public void onServerStarted() {
        Properties previous = readState();
        long currentJvmStart = ManagementFactory.getRuntimeMXBean().getStartTime();
        Long previousJvmStart = previous != null && previous.getProperty(KEY_JVM_START) != null
            ? parseLongOrNull(previous.getProperty(KEY_JVM_START)) : null;
        boolean previousClean = previous != null && previous.getProperty(KEY_CLEAN) != null
            && Boolean.parseBoolean(previous.getProperty(KEY_CLEAN));
        long previousStopTime = previous != null && previous.getProperty(KEY_STOP_TIME) != null
            ? parseLongOrZero(previous.getProperty(KEY_STOP_TIME)) : 0L;

        // 同一个 JVM 内重新 onEnable 属于插件重载，不能按「上一次运行」来判断。
        if (previousJvmStart != null && previousJvmStart > 0 && previousJvmStart != currentJvmStart) {
            long now = System.currentTimeMillis();
            long restartWindowMs = config.serverNotifyRestartWindow() * 1000L;
            if (!previousClean) {
                plugin.log_info("检测到上次服务器未正常关闭，将在 QQ 就绪后发送意外关闭通知");
                notifyAfterStartup(config.serverNotifyCrashEnabled(), config.serverNotifyCrashMessage());
            } else if (previousStopTime > 0 && now - previousStopTime >= 0
                && now - previousStopTime <= restartWindowMs) {
                notifyAfterStartup(config.serverNotifyRestartEnabled(), config.serverNotifyRestartMessage());
            }
        }

        // 先标记为「未收尾」，之后无论崩溃还是正常停止都会覆盖这个状态。
        writeState(false, 0L, currentJvmStart);
    }

    /**
     * 平台 onDisable 的最开始调用，此时 QQ 客户端仍可用。
     *
     * 插件重载 / 手动停用时 isRealServerStop() 会返回 false：不发关机消息，也不记停止时间，
     * 但仍然记一次正常收尾，避免之后服务器正常关服时被误报成「意外关闭」。
     */
    public void onServerStopping() {
        active = false;
        Thread notifier = startupNotifier;
        if (notifier != null) notifier.interrupt();
        startupNotifier = null;

        boolean realStop = isRealServerStop();
        if (realStop) {
            try {
                String message = config.serverNotifyShutdownMessage();
                if (config.serverNotifyShutdownEnabled() && message != null && !message.trim().isEmpty()
                    && QClient.isReady()) {
                    String text = formatMessage(message);
                    for (String groupId : plugin.getGroupOpenIdList()) {
                        QClient.sendMarkdownToGroup(groupId, text);
                    }
                }
            } catch (Throwable error) {
                // 通知失败不能阻断插件卸载流程，但正常收尾状态仍要记录。
                plugin.log_warning("发送关机通知失败: " + error.getMessage());
            }
        } else {
            plugin.log_info("检测到插件重载或手动停用（服务器仍在运行），跳过关机通知");
        }

        // 无论是否真的关服都要记一次正常收尾，避免「手动停用插件后再关服」被误报成崩溃。
        // 只有真实停止才写入停止时间，插件重载不会被算成一次重启。
        writeState(true, realStop ? System.currentTimeMillis() : 0L,
            ManagementFactory.getRuntimeMXBean().getStartTime());
    }

    /**
     * QQ 是异步登录的，启动后立刻发送通常还没鉴权成功。
     * 这里用一个守护线程轮询 QClient.isReady，就绪后再发，避免错过通知。
     */
    private void notifyAfterStartup(boolean enabled, String message) {
        if (!enabled || message == null || message.trim().isEmpty()) return;
        java.util.List<String> groups = plugin.getGroupOpenIdList();
        if (groups == null || groups.isEmpty()) {
            plugin.log_info("未配置 QQ 群，跳过服务器状态通知");
            return;
        }

        String text = formatMessage(message);
        Thread thread = new Thread(() -> {
            int waited = 0;
            while (active && !QClient.isReady()) {
                if (waited++ >= READY_MAX_ATTEMPTS) {
                    plugin.log_warning("服务器状态通知未发送：等待 QQ 鉴权超时");
                    return;
                }
                try {
                    Thread.sleep(RETRY_INTERVAL_MS);
                } catch (InterruptedException ignored) {
                    return;
                }
            }
            if (!active) return;

            for (int attempt = 0; attempt < SEND_MAX_ATTEMPTS; attempt++) {
                int sent = 0;
                for (String group : groups) {
                    if (QClient.sendMarkdownToGroup(group, text) != null) sent++;
                }
                if (sent > 0) return;
                if (attempt < SEND_MAX_ATTEMPTS - 1) {
                    try {
                        Thread.sleep(RETRY_INTERVAL_MS);
                    } catch (InterruptedException ignored) {
                        return;
                    }
                }
            }
            plugin.log_warning("服务器状态通知发送失败：" + text);
        }, "HuHoBot-ServerNotify");
        thread.setDaemon(true);
        startupNotifier = thread;
        thread.start();
    }

    /**
     * 判断本次 onDisable 是否由服务器停止触发。
     *
     * 依次尝试：
     * 1. Paper 的 Server#isStopping()；
     * 2. Spigot 的 CraftServer#getServer() → NMS MinecraftServer#isRunning()，停止流程里它已为 false；
     * 3. 都拿不到时按真实停止处理（插件热重载会多发一次关机通知，但不会漏发关服通知）。
     */
    private boolean isRealServerStop() {
        ensureReflectionHandles();
        Method stopping = isStoppingMethod;
        if (stopping != null) {
            try {
                Object result = stopping.invoke(Bukkit.getServer());
                if (result instanceof Boolean) return (Boolean) result;
            } catch (Throwable ignored) { }
        }
        Object handle = nmsServerHandle;
        Method running = nmsIsRunningMethod;
        if (handle != null && running != null) {
            try {
                Object result = running.invoke(handle);
                if (result instanceof Boolean) return !(Boolean) result;
            } catch (Throwable ignored) { }
        }
        return true;
    }

    /** 把配置里的单行文本包装成便于阅读的富文本卡片（标题加粗 + 元信息块）。 */
    private String formatMessage(String raw) {
        String serverName = agent.text.McTextParser.plainText(plugin.getServerName());
        // 核心名显示：优先 online-list.display.core-name 配置（如 Potato），
        // 未配置才回落真实平台名——所有要显示核心名的地方统一。
        String coreName;
        try {
            coreName = config.onlineListBrand() != null && !config.onlineListBrand().trim().isEmpty()
                ? config.onlineListBrand().trim() : plugin.getPlatform();
        } catch (Throwable t) {
            coreName = plugin.getPlatform();
        }
        String text = raw
            .replace("{server}", serverName)
            .replace("{platform}", coreName)
            .trim();
        if (text.isEmpty()) return text;
        String[] allLines = text.split("\n", -1);
        java.util.List<String> lines = new java.util.ArrayList<>();
        for (String line : allLines) {
            if (!line.trim().isEmpty()) lines.add(line);
        }
        String title = !lines.isEmpty() ? lines.get(0) : text;
        if (title.length() > 60) title = title.substring(0, 60);
        String icon;
        if (title.contains("关闭")) icon = "🛑";
        else if (title.contains("重启")) icon = "🔄";
        else if (title.contains("意外") || title.contains("崩溃")) icon = "⚠️";
        else icon = "📢";
        String time = java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
            .format(java.time.LocalDateTime.now());
        StringBuilder sb = new StringBuilder();
        sb.append(icon).append(" **").append(title).append("**\n");
        for (int i = 1; i < lines.size(); i++) sb.append(lines.get(i)).append('\n');
        sb.append('\n');
        sb.append("> **服务器**：").append(agent.text.McTextParser.plainText(plugin.getServerName())).append('\n');
        sb.append("> **平台**：").append(plugin.getPlatform()).append('\n');
        sb.append("> **时间**：").append(time);
        return sb.toString().trim();
    }

    private static Long parseLongOrNull(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static long parseLongOrZero(String value) {
        Long parsed = parseLongOrNull(value);
        return parsed != null ? parsed : 0L;
    }

    private Properties readState() {
        File file = stateFile();
        if (!file.isFile()) return null;
        try (FileInputStream in = new FileInputStream(file)) {
            Properties properties = new Properties();
            properties.load(in);
            return properties;
        } catch (Exception ignored) {
            return null;
        }
    }

    private void writeState(boolean clean, long stopTime, long jvmStart) {
        Properties properties = new Properties();
        properties.setProperty(KEY_JVM_START, String.valueOf(jvmStart));
        properties.setProperty(KEY_STOP_TIME, String.valueOf(stopTime));
        properties.setProperty(KEY_CLEAN, String.valueOf(clean));
        try {
            File parent = stateFile().getParentFile();
            if (parent != null) parent.mkdirs();
            try (FileOutputStream out = new FileOutputStream(stateFile())) {
                properties.store(out, "HuHoBot server notify state");
            }
        } catch (Exception error) {
            plugin.log_warning("写入服务器状态文件失败: " + error.getMessage());
        }
    }
}
