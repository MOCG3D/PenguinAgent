package agent.spigot.onlinelist;

import agent.monitor.OnlineHistoryStore;
import agent.onlinelist.OnlineListHandler;
import agent.onlinelist.OnlineListImageReply;
import agent.spigot.HuHoBotSpigot;
import agent.spigot.manager.ConfigManager;
import agent.tools.Cancelable;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.io.File;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * 在线列表渲染与发送管线。
 *
 * 把 `查在线` 命令的图片逻辑从 MOTD 外部 API 改为本地渲染：
 * 捕获玩家快照 → 下载皮肤头像 → 渲染 PNG → 通过 reply 回调发回 QQ。
 *
 * 在 agent.onlinelist.OnlineListBridge 中注册后，
 * `查在线` 命令即可走本地渲染；online-list.enabled=false 时自动回退到 MOTD 图片。
 */
public class OnlineListManager implements OnlineListHandler {
    private final HuHoBotSpigot plugin;
    private final ConfigManager config;
    private final Set<String> inFlightGroups = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, Long> lastRequestAt = new ConcurrentHashMap<>();

    private ExecutorService renderExecutor;
    private ExecutorService skinExecutor;
    private AvatarCache avatarCache;
    private OnlineListRenderer renderer;
    private Thread statusThread;
    private HistoryEvents historyEvents;
    private final ConcurrentHashMap<UUID, OnlineListPlayer> playerRows = new ConcurrentHashMap<>();
    private Cancelable sampler;
    private volatile boolean stopped;

    public OnlineListManager(HuHoBotSpigot plugin, ConfigManager config) {
        this.plugin = plugin;
        this.config = config;
    }

    @Override
    public boolean handle(String groupOpenId, int requestedPage, OnlineListImageReply reply) {
        return handleQuery(groupOpenId, requestedPage, reply);
    }

    private CompletableFuture<Void> refreshPlayers() {
        List<Player> online = new ArrayList<>(plugin.getServer().getOnlinePlayers());
        Set<UUID> present = new HashSet<>();
        for (Player player : online) present.add(player.getUniqueId());
        playerRows.keySet().retainAll(present);
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (Player player : online) {
            futures.add(agent.spigot.manager.FoliaScheduler.entityFuture(plugin, player, () -> {
                if (!stopped && player.isOnline()) {
                    playerRows.put(player.getUniqueId(), capturePlayer(player));
                }
                return null;
            }));
        }
        return CompletableFuture.allOf(futures.toArray(new CompletableFuture[0]));
    }

