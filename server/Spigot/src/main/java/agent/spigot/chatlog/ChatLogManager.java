package agent.spigot.chatlog;

import agent.chatlog.ChatLogHandler;
import agent.chatlog.ChatLogReply;
import agent.chatlog.ChatLogStore;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Owns the render worker and per-group cooldown; image encoding never runs on a server thread（原 KT class）。 */
public class ChatLogManager implements ChatLogHandler {
    private final agent.spigot.HuHoBotSpigot plugin;
    private final agent.spigot.manager.ConfigManager config;
    private final Map<String, Long> lastRequestAt = new ConcurrentHashMap<>();
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private ExecutorService executor;
    private volatile boolean stopped = false;

    public ChatLogManager(agent.spigot.HuHoBotSpigot plugin, agent.spigot.manager.ConfigManager config) {
        this.plugin = plugin;
        this.config = config;
    }

    public void start() {
        stopped = false;
        ChatLogStore.configure(config.chatLogKeep());
        executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "HuHoBot-ChatLog");
            thread.setDaemon(true);
            return thread;
        });
    }

    public void stop() {
        stopped = true;
        if (executor != null) executor.shutdownNow();
        executor = null;
        inFlight.clear();
        lastRequestAt.clear();
    }

    @Override
    public boolean handle(String groupOpenId, String playerFilter, int page, ChatLogReply reply) {
        if (!config.chatLogEnabled()) {
            reply.text("聊天记录查询已在配置中关闭（chat-log.enabled=false）。");
            return true;
        }
        long now = System.currentTimeMillis();
        long cooldown = config.chatLogCooldownSeconds() * 1000;
        Long last = lastRequestAt.get(groupOpenId);
        if (last != null && now - last < cooldown) { reply.busy(); return true; }
        if (!inFlight.add(groupOpenId)) { reply.busy(); return true; }
        lastRequestAt.put(groupOpenId, now);
        ExecutorService worker = executor;
        if (worker == null) {
            inFlight.remove(groupOpenId);
            reply.text("聊天记录功能未就绪。");
            return true;
        }
        int pageSize = config.chatLogPageSize();
        int maxLength = config.chatLogMaxLength();
        String serverName = config.serverName();
        try {
            worker.execute(() -> {
                try {
                    if (stopped) return;
                    ChatLogStore.Result result = ChatLogStore.page(playerFilter, page, pageSize, maxLength);
                    if (result.totalPages >= 1 && page > result.totalPages) {
                        reply.outOfRange(page, result.totalPages);
                        return;
                    }
                    byte[] png = ChatLogRenderer.INSTANCE.render(serverName, result.entries, result.page,
                        result.totalPages, result.totalEntries, playerFilter, maxLength);
                    reply.image(png, " ");
                } catch (Throwable error) {
                    plugin.log_error("聊天记录渲染失败: " + error.getMessage());
                    reply.failed(error.getMessage() != null ? error.getMessage() : "unknown");
                } finally {
                    inFlight.remove(groupOpenId);
                }
            });
        } catch (Throwable error) {
            inFlight.remove(groupOpenId);
            reply.failed(error.getMessage() != null ? error.getMessage() : "queue closed");
        }
        return true;
    }
}
