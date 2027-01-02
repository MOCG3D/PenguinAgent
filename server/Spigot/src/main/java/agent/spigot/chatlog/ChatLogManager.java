package agent.spigot.chatlog;

import agent.chatlog.ChatLogHandler;
import agent.chatlog.ChatLogReply;
import agent.chatlog.ChatLogStore;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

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
        final String filter = playerFilter;
        return submit(groupOpenId, page, reply,
            result -> filter == null || filter.trim().isEmpty()
                ? "服务器聊天记录" : filter + " 的聊天记录",
            () -> ChatLogStore.page(filter, page, config.chatLogPageSize(), config.chatLogMaxLength()));
    }

    @Override
    public boolean handleExclude(String groupOpenId, List<String> excluded, int page, ChatLogReply reply) {
        if (excluded == null || excluded.isEmpty()) return false;
        final Set<String> lower = new HashSet<>();
        for (String name : excluded) {
            if (name != null && !name.trim().isEmpty()) lower.add(name.trim().toLowerCase(java.util.Locale.ROOT));
        }
        final String label = "聊天记录（排除 " + String.join("、", excluded) + "）";
        return submit(groupOpenId, page, reply, result -> label,
            () -> ChatLogStore.pageFiltered(
                e -> !lower.contains(e.name.toLowerCase(java.util.Locale.ROOT)),
                page, config.chatLogPageSize(), config.chatLogMaxLength()));
    }

    @Override
    public boolean handleRegex(String groupOpenId, Pattern pattern, String patternLabel, int page, ChatLogReply reply) {
        if (pattern == null) return false;
        final String label = "聊天记录（筛选 " + (patternLabel == null ? "" : patternLabel) + "）";
        return submit(groupOpenId, page, reply, result -> label,
            () -> ChatLogStore.pageFiltered(e -> {
                String target = e.name + ": " + e.message;
                if (target.length() > 400) target = target.substring(0, 400); // 防灾难性回溯的长输入
                return pattern.matcher(target).find();
            }, page, config.chatLogPageSize(), config.chatLogMaxLength()));
    }

    /** 三类查询共用的限速 + 单线程渲染管线。 */
    private boolean submit(String groupOpenId, int requestedPage, ChatLogReply reply,
                           Function<ChatLogStore.Result, String> titleOf,
                           Supplier<ChatLogStore.Result> query) {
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
        final String serverName = config.serverName();
        try {
            worker.execute(() -> {
                try {
                    if (stopped) return;
                    ChatLogStore.Result result = query.get();
                    if (result.totalPages >= 1 && requestedPage > result.totalPages) {
                        reply.outOfRange(requestedPage, result.totalPages);
                        return;
                    }
                    int maxLength = config.chatLogMaxLength();
                    byte[] png = ChatLogRenderer.renderWithTitle(serverName, result.entries, result.page,
                        result.totalPages, result.totalEntries, titleOf.apply(result), maxLength);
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