    public void start() {
        stopped = false;
        OnlineHistoryStore.configureAsync(plugin.getDataDirectory());
        int threads = Math.min(Math.max(config.onlineListSkinDownloadThreads(), 1), 12);
        renderExecutor = Executors.newSingleThreadExecutor(namedThreads("HuHoBotOnlineList-Render"));
        skinExecutor = Executors.newFixedThreadPool(threads, namedThreads("HuHoBotOnlineList-Skin"));
        avatarCache = new AvatarCache(
            skinExecutor,
            config.onlineListSkinTimeoutMs(),
            config.onlineListSkinTimeoutMs(),
            config.onlineListSkinCacheSize(),
            // Offline servers have no authoritative textures; sites would only guess.
            agent.spigot.onlinelist.SkinPolicy.remoteLookupsEnabled(config.onlineListSkinEnabled(),
                plugin.getServer().getOnlineMode(), config.offlineDefaultSkins()),
            java.util.Collections.emptyList(),
            config.onlineListSkinSources(),
            null
        );
        try {
            renderer = new OnlineListRenderer(
                avatarCache,
                config.onlineListRenderColumns(),
                config.onlineListRenderFontFamily(),
                config.onlineListRenderFooterText(),
                plugin.getProtocolSummary(),
                config.onlineListMaxRenderPlayers(),
                config.onlineListCustomLines(),
                config.onlineListTitle()
            );
            try { renderer.setNameLayout(config.onlineListNameLayout()); } catch (Throwable ignored) { }
        } catch (Throwable error) {
            // 底图资源缺失/损坏时不中断插件启动，仅关闭本地渲染能力
            plugin.log_warning("在线列表渲染器初始化失败，查在线将回退到 MOTD 图片: " + error.getMessage());
            return;
        }
        historyEvents = new HistoryEvents(plugin.getServer(),
            p -> agent.spigot.manager.FoliaScheduler.forEntity(plugin, p, (Runnable) () -> {
                if (!stopped) playerRows.put(p.getUniqueId(), capturePlayer(p));
            }),
            p -> playerRows.remove(p.getUniqueId())
        );
        plugin.getServer().getPluginManager().registerEvents(historyEvents, plugin);
        refreshPlayers();
        sampler = agent.spigot.manager.FoliaScheduler.runTimer(plugin, 20, 40, (Runnable) this::refreshPlayers);
        OnlineHistoryStore.record(plugin.getServer().getOnlinePlayers().size());
        plugin.log_info("在线列表渲染器已就绪（亮色 · 玩家优先 · 侧栏）");
        // 后台刷新本服状态（Server List Ping → 真实 MOTD / 图标），30 秒一次
        statusThread = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try { SelfStatusPing.refresh(plugin.getServer().getPort()); } catch (Throwable ignored) { }
                try {
                    Thread.sleep(30_000L);
                } catch (InterruptedException ignored) {
                    return;
                }
            }
        }, "HuHoBot-StatusPing");
        statusThread.setDaemon(true);
        statusThread.start();
    }

    /** 重载时只发出取消信号，不等待网络/图像线程，以免把服务器 tick 卡在 join 上。 */
    public void stop() {
        stopped = true;
        if (sampler != null) { sampler.cancel(); sampler = null; }
        playerRows.clear();
        Thread status = statusThread;
        if (status != null) status.interrupt();
        statusThread = null;
        SelfStatusPing.cancelRefresh();
        if (historyEvents != null) {
            org.bukkit.event.HandlerList.unregisterAll(historyEvents);
            historyEvents = null;
        }
        if (avatarCache != null) { avatarCache.close(); avatarCache = null; }
        if (renderExecutor != null) renderExecutor.shutdownNow();
        if (skinExecutor != null) skinExecutor.shutdownNow();
        inFlightGroups.clear();
        lastRequestAt.clear();
    }

    /**
     * 查在线命令的图片回复入口。
     *
     * @param groupOpenId 请求群
     * @param requestedPage 页码（1-based）
     * @param reply 图片回复回调，OnlineListImageReply 封装了事件上下文
     * @return true 表示请求已受理；false 表示在线列表渲染未启用
     */
    public boolean handleQuery(String groupOpenId, int requestedPage, OnlineListImageReply reply) {
        if (!config.onlineListEnabled()) return false;

        ServerSnapshot complete = captureSnapshotAsync();
        if (complete == null) {
            reply.failed("无法获取在线玩家快照");
            return true;
        }
        int totalPlayers = complete.getTotalOnlinePlayers();
        int pageSize = config.onlineListPageSize();
        int pages = OnlineListPages.totalPages(totalPlayers, pageSize);
        if (requestedPage < 1 || requestedPage > pages) {
            reply.outOfRange(requestedPage, pages);
            return true;
        }

        long now = System.currentTimeMillis();
        long cooldownMs = Math.max(config.onlineListCooldownSeconds(), 0) * 1000L;
        Long previous = lastRequestAt.get(groupOpenId);
        if (previous != null && now - previous < cooldownMs) {
            reply.busy();
            return true;
        }
        if (!inFlightGroups.add(groupOpenId)) {
            reply.busy();
            return true;
        }
        lastRequestAt.put(groupOpenId, now);

        ServerSnapshot snapshot = OnlineListPages.page(complete, requestedPage, pageSize);
        OnlineListRenderer activeRenderer = this.renderer;
        if (activeRenderer == null) {
            // 渲染器未就绪：放弃本次请求，让桥接返回 false，命令回退到 MOTD 图片
            inFlightGroups.remove(groupOpenId);
            return false;
        }

        renderExecutor.execute(() -> {
            try {
                byte[] png = activeRenderer.render(snapshot);
                if (stopped) return;
                if (png.length > config.onlineListImageMaxBytes()) {
                    reply.failed("图片超出大小限制: " + png.length + " bytes");
                    return;
                }
                reply.image(png);
                // 超出单图上限：图片只画前 max-render-players 位，其余用 Markdown 文字补全
                int maxRender = config.onlineListMaxRenderPlayers();
                if (snapshot.getPlayers().size() > maxRender) {
                    StringBuilder listed = new StringBuilder();
                    for (int i = 0; i < snapshot.getPlayers().size(); i++) {
                        if (i > 0) listed.append('\n');
                        listed.append("- ").append(snapshot.getPlayers().get(i).getName());
                    }
                    reply.text("**在线玩家 " + snapshot.getTotalOnlinePlayers() + " / "
                        + snapshot.getMaxPlayers() + "**\n" + listed + "\n\n（图中仅显示前 "
                        + maxRender + " 位）");
                }
            } catch (Throwable error) {
                plugin.log_warning("在线列表渲染失败: " + error.getMessage());
                reply.failed("在线列表渲染失败: " + error.getMessage());
            } finally {
                inFlightGroups.remove(groupOpenId);
            }
        });
        return true;
    }

    /**
     * 在主线程捕获在线玩家快照；不在主线程时阻塞等待主线程执行（最多 5 秒）。
     * 获取失败时返回 null。
     */
    public ServerSnapshot captureSnapshotAsync() {
        try {
            if (agent.spigot.manager.FoliaScheduler.isFolia()) {
                CompletableFuture<Void> refreshing = refreshPlayers();
                if (!agent.spigot.manager.FoliaScheduler.isTickThread()) {
                    refreshing.get(5, TimeUnit.SECONDS);
                }
                return captureSnapshot();
            }
            if (Bukkit.isPrimaryThread()) return captureSnapshot();
            return agent.spigot.manager.FoliaScheduler.globalFuture(plugin,
                () -> captureSnapshot()).get(5, TimeUnit.SECONDS);
        } catch (Throwable error) {
            plugin.log_warning("在线列表快照获取失败: " + error.getMessage());
            return null;
        }
    }

    private Double readTps() {
        try {
            for (java.lang.reflect.Method method : plugin.getServer().getClass().getMethods()) {
                if (method.getName().equals("getTPS")) {
                    Object values = method.invoke(plugin.getServer());
                    if (values instanceof double[] && ((double[]) values).length > 0) {
                        return ((double[]) values)[0];
                    }
                    return null;
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private Double readMspt() {
        try {
            for (java.lang.reflect.Method method : plugin.getServer().getClass().getMethods()) {
                String name = method.getName();
                if (name.equals("getAverageTickTime") || name.equals("getAverageTickTimeNanos")) {
                    Object value = method.invoke(plugin.getServer());
                    double number = value instanceof Number ? ((Number) value).doubleValue() : 0.0;
                    if (name.endsWith("Nanos")) return number / 1_000_000.0;
                    return number;
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 在主线程捕获在线玩家快照。 */
    public ServerSnapshot captureSnapshot() {
        List<OnlineListPlayer> players;
        if (agent.spigot.manager.FoliaScheduler.isFolia()) {
            for (Player p : plugin.getServer().getOnlinePlayers()) {
                if (agent.spigot.manager.FoliaScheduler.owns(p)) {
                    playerRows.put(p.getUniqueId(), capturePlayer(p));
                }
            }
            Set<UUID> online = new HashSet<>();
            for (Player p : plugin.getServer().getOnlinePlayers()) online.add(p.getUniqueId());
            players = new ArrayList<>();
            for (OnlineListPlayer row : playerRows.values()) {
                if (online.contains(UUID.fromString(row.getUuid()))) players.add(row);
            }
        } else {
            players = new ArrayList<>();
            for (Player p : plugin.getServer().getOnlinePlayers()) players.add(capturePlayer(p));
        }
        List<OnlineListPlayer> sorted = OnlineListPages.sorted(players);
        OnlineHistoryStore.record(sorted.size());
        Runtime runtime = Runtime.getRuntime();
        // 地址：优先 online-list.display.address（纯域名不带端口），其次 motd.server-ip；
        // 两者都未配置时不显示（不做自动探测，避免暴露公网 IP）。
        String address = config.onlineListAddress();
        SelfStatusPing.Info status = SelfStatusPing.cached();
        String brand = config.onlineListBrand();
        if (brand == null || brand.trim().isEmpty()) {
            try { brand = plugin.getServer().getName(); } catch (Throwable ignored) { brand = ""; }
        }
        String bukkitVersion = "";
        try { bukkitVersion = plugin.getServer().getBukkitVersion(); } catch (Throwable ignored) { }
        String protocol = status != null && status.getProtocol() != null
            ? status.getProtocol().toString() : "";
        String protocolSummary = "";
        try { protocolSummary = plugin.getProtocolSummary(); } catch (Throwable ignored) { }
        return new ServerSnapshot(
            config.serverName(),
            plugin.getServer().getMaxPlayers(),
            sorted.size(),
            sorted,
            System.currentTimeMillis(),
            1,
            1,
            resolveMotd(),
            loadServerIcon(),
            address,
            0,
            brand != null ? brand : "",
            bukkitVersion,
            protocol,
            protocolSummary != null ? protocolSummary : "",
            readTps(),
            readMspt(),
            (runtime.totalMemory() - runtime.freeMemory()) / 1_048_576L,
            runtime.maxMemory() / 1_048_576L,
            false,
            config.onlineListTitle()
        );
    }

    private OnlineListPlayer capturePlayer(Player player) {
        String adminPermission = config.onlineListAdminPermission();
        List<String> adminGroups = config.onlineListAdminGroups();
        boolean showPrefix = config.onlineListShowPrefix();
        boolean showSuffix = config.onlineListShowSuffix();
        boolean administrator = player.isOp()
            || (!adminPermission.isEmpty() && player.hasPermission(adminPermission))
            || (!adminGroups.isEmpty()
                && agent.spigot.onlinelist.LuckPermsBridge.inGroups(player.getUniqueId(), adminGroups));
        agent.spigot.onlinelist.NameMeta.Parts metadata = agent.spigot.onlinelist.NameMeta.read(player,
            config.onlineListPrefixTemplate(), config.onlineListSuffixTemplate());
        String prefix = showPrefix ? metadata.getPrefix() : "";
        String suffix = showSuffix ? metadata.getSuffix() : "";
        String skinUrl;
        try {
            skinUrl = SkinResolver.resolve(player);
        } catch (Exception ignored) {
            skinUrl = null;
        }
        // 拿不到皮肤纹理时（离线模式常见），改用头像 API 直链；
        // 完全失败时渲染器使用内置默认头像，永不留空。
        String headUrl = ""; // 站点回退在受限的皮肤线程中按来源链完成
        int ping = -1;
        try {
            Object value = SkinResolver.call(player, "getPing");
            if (value instanceof Number) ping = ((Number) value).intValue();
        } catch (Throwable ignored) { }
        String display = metadata.explicit
            ? prefix + player.getName() + suffix
            : NameFormat.resolve(player, prefix, suffix);
        return new OnlineListPlayer(
            player.getName(),
            player.getUniqueId().toString(),
            skinUrl,
            administrator,
            showPrefix ? prefix : "",
            showSuffix ? suffix : "",
            headUrl,
            ping,
            display
        );
    }

    /**
     * MOTD：优先 config.yml 的 motd.text；
     * 否则用 Server List Ping 拿到的真实 MOTD（能反映 MiniMOTD 等插件改写、
     * 彩色 hex 代码，与玩家在多人列表里看到的一致）；最后回退 server.properties。
     */
    private String resolveMotd() {
        String configured = config.motdText();
        if (configured != null && !configured.trim().isEmpty()) return configured;
        SelfStatusPing.Info status = SelfStatusPing.cached();
        if (status != null && status.getMotd() != null && !status.getMotd().isEmpty()) {
            return status.getMotd();
        }
        try { return plugin.getServer().getMotd(); } catch (Throwable ignored) { return ""; }
    }

    /**
     * 服务器图标：优先 Server List Ping 下发的 favicon（与多人列表一致，
     * 支持服务端插件/自定义图标），其次读服务端根目录 server-icon.png。
     */
    private BufferedImage loadServerIcon() {
        try {
            SelfStatusPing.Info status = SelfStatusPing.cached();
            if (status != null && status.getIcon() != null) return status.getIcon();
            List<File> candidates = new ArrayList<>();
            candidates.add(new File(plugin.getServer().getWorldContainer(), "server-icon.png"));
            File parent = plugin.getDataFolder().getParentFile();
            candidates.add(new File(parent != null ? parent.getParentFile() != null
                ? parent.getParentFile() : parent : plugin.getDataFolder(), "server-icon.png"));
            candidates.add(new File(plugin.getServer().getWorldContainer().getParentFile() != null
                ? plugin.getServer().getWorldContainer().getParentFile()
                : plugin.getServer().getWorldContainer(), "server-icon.png"));
            List<File> distinct = new ArrayList<>();
            for (File candidate : candidates) {
                if (!distinct.contains(candidate)) distinct.add(candidate);
            }
            File file = null;
            for (File candidate : distinct) {
                if (candidate.isFile()) { file = candidate; break; }
            }
            if (file == null) return null;
            BufferedImage icon = javax.imageio.ImageIO.read(file);
            if (icon == null || icon.getWidth() != 64 || icon.getHeight() != 64) return null;
            return icon;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private ThreadFactory namedThreads(String prefix) {
        AtomicInteger index = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, prefix + "-" + index.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }
}
