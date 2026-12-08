package agent.proxy.redis;

import agent.proxy.HuHoBotProxy;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** 管理 Redis 远程命令与子服务器返回结果之间的关联（原 KT data class → Java 静态类 + SAM 回调）。 */
public class CommandCallback {
    private final HuHoBotProxy plugin;
    private final ConcurrentMap<String, CallbackContext> pendingCallbacks = new ConcurrentHashMap<>();
    private static final long DEFAULT_TIMEOUT_MILLIS = 10_000L;

    /** 回调上下文（原 KT data class；回调改为 Consumer/Runnable）。 */
    public static final class CallbackContext {
        public final String taskId;
        public final String serverName;
        public final String command;
        public final java.util.function.Consumer<String> onOutput;
        public final Runnable onComplete;
        public final Runnable onTimeout;
        public final StringBuilder outputBuffer = new StringBuilder();
        public final long startTime;

        CallbackContext(String taskId, String serverName, String command,
                        java.util.function.Consumer<String> onOutput, Runnable onComplete, Runnable onTimeout,
                        long startTime) {
            this.taskId = taskId;
            this.serverName = serverName;
            this.command = command;
            this.onOutput = onOutput;
            this.onComplete = onComplete;
            this.onTimeout = onTimeout;
            this.startTime = startTime;
        }
    }

    public CommandCallback(HuHoBotProxy plugin) {
        this.plugin = plugin;
    }

    /** 发送带任务 ID 的远程命令，并在 10 秒内接收 [OUTPUT]/[COMPLETE]/[ERROR] 回调。 */
    public String executeWithCallback(String serverName, String command,
                                      java.util.function.Consumer<String> onOutput,
                                      Runnable onComplete, Runnable onTimeout) {
        String taskId = UUID.randomUUID().toString();
        pendingCallbacks.put(taskId, new CallbackContext(taskId, serverName, command,
            onOutput, onComplete, onTimeout, System.currentTimeMillis()));

        boolean sent = plugin.getRedisManager() != null
            && plugin.getRedisManager().sendCommandWithCallback(serverName, taskId, command);
        if (!sent) {
            CallbackContext removed = pendingCallbacks.remove(taskId);
            if (removed != null && removed.onTimeout != null) removed.onTimeout.run();
            return taskId;
        }

        plugin.submitLater(DEFAULT_TIMEOUT_MILLIS / 50, () -> {
            CallbackContext removed = pendingCallbacks.remove(taskId);
            if (removed != null && removed.onTimeout != null) removed.onTimeout.run();
        });
        return taskId;
    }

    /** 回调格式：`taskId|[OUTPUT|COMPLETE|ERROR]|content`。 */
    public void handleCallback(String message) {
        String[] parts = splitLimit(message, '|', 3);
        if (parts.length < 3) {
            plugin.log_warning("收到格式错误的 Redis 命令回调: " + message);
            return;
        }
        String taskId = parts[0];
        String type = parts[1];
        String content = parts[2];
        CallbackContext context = pendingCallbacks.get(taskId);
        if (context == null) return;

        switch (type) {
            case "[OUTPUT]": {
                synchronized (context.outputBuffer) {
                    context.outputBuffer.append(content).append(System.lineSeparator());
                }
                if (context.onOutput != null) context.onOutput.accept(content);
                break;
            }
            case "[COMPLETE]": {
                pendingCallbacks.remove(taskId);
                if (context.onComplete != null) context.onComplete.run();
                break;
            }
            case "[ERROR]": {
                synchronized (context.outputBuffer) {
                    context.outputBuffer.append("错误: ").append(content).append(System.lineSeparator());
                }
                if (context.onOutput != null) context.onOutput.accept("错误: " + content);
                pendingCallbacks.remove(taskId);
                if (context.onComplete != null) context.onComplete.run();
                break;
            }
            default:
                plugin.log_warning("收到未知类型的 Redis 命令回调: " + type);
        }
    }

    public String getTaskOutput(String taskId) {
        CallbackContext context = pendingCallbacks.get(taskId);
        if (context == null) return null;
        synchronized (context.outputBuffer) {
            return context.outputBuffer.toString();
        }
    }

    public void cancelTask(String taskId) {
        pendingCallbacks.remove(taskId);
    }

    public int getPendingCount() { return pendingCallbacks.size(); }

    public void cancelAll() { pendingCallbacks.clear(); }

    private static String[] splitLimit(String value, char separator, int limit) {
        java.util.List<String> out = new java.util.ArrayList<>();
        int start = 0;
        for (int i = 0; i < value.length() && out.size() < limit - 1; i++) {
            if (value.charAt(i) == separator) {
                out.add(value.substring(start, i));
                start = i + 1;
            }
        }
        out.add(value.substring(start));
        return out.toArray(new String[0]);
    }
}
