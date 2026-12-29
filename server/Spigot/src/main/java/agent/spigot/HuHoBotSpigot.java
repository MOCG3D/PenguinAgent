package agent.spigot;

import agent.HuHoBot;
import agent.QClient;
import agent.adapter.api.MsgPack;
import agent.addon.Addon;
import agent.addon.AddonManager;
import agent.ai.AgentCommandMode;
import agent.chatlog.ChatLogStore;
import agent.events.commands.BaseCommand;
import agent.provider.CustomCommandDetail;
import agent.provider.HExecution;
import agent.events.commands.CustomCommandRegistry;
import agent.events.commands.RegisteredCommand;
import agent.monitor.DailyReportTask;
import agent.monitor.OnlineHistoryStore;
import agent.onlinelist.OnlineListBridge;
import agent.provider.StartupBanner;
import agent.spigot.commands.AtCommand;
import agent.spigot.commands.BukkitConsoleSender;
import agent.spigot.commands.CommandOutputAppender;
import agent.spigot.commands.GameCommandRoutes;
import agent.spigot.commands.HuHoBotCommand;
import agent.spigot.commands.HybridCommandExecutor;
import agent.spigot.commands.QqBindCommand;
import agent.spigot.commands.SendCommand;
import agent.spigot.events.AccountLockGuard;
import agent.spigot.events.ForceBindGuard;
import agent.spigot.events.GameChat;
import agent.spigot.events.OnBotCommand;
import agent.spigot.events.OnBotRecvMsg;
import agent.spigot.integration.PlaceholderApiSupport;
import agent.spigot.inventory.ArmorVisualBukkit;
import agent.spigot.inventory.InventoryRenderer;
import agent.spigot.inventory.InventorySnapshot;
import agent.spigot.inventory.OfflineInventorySnapshots;
import agent.spigot.manager.ConfigManager;
import agent.spigot.manager.FoliaScheduler;
import agent.spigot.manager.ProxyBridge;
import agent.spigot.manager.QrLoginManager;
import agent.spigot.manager.ReloadGate;
import agent.spigot.manager.ServerMode;
import agent.spigot.manager.ServerNotifyManager;
import agent.spigot.onlinelist.OnlineListManager;
import agent.spigot.onlinelist.SkinDiskCache;
import agent.spigot.onlinelist.SkinPolicy;
import agent.spigot.scripting.ScriptAddonLoader;
import agent.state.GroupCommandConfigStore;
import agent.tools.Cancelable;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import io.github.kloping.qqbot.entities.ex.Keyboard;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.Statistic;
import org.bukkit.command.Command;
import org.bukkit.command.CommandMap;
import org.bukkit.command.PluginCommand;
import org.bukkit.inventory.ItemStack;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

public class HuHoBotSpigot extends JavaPlugin implements HuHoBot {
    private static final long FORCE_BIND_CHECK_DELAY_MS = 15_000L;
    /** 与 ConfigManager 保持一致的面板隐藏默认值（仅用于 WebUI 展示）。 */
    private static final java.util.Set<String> COMMANDS_HIDDEN_FROM_MENU_WEBUI = new java.util.HashSet<>(java.util.Arrays.asList(
        "blockMotd", "unblockMotd", "压缩", "压缩token", "压缩保留", "删除信息", "锁定", "解除锁定"));
    private static volatile HuHoBotSpigot instance;

    public static HuHoBotSpigot getInstance() { return instance; }

    private final File runtimeDataFolder = new File(getDataFolder(), "data");
    private final ExecutorService reloadExecutor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "HuHoBot-ReloadIO");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService assetExecutor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "HuHoBot-RenderAssets");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean reloadBusy = new AtomicBoolean(false);
    private final AtomicBoolean reloadQueued = new AtomicBoolean(false);
    private final AtomicBoolean fullRestartQueued = new AtomicBoolean(false);
    /** 保护 reloadBusy 与两个合并标记之间的“检查-设置”，避免请求与收尾线程互相错过。 */
    private final Object reloadLock = new Object();
    private final ReloadGate reloadGate = new ReloadGate();
    /** 定时群管审查 + 自动群报（ai.yml chat-ai.auto-audit / auto-digest）。 */
    private final agent.spigot.monitor.AutoAuditScheduler autoAuditScheduler =
        new agent.spigot.monitor.AutoAuditScheduler();
    private final agent.spigot.monitor.PerformanceWatcher performanceWatcher =
        new agent.spigot.monitor.PerformanceWatcher(this);
    private final agent.spigot.monitor.OtaUpdater otaUpdater =
        new agent.spigot.monitor.OtaUpdater(this);
    private volatile boolean stopping = false;

    private volatile ConfigManager configManager;
    private volatile agent.diagnostics.StartupDiagnostics startupDiagnostics;
    private volatile boolean runtimeReady;

    public boolean isRuntimeReady() { return runtimeReady; }
    private ServerNotifyManager serverNotifyManager;
    private OfflineInventorySnapshots offlineInventorySnapshots;
    /** 玩家活跃统计（在线日历/签到/击杀死亡），绑定卡片使用；可空以便降级。 */
    private agent.render.ActivityStore activityStore;
    private ScriptAddonLoader scriptAddonLoader;
    private OnlineListManager onlineListManager;
    private agent.spigot.chatlog.ChatLogManager chatLogManager;
    private volatile GameCommandRoutes gameRoutes = new GameCommandRoutes();
    private CommandMap runtimeCommandMap;
    private Command fallbackCommand;
    private volatile Boolean paperServer;
    private volatile CommandMap commandMapCache;
    private static final Map<Material, String> MATERIAL_CN = buildMaterialCn();

    public ScriptAddonLoader getScriptAddonLoader() { return scriptAddonLoader; }

    public agent.render.ActivityStore getActivityStore() { return activityStore; }

    public boolean isPerformanceNotifyEnabled() { return configManager.performanceNotifyEnabled(); }

    /** ai.yml 通用整型读取（定时审查/群报等新键；ConfigManager 代理）。 */
    public int getAiConfigInt(String path, int def) { return configManager.aiConfigInt(path, def); }

    public double getPerformanceTpsThreshold() { return configManager.performanceTpsThreshold(); }

    public double getPerformanceMemoryThreshold() { return configManager.performanceMemoryThreshold(); }

    private boolean configReady() { return configManager != null; }

    /** Agent Pro 扩展桥：AI 实时编写 JS/Lua 扩展并热加载（agent-pro.enabled 时启用）。 */
    @Override
    public agent.ai.ExtensionBridge getExtensionBridge() {
        if (!configReady() || !configManager.isAgentProEnabled()) return null;
        return scriptAddonLoader == null ? null : new agent.spigot.scripting.SpigotExtensionBridge(scriptAddonLoader);
    }

    /** Agent Pro 模式开关（agent.yml agent-pro.enabled）。 */
    @Override
    public boolean isAgentProEnabled() {
        return configReady() && configManager.isAgentProEnabled();
    }

    @Override
    public boolean isQqMockGateway() {
        return configReady() && configManager.qqMockGateway();
    }

    @Override
    public void onEnable() {
        instance = this;
        // 无头环境兜底：所有图片渲染（查在线/背包/聊天记录）都走 Java2D 软件渲染。
        // 必须在任何 AWT 类初始化之前设置，否则字体/Toolkit 初始化会因 "no screen devices" 失败。
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true");
        }
        if (readPluginYamlSwitch("foiladebug")) getLogger().fine("Scheduler diagnostics active");
        showBanner(false);
        startupDiagnostics = new agent.diagnostics.StartupDiagnostics(
            new File(runtimeDataFolder, "logs/startup-debug.log"), this::log_info);
        // Do not wait on this worker: config upgrade and migration can touch many files.
        reloadExecutor.execute(() -> {
            try {
                prepareStartup();
                if (stopping) return;
                FoliaScheduler.runNow(this, () -> {
                    if (stopping || !isEnabled()) return;
                    try {
                        startupDiagnostics.step("platform-activation", this::activateStartup);
                        startupDiagnostics.close();
                    }
                    catch (Throwable error) { startupFailed(error); }
                });
            } catch (Throwable error) {
                if (!stopping) startupFailed(error);
            }
        });
        log_info("启动准备已移至后台；不会阻塞服务器主线程。诊断：data/logs/startup-debug.log");
    }

    private void startupFailed(Throwable error) {
        agent.diagnostics.StartupDiagnostics diagnostics = startupDiagnostics;
        if (diagnostics != null) { diagnostics.failure(error); diagnostics.close(); }
        log_error("插件初始化失败，服务器继续运行；请查看启动诊断日志。");
        try {
            FoliaScheduler.runNow(this, () -> { if (!stopping) getServer().getPluginManager().disablePlugin(this); });
        } catch (Throwable ignored) { }
    }

    private void prepareStartup() {
        startupDiagnostics.step("data-layout", () -> {
            agent.state.DataLayout.migrate(getDataFolder(), this::log_info);
            runtimeDataFolder.mkdirs();
            SkinDiskCache.configure(getDataFolder());
        });
        startupDiagnostics.step("config-upgrade", () -> {
            configManager = new ConfigManager(this);
            configManager.initialize();
        });
        // 分支迁移：其它发行版/分支的 jar 直接替换为本分支时，自动迁移配置并矫正 URL
        agent.migration.BranchMigration.setFlatYamlLoader(file -> {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
            Map<String, String> out = new LinkedHashMap<>();
            for (String key : yaml.getKeys(true)) {
                Object value = yaml.get(key);
                if (value == null) continue;
                if (value instanceof org.bukkit.configuration.ConfigurationSection) continue;
                out.put(key, value instanceof List
                    ? com.alibaba.fastjson.JSON.toJSONString(value) : value.toString());
            }
            return out;
        });
        startupDiagnostics.step("branch-migration", () -> {
            boolean migrated = agent.migration.BranchMigration.run(getDataFolder(), configManager.getConfigFile(),
                (message) -> { log_info(message); return kotlin.Unit.INSTANCE; });
            if (migrated && configManager.prepareReloadFile()) configManager.activateReload();
        });
        FoliaScheduler.configure(configManager.serverModeOverride());
        startupDiagnostics.step("shared-state", () -> {
            agent.provider.BotShared.setInstance(this);
            GroupCommandConfigStore.configureDataDir(runtimeDataFolder);
            GroupCommandConfigStore.syncFolders(configManager.groupOpenIds());
            agent.messages.Messages.initialize(configManager.language());
            agent.state.PermissionGroupsStore.configure(runtimeDataFolder);
            agent.state.CommandMappingStore.refresh();
            agent.spigot.manager.ConfigGuide.ensure(runtimeDataFolder);
            activityStore = new agent.render.ActivityStore(new File(runtimeDataFolder, "activity.db"));
            activityStore.start();
            if (activityStore.getLastStartError() != null)
                log_warning("活动数据存储不可用；详见启动诊断日志");
        });
        startupDiagnostics.step("common-runtime", this::initializeRuntime);
    }

    /** Bukkit registration stays on its owning scheduler; file migration and DB open do not. */
    private void activateStartup() {
        ServerMode detectedMode = FoliaScheduler.mode();
        log_info("调度模式：" + detectedMode.name().toLowerCase(Locale.ROOT)
            + "（plugin.yml 声明不参与判断；compatibility.server-mode=" + pluginConfigMode() + "）");
        if (!getServer().getOnlineMode() && configManager.offlineDefaultSkins()) {
            log_info("检测到离线模式：查在线/背包默认使用内置皮肤，不向皮肤站请求贴图；安装皮肤插件后仍可显示其皮肤。");
        }
        warnIfUnsafeModerationMode();
        PlaceholderApiSupport.setup(this);
        // 内置字体先行：所有图片渲染(查在线/背包/皮肤)统一从这里选字体
        agent.spigot.scripting.ModuleDownloads.beginLifecycle();
        agent.spigot.manager.FontManager.initializeAsync(runtimeDataFolder,
            message -> log_info(message), message -> log_warning(message));
        // 全局网络代理 / 权限组 / 定时任务 / 入群自动审批
        agent.ai.ProxySupport.configure(configManager.proxyEnabled(), configManager.proxyType(),
            configManager.proxyHost(), configManager.proxyPort());
        // 在线人数历史（查在线图片的趋势折线图）
        OnlineHistoryStore.configureAsync(runtimeDataFolder);
        // 性能预警（TPS/内存持续异常与恢复时通报 QQ 群）
        performanceWatcher.start();
        // 每日群报（daily-report.enabled 时按设定时间推送）
        DailyReportTask.start(this);
        // 定时群管审查 + 自动群报（ai.yml chat-ai.auto-audit / auto-digest）
        autoAuditScheduler.start(this);
        // 强制 OTA（应急漏洞修补；未配置清单地址时完全静默）
        otaUpdater.start();
        // 退群自动解绑（轮询群成员列表，需 QQ 白名单能力）
        agent.ai.GroupMemberVerifier.start();
        agent.tasks.TimedTaskManager.configure(runtimeDataFolder);
        agent.ai.JoinApproveManager.start();
        ProxyBridge.initialize(this, configManager.proxyBridgeEnabled());
        initializeInventoryRenderer();
        initializeOnlineListRenderer();
        restartChatLogRenderer();
        offlineInventorySnapshots = new OfflineInventorySnapshots(this);
        offlineInventorySnapshots.start();
        startBridgeServer();
        // 外部变量（PlaceholderAPI）：背包图片文本支持 %...% 变量（复用既有反射接入，在线玩家才解析）
        InventoryRenderer.externalVariableResolver = (playerName, text) ->
            PlaceholderApiSupport.apply(playerName, text);
        if (activityStore != null) {
            getServer().getPluginManager().registerEvents(
                new agent.spigot.inventory.ActivityListener(activityStore), this);
        }
        serverNotifyManager = new ServerNotifyManager(this, configManager);
        serverNotifyManager.onServerStarted();
        scheduleForceBindCheck();
        logCommandExecutor();
        HuHoBotCommand command = new HuHoBotCommand(this);
        PluginCommand huhobot = getCommand("huhobot");
        if (huhobot != null) {
            huhobot.setExecutor(command);
            huhobot.setTabCompleter(command);
        } else {
            log_error("无法注册 /huhobot 命令，请检查 plugin.yml");
        }
        getServer().getPluginManager().registerEvents(new GameChat(), this);
        getServer().getPluginManager().registerEvents(new ForceBindGuard(this), this);
        getServer().getPluginManager().registerEvents(new AccountLockGuard(this), this);
        AtCommand atCommand = new AtCommand();
        PluginCommand at = getCommand("at");
        if (at != null) {
            at.setExecutor(atCommand);
            at.setTabCompleter(atCommand);
        }
        QqBindCommand qqBindCommand = new QqBindCommand();
        PluginCommand qqbind = getCommand("qqbind");
        if (qqbind != null) {
            qqbind.setExecutor(qqBindCommand);
        } else {
            log_error("无法注册 /qqbind 命令，请检查 plugin.yml");
        }
        SendCommand sendCommand = new SendCommand(this);
        PluginCommand send = getCommand("send");
        if (send != null) {
            send.setExecutor(sendCommand);
            send.setTabCompleter(sendCommand);
        } else {
            log_error("无法注册 /send 命令，请检查 plugin.yml");
        }
        setupCommandConflictFallback();
        getServer().getPluginManager().registerEvents(new org.bukkit.event.Listener() {
            @org.bukkit.event.EventHandler
            public void loaded(org.bukkit.event.server.ServerLoadEvent event) {
                setupCommandConflictFallback();
            }

            @org.bukkit.event.EventHandler
            public void commands(org.bukkit.event.player.PlayerCommandSendEvent event) {
                org.bukkit.entity.Player player = event.getPlayer();
                if (player.hasPermission("huhobot.command")) return;
                for (String route : gameRoutes.handover) {
                    if (player.hasPermission(HuHoBotCommand.permissionFor(route))) return;
                }
                CommandMap map = runtimeCommandMap;
                if (map == null) return;
                event.getCommands().removeIf(key -> {
                    Command found = map.getCommand(key);
                    return found != null && (found == fallbackCommand || found == declaredCommand(map, "huhobot"));
                });
            }
        }, this);
        loadScriptAddons();
        runtimeReady = true;
        log_info("HuHoBot Penguin 已加载");
        new org.bstats.bukkit.Metrics(this, 34268);
    }

    /** Prepares trusted directory addons on a worker before activation. */
    private void loadScriptAddons() {
        ScriptAddonLoader loader = new ScriptAddonLoader(this);
        scriptAddonLoader = loader;
        loader.loadAllAsync().whenComplete((results, error) -> {
            if (!isEnabled()) return;
            if (error != null) {
                log_warning("扩展后台准备失败: " + messageOf(error));
            } else {
                int ok = 0, fail = 0, skipped = 0;
                for (agent.spigot.scripting.ScriptLoadResult result : results) {
                    if (result.skipped()) skipped++;
                    else if (result.success()) ok++;
                    else fail++;
                }
                log_info("脚本扩展后台准备完成：成功 " + ok + "，失败 " + fail + "，跳过 " + skipped);
            }
        });
    }

    @Override
    public void onDisable() {
        stopping = true;
        runtimeReady = false;
        agent.diagnostics.StartupDiagnostics diagnostics = startupDiagnostics;
        if (diagnostics != null) diagnostics.close();
        ProxyBridge.shutdown();
        try { agent.spigot.scripting.AddonSources.closeAll(); } catch (Throwable ignored) { }
        try { agent.spigot.scripting.ModuleDownloads.stop(); } catch (Throwable ignored) { }
        stopping = true;
        // 停机后不会再有一轮重载能结算等待者，直接放行，避免 HTTP 线程空等 30 秒。
        reloadGate.cancelAll();
        if (runtimeCommandMap != null) removeFallbackCommand(runtimeCommandMap);
        try { reloadExecutor.shutdownNow(); } catch (Throwable ignored) { }
        try { assetExecutor.shutdownNow(); } catch (Throwable ignored) { }
        try { agent.spigot.manager.FontManager.shutdown(); } catch (Throwable ignored) { }
        try { performanceWatcher.stop(); } catch (Throwable ignored) { }
        try { DailyReportTask.stop(); } catch (Throwable ignored) { }
        try { autoAuditScheduler.stop(); } catch (Throwable ignored) { }
        try { otaUpdater.stop(); } catch (Throwable ignored) { }
        // 必须赶在 shutdownRuntime() 关掉 QQ 连接之前发送，否则关机通知发不出去。
        if (serverNotifyManager != null) serverNotifyManager.onServerStopping();
        ScriptAddonLoader loader = scriptAddonLoader;
        try {
            if (loader != null) loader.shutdownAsync();
        } catch (Throwable error) {
            log_error("卸载脚本扩展失败: " + messageOf(error));
        }
        scriptAddonLoader = null;
        if (chatLogManager != null) chatLogManager.stop();
        if (agent.chatlog.ChatLogBridge.getHandler() == chatLogManager) {
            agent.chatlog.ChatLogBridge.handler = null;
        }
        chatLogManager = null;
        if (offlineInventorySnapshots != null) offlineInventorySnapshots.close();
        try { stopBridgeServer(); } catch (Throwable ignored) { }
        try {
            if (activityStore != null) activityStore.stop();
        } catch (Throwable ignored) { }
        activityStore = null;
        agent.spigot.inventory.SkinFetcher.close();
        agent.ai.JoinApproveManager.stop();
        agent.ai.GroupMemberVerifier.stop();
        agent.tasks.TimedTaskManager.stop();
        agent.storage.SqliteStateStore.close();
        OnlineListBridge.handler = null;
        if (onlineListManager != null) onlineListManager.stop();
        onlineListManager = null;
        OnlineHistoryStore.closeAsync();
        instance = null;
        shutdownRuntime();
        CommandOutputAppender.removeInstance();
    }

    private void showBanner(boolean reloading) {
        for (String line : StartupBanner.lines(getPluginVersion(), getServer().getName(), reloading)) {
            log_info(line);
        }
    }

    private void logCommandExecutor() {
        boolean hybrid = "Hybrid".equalsIgnoreCase(configManager.commandSender());
        if (hybrid) log_info("已启用混合控制台命令执行器");
        else log_info("已启用模拟控制台命令执行器");
    }

    @Override
    public FileConfiguration getConfig() {
        return configReady() && configManager.currentConfig() != null
            ? configManager.currentConfig() : super.getConfig();
    }

    @Override
    public void reloadConfig() {
        if (configReady() && configManager.currentConfig() != null) reloadPluginConfig();
        else super.reloadConfig();
    }

    @Override
    public void saveConfig() {
        if (!configReady() || configManager.currentConfig() == null) { super.saveConfig(); return; }
        Map<String, Object> changes = configManager.pendingChanges();
        if (changes.isEmpty() || stopping) return;
        reloadExecutor.execute(() -> {
            try {
                configManager.updateFile(changes);
                requestConfigReload(false, null);
            } catch (Throwable error) {
                log_error("配置后台保存失败，原文件保留：" + messageOf(error));
            }
        });
    }

    @Override
    public void reloadPluginConfig() {
        requestConfigReload(false, null);
    }

    /**
     * 请求一轮配置重载。
     *
     * waiter 用于“保存后必须立刻读到新值”的调用方（WebUI、扫码登录）：只有当一轮
     * 在本次请求之后才开始的、并且成功把新快照切进内存的重载完成时才会被结算。
     * 该参数只允许由 reloadExecutor 线程（即刚写完配置文件之后）传入，否则轮次编号
     * 与 ConfigManager.prepareReloadFile 的执行顺序无法保证。
     */
    private void requestConfigReload(boolean fullRestart, CompletableFuture<Boolean> waiter) {
        if (stopping || !configReady()) {
            if (waiter != null) waiter.complete(false);
            return;
        }
        // 登记时必须记录“当前已开始的轮次数”：同一时间只有一轮在跑，先开始的那一轮
        // 可能已经读过旧文件，不能用来结算本次改动。
        if (waiter != null) reloadGate.track(reloadGate.snapshot(), waiter);
        // 占用与“合并标记”必须在同一把锁里做，否则会和 finishReloadQueue 互相错过。
        boolean claimed;
        synchronized (reloadLock) {
            if (reloadBusy.get()) {
                reloadQueued.set(true);
                if (fullRestart) fullRestartQueued.set(true);
                claimed = false;
            } else {
                reloadBusy.set(true);
                claimed = true;
            }
        }
        if (!claimed) {
            log_info("配置重载已在后台进行；本次请求已合并到下一轮");
            return;
        }
        try {
            if (FoliaScheduler.isGlobalThread()) showBanner(true);
            else submit(() -> { if (!stopping) showBanner(true); });
            log_info(fullRestart
                ? "正在后台准备完整重载，不会等待图片/网络线程"
                : "正在后台准备配置重载");
            reloadExecutor.execute(() -> {
                long round = reloadGate.markStarted();
                boolean prepared = configManager.prepareReloadFile();
                if (!prepared || stopping) {
                    reloadGate.settle(round, false);
                    finishReloadQueue();
                    return;
                }
                // runNow 自身也可能抛（调度器已关闭等）：那样这一轮永远不会有人结算，
                // 必须就地收尾，否则保存方要空等到超时。
                try {
                    FoliaScheduler.runNow(this, () -> {
                        boolean activated = false;
                        try {
                            if (stopping || !isEnabled()) return;
                            configManager.activateReload();
                            activated = true;
                            warnIfUnsafeModerationMode();
                            java.util.Set<String> changed = configManager.changedOnLastActivation();
                            boolean onlineChanged = fullRestart || anyChanged(changed, "serverName", "online-list", "motd");
                            boolean inventoryChanged = fullRestart || anyChanged(changed, "inventory", "online-list.skin");
                            boolean panelChanged = fullRestart || anyChanged(changed,
                                "bot.groups", "commands", "command-panel", "custom-commands", "language");
                            boolean proxyChanged = fullRestart || anyChanged(changed, "proxy");
                            boolean timerConfigChanged = fullRestart || anyChanged(changed, "binding.member-check", "join-approve");
                            boolean performanceChanged = fullRestart || anyChanged(changed, "server-notify.performance");
                            PlaceholderApiSupport.setup(this);
                            if (proxyChanged) ProxyBridge.initialize(this, configManager.proxyBridgeEnabled());
                            GroupCommandConfigStore.configureDataDir(runtimeDataFolder);
                            agent.state.CommandMappingStore.refresh();
                            agent.state.PermissionGroupsStore.reload();
                            submitAsync(() -> GroupCommandConfigStore.syncFolders(configManager.groupOpenIds()));
                            setupCommandConflictFallback();
                            if (fullRestart) QrLoginManager.stop();
                            if (inventoryChanged) initializeInventoryRendererAsync();
                            if (onlineChanged) initializeOnlineListRenderer();
                            if (fullRestart || anyChanged(changed, "chat-log")) restartChatLogRenderer();
                            CustomCommandRegistry.replace(getCustomCommands());
                            if (timerConfigChanged) {
                                agent.ai.GroupMemberVerifier.stop();
                                agent.ai.GroupMemberVerifier.start();
                                agent.ai.JoinApproveManager.stop();
                                agent.ai.JoinApproveManager.start();
                            }
                            // Timed tasks are data-file based; reconfigure on every config reload so edits
                            // made while the server is running are picked up and the previous timer is cancelled.
                            agent.tasks.TimedTaskManager.configure(runtimeDataFolder);
                            if (performanceChanged) performanceWatcher.start();
                            // 定时审查/群报重载（读 ai.yml 新开关与间隔）
                            autoAuditScheduler.reload(this);
                            submitAsync(() -> {
                                initializeMarkdownTemplates();
                                if (panelChanged) QClient.syncGroupPanels();
                            });
                            if (fullRestart) launchQqClient();
                            logCommandExecutor();
                            ensureForceBindAvailable();
                            if (fullRestart) {
                                submitAsync(() -> {
                                    try {
                                        agent.web.WebUiServer.stop();
                                        agent.web.WebUiServer.start();
                                    } catch (Throwable ignored) { }
                                });
                            }
                            log_info(fullRestart
                                ? "HuHoBot 完整重载已提交；图片资源继续在后台准备"
                                : "HuHoBot 配置已重载；图片资源继续在后台准备");
                        } catch (Throwable error) {
                            log_error("重载提交失败，保留当前运行状态：" + messageOf(error));
                        } finally {
                            // activated 只有在 activateReload() 真正换掉内存快照后才为 true：
                            // 后续的附属初始化即使失败，配置本身也已经生效，不能对保存方报失败。
                            reloadGate.settle(round, activated);
                            finishReloadQueue();
                        }
                    });
                } catch (Throwable error) {
                    log_error("无法提交主线程重载任务：" + messageOf(error));
                    reloadGate.settle(round, false);
                    finishReloadQueue();
                }
            });
        } catch (Throwable error) {
            // 本轮没能提交出去：先放掉自己这个等待者，别让 HTTP 线程空等到 30 秒。
            if (waiter != null) waiter.complete(false);
            // 执行器已关闭时其他在途等待者也等不到结算，一并放行。
            if (error instanceof java.util.concurrent.RejectedExecutionException) reloadGate.cancelAll();
            log_error("无法提交后台重载：" + messageOf(error));
            finishReloadQueue();
        }
    }

    private static boolean anyChanged(java.util.Set<String> changed, String... prefixes) {
        for (String path : changed) {
            for (String prefix : prefixes) {
                if (path.equals(prefix) || path.startsWith(prefix + ".")) return true;
            }
        }
        return false;
    }

    private void finishReloadQueue() {
        // 与 requestConfigReload 抢同一把锁：要么本次请求先设上合并标记（本轮一定会再跑一轮），
        // 要么这里先放开 busy（本次请求直接开跑），不存在两边都以为对方会处理的窗口。
        Boolean next;
        synchronized (reloadLock) {
            boolean queued = reloadQueued.compareAndSet(true, false);
            boolean full = fullRestartQueued.getAndSet(false);
            reloadBusy.set(false);
            next = (stopping || !queued) ? null : full;
        }
        if (next == null) return;
        if (FoliaScheduler.isGlobalThread()) requestConfigReload(next, null);
        else {
            try {
                FoliaScheduler.runNow(this, () -> { if (!stopping) requestConfigReload(next, null); });
            } catch (Throwable ignored) { }
        }
    }

    private void initializeInventoryRendererAsync() {
        agent.spigot.inventory.SkinFetcher.configure(
            configManager.onlineListSkinSources(), configManager.onlineListSkinTimeoutMs(),
            SkinPolicy.remoteLookupsEnabled(configManager.onlineListSkinEnabled(),
                getServer().getOnlineMode(), configManager.offlineDefaultSkins()),
            configManager.onlineListSkinCacheSize());
        boolean custom = configManager.customInventoryBackgroundEnabled();
        String inventory = configManager.customInventoryBackgroundFile();
        String ender = configManager.customEnderChestBackgroundFile();
        String fit = configManager.customInventoryBackgroundFit();
        try {
            assetExecutor.execute(() -> {
                if (stopping) return;
                try {
                    InventoryRenderer.init(runtimeDataFolder, custom, inventory, ender, fit,
                        configManager.texturePack());
                    if (!stopping) log_info("背包图片资源已在后台准备完成");
                } catch (Throwable error) {
                    if (!stopping) log_warning("背包图片资源准备失败：" + messageOf(error));
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException error) {
            if (!stopping) log_warning("背包图片资源队列已关闭：" + messageOf(error));
        }
    }

    /**
     * 覆写公共运行时的 QQ 启动逻辑：
     * 凭据为空时不再阻塞主线程，改为在后台开启扫码授权会话
     * （控制台与 WebUI 共用同一个会话），WebUI 照常启动。
     */
    @Override
    public void launchQqClient() {
        String appId = getBotAppId();
        String secret = getBotSecret();
        if (appId.trim().isEmpty() || secret.trim().isEmpty()) {
            log_info("未配置 bot.app-id / bot.secret，已开启扫码授权：扫描控制台二维码，或打开 WebUI「QQ 机器人」页面扫码");
            QrLoginManager.start(this);
            return;
        }
        submitAsync(() -> {
            try {
                QClient.launchClient(appId, secret, getQqBotLogFilePattern());
            } catch (Exception error) {
                log_error("QQ 机器人启动失败: " + messageOf(error));
            }
        });
    }

    /**
     * 启动后确认强制绑定是否可用。
     *
     * QQ 客户端是异步启动的，刚开启时通常还没连上，所以这里延迟一段时间再检查；
     * 连上则保持开启，未连上则由 ensureForceBindAvailable 自动关闭。
     */
    private void scheduleForceBindCheck() {
        if (!configManager.isForceBindEnabled()) return;
        // submitLater 的 delay 单位是 tick（20 tick = 1 秒）
        submitLater(FORCE_BIND_CHECK_DELAY_MS / 50L, this::ensureForceBindAvailable);
    }

    // ---------------------------------------------------------------- WebUI 扫码授权桥接

    @Override
    public agent.web.QrAuthState getQrAuthState() { return QrLoginManager.state(); }

    @Override
    public boolean startQrAuth() { return QrLoginManager.start(this); }

    @Override
    public boolean cancelQrAuth() { return QrLoginManager.stop(); }

    /**
     * 完整重启：注销 MC 命令 → 重新加载配置 → 重新注册命令 → 重启 QQ 客户端。
     */
    public void fullRestart() {
        requestConfigReload(true, null);
    }

    @Override
    public HExecution createCommandExecutor() {
        if ("Hybrid".equalsIgnoreCase(configManager.commandSender())) {
            return new HybridCommandExecutor(this);
        }
        return new BukkitConsoleSender(this);
    }

    @Override
    public void broadcastMessage(String msg) {
        for (org.bukkit.entity.Player player : getServer().getOnlinePlayers()) {
            FoliaScheduler.forEntity(this, player, () -> player.sendMessage(msg));
        }
        getServer().getConsoleSender().sendMessage(msg);
    }

    @Override
    public boolean sendPlayerWarning(String playerName, String message) {
        org.bukkit.entity.Player player = getServer().getPlayerExact(playerName);
        if (player == null) return false;
        FoliaScheduler.forEntity(this, player, () ->
            player.sendMessage("§c[消息审核] §f" + message));
        return true;
    }

    @Override
    public void broadcastMessage(String msg, List<String> highlightedPlayers) {
        for (org.bukkit.entity.Player player : getServer().getOnlinePlayers()) {
            FoliaScheduler.forEntity(this, player, () -> {
                player.sendMessage(msg);
                if (highlightedPlayers.contains(player.getName())) {
                    player.playSound(player.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 1f, 1f);
                }
            });
        }
        getServer().getConsoleSender().sendMessage(msg);
    }

    @Override
    public boolean onBotReceivedGroupMessage(GroupMessageEvent event, int messageSequence) {
        MsgPack msgPack = agent.adapter.api.MsgPackFactory.toMsgPack(event, messageSequence);
        OnBotRecvMsg botEvent = new OnBotRecvMsg(msgPack,
            text -> QClient.replyText(msgPack.groupOpenId, msgPack.messageId,
                msgPack.messageSequence, text),
            (markdown, keyboard) -> QClient.replyMarkdown(msgPack.groupOpenId, msgPack.messageId,
                msgPack.messageSequence, markdown, keyboard));
        callSyncEvent(botEvent);
        return botEvent.isCancelled();
    }

    @Override
    public boolean onBotCommand(GroupMessageEvent event, int messageSequence) {
        MsgPack msgPack = agent.adapter.api.MsgPackFactory.withCommand(
            agent.adapter.api.MsgPackFactory.toMsgPack(event, messageSequence),
            event.getRawMessage().getContent() != null ? event.getRawMessage().getContent() : "");
        OnBotCommand botEvent = new OnBotCommand(msgPack,
            text -> QClient.replyText(msgPack.groupOpenId, msgPack.messageId,
                msgPack.messageSequence, text),
            (markdown, keyboard) -> QClient.replyMarkdown(msgPack.groupOpenId, msgPack.messageId,
                msgPack.messageSequence, markdown, keyboard));
        callSyncEvent(botEvent);
        return botEvent.isCancelled();
    }

    public List<String> getHandoverSubcommands() { return new ArrayList<>(gameRoutes.handover); }

    /** The full risk agreement is deliberately not copied into config/data; this warning is emitted only when active. */
    private void warnIfUnsafeModerationMode() {
        if (configManager.moderationAllowNone()) {
            log_warning("高风险审核设置已开启：moderation.sensitive-words.allow-none=true。内置基础词已停用，仅使用自定义词表；这不能绕过QQ/Minecraft平台审核，可能导致机器人或开发者账号受限，风险由服主自行承担。");
        }
    }

    private PluginCommand declaredCommand(CommandMap map, String label) {
        Command command = map.getCommand(getName().toLowerCase(Locale.ROOT) + ":" + label);
        if (command instanceof PluginCommand && ((PluginCommand) command).getPlugin() == this) {
            return (PluginCommand) command;
        }
        return null;
    }

    private Map<String, Command> knownCommands(CommandMap map) {
        try {
            Object result = map.getClass().getMethod("getKnownCommands").invoke(map);
            if (result instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Command> typed = (Map<String, Command>) result;
                return typed;
            }
        } catch (Throwable ignored) { }
        Class<?> type = map.getClass();
        while (type != null) {
            try {
                java.lang.reflect.Field field = type.getDeclaredField("knownCommands");
                field.setAccessible(true);
                Object result = field.get(map);
                if (result instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Command> typed = (Map<String, Command>) result;
                    return typed;
                }
            } catch (Throwable ignored) { }
            type = type.getSuperclass();
        }
        return null;
    }

    /** Reconcile only our fallback. Never unregister or overwrite a command another plugin owns. */
    private void setupCommandConflictFallback() {
        CommandMap map = runtimeCommandMap;
        if (map == null) {
            Object resolved = resolveCommandMapObject();
            if (!(resolved instanceof CommandMap)) return;
            map = (CommandMap) resolved;
            runtimeCommandMap = map;
        }
        Map<String, Command> known = knownCommands(map);
        List<String> labels = new ArrayList<>(GameCommandRoutes.MOVABLE);
        labels.add("huhobot");
        labels.add("hb");
        for (String label : labels) {
            if (map.getCommand(label) == null) {
                PluginCommand declared = declaredCommand(map, label.equals("hb") ? "huhobot" : label);
                if (declared != null && known != null) known.putIfAbsent(label, declared);
            }
        }
        boolean owned = map.getCommand("huhobot") instanceof PluginCommand
            && ((PluginCommand) map.getCommand("huhobot")).getPlugin() == this;
        if (owned) {
            removeFallbackCommand(map);
        } else if (fallbackCommand == null && known != null) {
            List<String> available = new ArrayList<>();
            if (map.getCommand("huhobotagent") == null) available.add("huhobotagent");
            if (map.getCommand("hba") == null) available.add("hba");
            if (!available.isEmpty()) {
                String label = available.get(0);
                List<String> rest = available.subList(1, available.size());
                HuHoBotCommand handler = new HuHoBotCommand(this);
                Command dynamic = new Command(label, "HuHoBot 指令冲突回退", "/" + label + " help", rest) {
                    @Override
                    public boolean execute(org.bukkit.command.CommandSender sender, String commandLabel, String[] args) {
                        return handler.onCommand(sender, this, commandLabel, args);
                    }

                    @Override
                    public List<String> tabComplete(org.bukkit.command.CommandSender sender, String alias, String[] args) {
                        List<String> result = handler.onTabComplete(sender, this, alias, args);
                        return result != null ? result : new ArrayList<>();
                    }
                };
                map.register(getName().toLowerCase(Locale.ROOT), dynamic);
                fallbackCommand = dynamic;
            }
        }
        String fallback = null;
        for (String candidate : new String[]{"huhobotagent", "hba"}) {
            if (fallbackCommand != null && map.getCommand(candidate) == fallbackCommand) {
                fallback = candidate;
                break;
            }
        }
        if (fallback == null) fallback = getName().toLowerCase(Locale.ROOT) + ":huhobot";
        final CommandMap mapRef = map;
        GameCommandRoutes next = GameCommandRoutes.resolve(label -> {
            Command mapped = mapRef.getCommand(label);
            return mapped instanceof PluginCommand && ((PluginCommand) mapped).getPlugin() == this;
        }, fallback);
        if (!gameRoutes.equals(next)) {
            gameRoutes = next;
            if (!next.handover.isEmpty() || !next.root.equals("huhobot")) {
                StringBuilder paths = new StringBuilder();
                for (String route : next.handover) {
                    if (paths.length() > 0) paths.append("、");
                    paths.append(next.path(route));
                }
                log_warning("指令冲突：实际入口为 " + next.path("huhobot") + "；" + paths);
            }
            // Existing clients may have an older command tree; refresh only on a changed route.
            for (org.bukkit.entity.Player player : getServer().getOnlinePlayers()) {
                FoliaScheduler.forEntity(this, player, player::updateCommands);
            }
        }
    }

    private void removeFallbackCommand(CommandMap map) {
        Command command = fallbackCommand;
        if (command == null) return;
        Map<String, Command> known = knownCommands(map);
        if (known != null) {
            known.entrySet().removeIf(entry -> entry.getValue() == command);
        }
        command.unregister(map);
        fallbackCommand = null;
    }

    private <T extends org.bukkit.event.Event> T callSyncEvent(T event) {
        if (FoliaScheduler.isTickThread()) {
            getServer().getPluginManager().callEvent(event);
        } else {
            try {
                FoliaScheduler.<Void>globalFuture(this, () -> {
                    getServer().getPluginManager().callEvent(event);
                    return null;
                }).get(5, TimeUnit.SECONDS);
            } catch (Exception error) {
                log_error("服务器操作失败: " + messageOf(error));
            }
        }
        return event;
    }

    private static String messageOf(Throwable error) {
        return error.getMessage() != null ? error.getMessage() : error.getClass().getSimpleName();
    }

    /**
     * 注册运行时自定义命令，并按 pushMenu 更新 QQ 命令面板。
     *
     * 旧规范：仅传 key/command，命令不会归属到任何扩展。
     * 新代码应使用 registerAddon + 四参数 registerBotCommand 重载。
     */
    public boolean registerBotCommand(String key, String command) {
        return registerBotCommand(key, command, 0, true);
    }

    public boolean registerBotCommand(String key, String command, int permission, boolean pushMenu) {
        boolean registered = CustomCommandRegistry.register(
            new CustomCommandDetail(key, command, permission, pushMenu));
        if (!registered) return false;
        submitAsync(QClient::syncGroupPanels);
        return true;
    }

    /**
     * 注册运行时自定义命令并关联到指定扩展。
     */
    public boolean registerBotCommand(String addonName, String key, String command) {
        return registerBotCommand(addonName, key, command, 0, true);
    }

    public boolean registerBotCommand(String addonName, String key, String command, int permission, boolean pushMenu) {
        if (!AddonManager.contains(addonName)) {
            log_error("registerBotCommand 失败：扩展 '" + addonName + "' 未注册，请先调用 registerAddon");
            return false;
        }
        boolean registered = CustomCommandRegistry.register(
            new CustomCommandDetail(key, command, permission, pushMenu));
        if (!registered) return false;
        AddonManager.addCommand(addonName,
            new RegisteredCommand(key, command, permission > 0, addonName));
        submitAsync(QClient::syncGroupPanels);
        return true;
    }

    /**
     * 注册当前插件为 HuHoBot 扩展。
     * 必须在 registerBotCommand 之前调用，否则命令无法归属到该扩展。
     */
    public boolean registerAddon(String name) {
        return registerAddon(name, "1.0.0", "", "");
    }

    public boolean registerAddon(String name, String version, String description, String author) {
        if (name == null || name.trim().isEmpty()) {
            log_error("registerAddon 失败：扩展名称不能为空");
            return false;
        }
        AddonManager.register(new Addon(name, version, description, author));
        return true;
    }

    /** 卸载扩展登记。QQ 命令要另外调用 unregisterBotCommand。 */
    public void unregisterAddon(String name) {
        if (name == null || name.trim().isEmpty() || !AddonManager.contains(name)) return;
        AddonManager.unregister(name);
    }

    /** 注销运行时自定义命令，并按需刷新 QQ 命令面板。 */
    public boolean unregisterBotCommand(String key) {
        boolean removed = CustomCommandRegistry.unregister(key);
        if (removed) submitAsync(QClient::syncGroupPanels);
        return removed;
    }

    /** 向配置中的所有 QQ 群发送普通文本。 */
    public void sendBotText(String text) {
        sendText(text);
    }

    /** 主动向指定 QQ 群发送普通文本。 */
    public void sendBotText(String groupOpenId, String text) {
        QClient.sendTextToGroup(groupOpenId, text);
    }

    /** 向配置中的所有 QQ 群发送 Markdown。 */
    public void sendBotMarkdown(String markdown) {
        sendMarkdown(markdown, null);
    }

    public void sendBotMarkdown(String markdown, Keyboard keyboard) {
        sendMarkdown(markdown, keyboard);
    }

    /** 主动向指定 QQ 群发送 Markdown。 */
    public boolean sendBotMarkdown(String groupOpenId, String markdown, Keyboard keyboard) {
        return QClient.sendMarkdownToGroup(groupOpenId, markdown, keyboard) != null;
    }

    @Override
    public Map<String, Boolean> getCommandMenuList() {
        return configManager.commandMenuSwitches();
    }

    @Override
    public Map<String, Integer> getCommandMenuPriorities() {
        return configManager.commandMenuPriorities();
    }

    @Override
    public boolean showAdminCommandsInMenu() {
        return configManager.showAdminCommandsInMenu();
    }

    @Override
    public Cancelable submit(Runnable task) {
        return FoliaScheduler.runNow(this, task);
    }

    @Override
    public Cancelable submitAsync(Runnable task) {
        return FoliaScheduler.runAsync(this, task);
    }

    @Override
    public Cancelable submitLater(long delay, Runnable task) {
        return FoliaScheduler.runLater(this, delay, task);
    }

    @Override
    public Cancelable submitTimer(long delay, long period, Runnable task) {
        return FoliaScheduler.runTimer(this, delay, period, task);
    }

    @Override
    public List<String> getOnlineList() {
        List<String> out = new ArrayList<>();
        for (org.bukkit.entity.Player player : getServer().getOnlinePlayers()) out.add(player.getName());
        return out;
    }

    /** Read a packaged descriptor boolean. */
    private boolean readPluginYamlSwitch(String key) {
        try {
            String text = new String(
                getClass().getClassLoader().getResourceAsStream("plugin.yml").readAllBytes(),
                StandardCharsets.UTF_8);
            Object loaded = new org.yaml.snakeyaml.Yaml().load(text);
            if (!(loaded instanceof Map)) return false;
            Object value = ((Map<?, ?>) loaded).get(key);
            if (value instanceof Boolean) return (Boolean) value;
            if (value instanceof String) return Boolean.parseBoolean((String) value);
            return false;
        } catch (Throwable error) {
            return false;
        }
    }

    @Override
    public String getPlayerInventory(String playerName) {
        InventorySnapshot snapshot = findInventorySnapshot(playerName);
        if (snapshot == null) return null;
        List<String> lines = new ArrayList<>();
        // 护甲
        String[] slots = {"头盔", "胸甲", "护腿", "靴子"};
        StringBuilder armorLine = new StringBuilder();
        for (int i = 0; i < slots.length; i++) {
            if (i > 0) armorLine.append(" | ");
            ItemStack item = snapshot.getArmor().size() > i ? snapshot.getArmor().get(i) : null;
            armorLine.append(slots[i]).append(": ").append(item != null ? formatItem(item) : "空");
        }
        lines.add("=== 护甲 ===");
        lines.add(armorLine.toString());
        // 副手
        lines.add("=== 副手 ===");
        lines.add("副手: " + (snapshot.getOffhand() != null ? formatItem(snapshot.getOffhand()) : "空"));
        // 物品栏（3行9列）
        lines.add("=== 物品栏 ===");
        List<ItemStack> storage = snapshot.getStorage();
        for (int row = 0; row < 3; row++) {
            StringBuilder line = new StringBuilder();
            for (int col = 0; col < 9; col++) {
                if (col > 0) line.append(" | ");
                int idx = row * 9 + col;
                line.append(storage.size() > idx && storage.get(idx) != null
                    ? formatItem(storage.get(idx)) : "---");
            }
            lines.add(line.toString());
        }
        // 快捷栏
        lines.add("=== 快捷栏 ===");
        StringBuilder hotbar = new StringBuilder();
        for (int idx = 0; idx < 9; idx++) {
            if (idx > 0) hotbar.append(" | ");
            hotbar.append(storage.size() > idx && storage.get(idx) != null
                ? formatItem(storage.get(idx)) : "---");
        }
        lines.add(hotbar.toString());
        return String.join("\n", lines);
    }

    @Override
    public byte[] getPlayerInventoryImage(String playerName) {
        InventorySnapshot snapshot = findInventorySnapshot(playerName);
        if (snapshot == null) return null;
        try {
            return InventoryRenderer.render(snapshot);
        } catch (Exception error) {
            log_error("背包渲染失败: " + messageOf(error));
            return null;
        }
    }

    @Override
    public byte[] getPlayerEnderChestImage(String playerName) {
        InventorySnapshot snapshot = findInventorySnapshot(playerName);
        if (snapshot == null) return null;
        try {
            return InventoryRenderer.renderEnderChest(snapshot);
        } catch (Exception error) {
            log_error("末影箱渲染失败: " + messageOf(error));
            return null;
        }
    }

    @Override
    public byte[] getPlayerInventoryItemImage(String playerName, int slot, boolean enderChest, int innerSlot) {
        InventorySnapshot snapshot = findInventorySnapshot(playerName);
        if (snapshot == null) return null;
        ItemStack item = enderChest
            ? (slot < snapshot.getEnderChest().size() ? snapshot.getEnderChest().get(slot) : null)
            : inventorySlot(snapshot, slot);
        if (item == null) return null;
        ItemStack target = innerSlot >= 0
            ? (innerSlot < containerItems(item).size() ? containerItems(item).get(innerSlot) : null)
            : item;
        if (target == null) return null;
        return InventoryRenderer.renderSingleItem(snapshot, target, slot, enderChest);
    }

    @Override
    public String getPlayerInventoryItemInfo(String playerName, int slot, boolean enderChest, int innerSlot) {
        InventorySnapshot snapshot = findInventorySnapshot(playerName);
        if (snapshot == null) return null;
        ItemStack item = enderChest
            ? (slot < snapshot.getEnderChest().size() ? snapshot.getEnderChest().get(slot) : null)
            : inventorySlot(snapshot, slot);
        if (item == null) return null;
        ItemStack target = innerSlot >= 0
            ? (innerSlot < containerItems(item).size() ? containerItems(item).get(innerSlot) : null)
            : item;
        if (target == null) return null;
        String prefix = innerSlot >= 0 ? "容器内槽位：" + innerSlot + "\n" : "";
        return prefix + describeItem(target, slot, enderChest);
    }

    /** 读取潜影盒/收纳袋内容物；其它物品返回空列表。 */
    private List<ItemStack> containerItems(ItemStack item) {
        try {
            org.bukkit.inventory.meta.ItemMeta meta = item.getItemMeta();
            if (meta == null) return new ArrayList<>();
            if (meta instanceof org.bukkit.inventory.meta.BlockStateMeta) {
                org.bukkit.block.BlockState state = ((org.bukkit.inventory.meta.BlockStateMeta) meta).getBlockState();
                if (state instanceof org.bukkit.block.ShulkerBox) {
                    List<ItemStack> out = new ArrayList<>();
                    for (ItemStack content : ((org.bukkit.block.ShulkerBox) state).getInventory().getContents()) {
                        if (content != null) out.add(content);
                    }
                    return out;
                }
            }
            for (java.lang.reflect.Method method : meta.getClass().getMethods()) {
                if (method.getName().equals("isBundle") && method.getParameterCount() == 0
                    && Boolean.TRUE.equals(method.invoke(meta))) {
                    for (java.lang.reflect.Method get : meta.getClass().getMethods()) {
                        if (get.getName().equals("getItems") && get.getParameterCount() == 0) {
                            Object[] items = (Object[]) get.invoke(meta);
                            List<ItemStack> out = new ArrayList<>();
                            if (items != null) {
                                for (Object entry : items) {
                                    if (entry instanceof ItemStack) out.add((ItemStack) entry);
                                }
                            }
                            return out;
                        }
                    }
                }
            }
            return new ArrayList<>();
        } catch (Throwable error) {
            return new ArrayList<>();
        }
    }

    private ItemStack inventorySlot(InventorySnapshot snapshot, int slot) {
        if (slot >= 0 && slot <= 35) {
            return slot < snapshot.getStorage().size() ? snapshot.getStorage().get(slot) : null;
        }
        if (slot >= 36 && slot <= 39) { // 36 feet, 39 head in Bukkit inventory IDs
            int armorIndex = 39 - slot;
            return armorIndex < snapshot.getArmor().size() ? snapshot.getArmor().get(armorIndex) : null;
        }
        if (slot == 40) return snapshot.getOffhand();
        return null;
    }

    private String describeItem(ItemStack item, int slot, boolean enderChest) {
        StringBuilder sb = new StringBuilder();
        sb.append("槽位：").append(enderChest ? "末影箱." + slot : String.valueOf(slot)).append('\n');
        sb.append("物品：").append(formatItem(item)).append('\n');
        sb.append("Material：").append(item.getType().getKey()).append('\n');
        org.bukkit.inventory.meta.ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            if (meta.hasLore()) {
                StringBuilder lore = new StringBuilder();
                for (String line : meta.getLore()) {
                    if (lore.length() > 0) lore.append(" / ");
                    lore.append(line.replaceAll("§.", ""));
                }
                sb.append("描述：").append(lore).append('\n');
            }
            if (meta.hasEnchants()) {
                StringBuilder enchants = new StringBuilder();
                for (Map.Entry<org.bukkit.enchantments.Enchantment, Integer> entry : meta.getEnchants().entrySet()) {
                    if (enchants.length() > 0) enchants.append("、");
                    enchants.append(entry.getKey().getKey()).append(' ').append(entry.getValue());
                }
                sb.append("附魔：").append(enchants).append('\n');
            }
            try {
                org.bukkit.inventory.meta.ItemMeta withAttrs = meta;
                com.google.common.collect.Multimap<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier> modifiers =
                    withAttrs.getAttributeModifiers();
                if (modifiers != null && !modifiers.isEmpty()) {
                    StringBuilder attrs = new StringBuilder();
                    for (Map.Entry<org.bukkit.attribute.Attribute, org.bukkit.attribute.AttributeModifier> entry : modifiers.entries()) {
                        if (attrs.length() > 0) attrs.append("、");
                        attrs.append(entry.getKey().getKey()).append(' ')
                            .append(entry.getValue().getAmount());
                    }
                    sb.append("属性：").append(attrs).append('\n');
                }
            } catch (Throwable ignored) { }
            sb.append("NBT/组件：").append(serializeItemData(item));
        }
        return sb.toString().trim();
    }

    private String serializeItemData(ItemStack item) {
        try {
            Class<?> cls = Class.forName("org.bukkit.craftbukkit.util.CraftMagicNumbers");
            Object instance = cls.getField("INSTANCE").get(null);
            java.lang.reflect.Method jsonMethod = null;
            for (java.lang.reflect.Method method : cls.getMethods()) {
                if (method.getName().equals("serializeItemAsJson") && method.getParameterCount() == 1) {
                    jsonMethod = method;
                    break;
                }
            }
            if (jsonMethod != null) {
                String text = jsonMethod.invoke(instance, item).toString();
                return text.length() > 1800 ? text.substring(0, 1800) : text;
            }
            java.lang.reflect.Method bytesMethod = null;
            for (java.lang.reflect.Method method : cls.getMethods()) {
                if (method.getName().equals("serializeItem") && method.getParameterCount() == 1) {
                    bytesMethod = method;
                    break;
                }
            }
            byte[] bytes = (byte[]) bytesMethod.invoke(instance, item);
            return "base64=" + java.util.Base64.getEncoder().encodeToString(bytes);
        } catch (Throwable error) {
            return "不可用（" + error.getClass().getSimpleName() + "）";
        }
    }

    @Override
    public JSONObject remoteManagementOperation(String operation, JSONObject arguments) {
        // ai.yml 与 config.yml 分离；AI 配置读写走独立入口（受相同的本地授权门控约束）
        if (operation.equals("ai.read") || operation.equals("ai.write")) {
            return agent.spigot.remote.AiConfigSupport.handle(this, operation, arguments);
        }
        if (operation.equals("memory.graph")) {
            return agent.spigot.remote.AiConfigSupport.handleMemoryGraph(this, arguments);
        }
        if (operation.equals("memory.graph.write")) {
            return agent.spigot.remote.AiConfigSupport.handleMemoryGraphWrite(this, arguments);
        }
        return agent.spigot.remote.RemoteSpigotSupport.read(this, operation, arguments,
            this::findInventorySnapshot, this::formatItem, this::describeItem);
    }

    private InventorySnapshot findInventorySnapshot(String playerName) {
        return offlineInventorySnapshots.find(playerName);
    }

    private <T> T onServerThread(java.util.function.Supplier<T> action) {
        try {
            if (FoliaScheduler.isTickThread()) return action.get();
            return FoliaScheduler.globalFuture(this, action).get(5, TimeUnit.SECONDS);
        } catch (Exception error) {
            log_error("服务器操作失败: " + messageOf(error));
            return null;
        }
    }

    private String pluginConfigMode() {
        if (!configReady() || configManager.serverModeOverride() == null) return "auto";
        return configManager.serverModeOverride().name().toLowerCase(Locale.ROOT);
    }

    private void restartChatLogRenderer() {
        if (chatLogManager != null) chatLogManager.stop();
        if (agent.chatlog.ChatLogBridge.getHandler() == chatLogManager) {
            agent.chatlog.ChatLogBridge.handler = null;
        }
        chatLogManager = null;
        if (!configManager.chatLogEnabled()) {
            log_info("聊天记录图片已关闭（chat-log.enabled=false）");
            return;
        }
        try {
            agent.spigot.chatlog.ChatLogManager manager =
                new agent.spigot.chatlog.ChatLogManager(this, configManager);
            manager.start();
            chatLogManager = manager;
            agent.chatlog.ChatLogBridge.handler = manager;
        } catch (Throwable error) {
            log_warning("聊天记录图片初始化失败：" + messageOf(error));
        }
    }

    private void initializeInventoryRenderer() {
        initializeInventoryRendererAsync();
    }

    /**
     * 初始化（或重新加载）在线列表本地渲染器，并注册到 OnlineListBridge。
     * 失败时不中断插件，查在线命令自动回退到 MOTD 外部 API 图片。
     */
    private void initializeOnlineListRenderer() {
        if (onlineListManager != null) onlineListManager.stop();
        if (OnlineListBridge.getHandler() == onlineListManager) OnlineListBridge.handler = null;
        onlineListManager = null;
        if (!configManager.onlineListEnabled()) {
            log_info("在线列表本地渲染已关闭（online-list.enabled=false），查在线将使用 MOTD 外部 API 图片");
            return;
        }
        try {
            OnlineListManager manager = new OnlineListManager(this, configManager);
            manager.start();
            onlineListManager = manager;
            OnlineListBridge.handler = manager;
        } catch (Throwable error) {
            log_warning("在线列表渲染器初始化失败，查在线将回退到 MOTD 外部 API 图片: " + messageOf(error));
            OnlineListBridge.handler = null;
        }
    }

    private String formatItem(ItemStack item) {
        if (item.getType().isAir()) return "---";
        org.bukkit.inventory.meta.ItemMeta meta = item.getItemMeta();
        String rawName;
        if (meta != null && meta.hasDisplayName()) {
            rawName = meta.getDisplayName();
        } else {
            String cn = MATERIAL_CN.get(item.getType());
            if (cn != null) {
                rawName = cn;
            } else {
                String[] words = item.getType().name().replace("_", " ").toLowerCase(Locale.ROOT).split(" ");
                StringBuilder title = new StringBuilder();
                for (String word : words) {
                    if (title.length() > 0) title.append(' ');
                    if (!word.isEmpty()) {
                        title.append(Character.toUpperCase(word.charAt(0)))
                            .append(word.substring(1));
                    }
                }
                rawName = title.toString();
            }
        }
        // 去除 Minecraft § 颜色/格式码
        String name = rawName.replaceAll("§[0-9a-fk-or]", "");
        int amount = item.getAmount();
        boolean damageable = item.getType().getMaxDurability() > 0;
        String durability = "";
        if (damageable) {
            int damage = meta instanceof org.bukkit.inventory.meta.Damageable
                ? ((org.bukkit.inventory.meta.Damageable) meta).getDamage() : 0;
            if (damage > 0) {
                durability = " (" + (item.getType().getMaxDurability() - damage)
                    + "/" + item.getType().getMaxDurability() + ")";
            }
        }
        String enchant = meta != null && meta.hasEnchants() ? " *" : "";
        if (amount > 1 && !durability.isEmpty()) return name + " x" + amount + durability + enchant;
        if (amount > 1) return name + " x" + amount + enchant;
        if (!durability.isEmpty()) return name + durability + enchant;
        return name + enchant;
    }

    private static Map<Material, String> buildMaterialCn() {
        Map<Material, String> m = new java.util.EnumMap<>(Material.class);
        m.put(Material.DIAMOND_SWORD, "钻石剑"); m.put(Material.DIAMOND_PICKAXE, "钻石镐");
        m.put(Material.DIAMOND_AXE, "钻石斧"); m.put(Material.DIAMOND_SHOVEL, "钻石锹");
        m.put(Material.DIAMOND_HOE, "钻石锄"); m.put(Material.IRON_SWORD, "铁剑");
        m.put(Material.IRON_PICKAXE, "铁镐"); m.put(Material.IRON_AXE, "铁斧");
        m.put(Material.IRON_SHOVEL, "铁锹"); m.put(Material.IRON_HOE, "铁锄");
        m.put(Material.GOLDEN_SWORD, "金剑"); m.put(Material.GOLDEN_PICKAXE, "金镐");
        m.put(Material.GOLDEN_AXE, "金斧"); m.put(Material.GOLDEN_SHOVEL, "金锹");
        m.put(Material.GOLDEN_HOE, "金锄"); m.put(Material.STONE_SWORD, "石剑");
        m.put(Material.STONE_PICKAXE, "石镐"); m.put(Material.STONE_AXE, "石斧");
        m.put(Material.STONE_SHOVEL, "石锹"); m.put(Material.STONE_HOE, "石锄");
        m.put(Material.WOODEN_SWORD, "木剑"); m.put(Material.WOODEN_PICKAXE, "木镐");
        m.put(Material.WOODEN_AXE, "木斧"); m.put(Material.WOODEN_SHOVEL, "木锹");
        m.put(Material.WOODEN_HOE, "木锄"); m.put(Material.NETHERITE_SWORD, "下界合金剑");
        m.put(Material.NETHERITE_PICKAXE, "下界合金镐"); m.put(Material.NETHERITE_AXE, "下界合金斧");
        m.put(Material.NETHERITE_SHOVEL, "下界合金锹"); m.put(Material.NETHERITE_HOE, "下界合金锄");
        m.put(Material.BOW, "弓"); m.put(Material.CROSSBOW, "弩");
        m.put(Material.TRIDENT, "三叉戟"); m.put(Material.SHIELD, "盾牌");
        m.put(Material.FISHING_ROD, "钓鱼竿"); m.put(Material.FLINT_AND_STEEL, "打火石");
        m.put(Material.SHEARS, "剪刀"); m.put(Material.END_ROD, "末地烛");
        m.put(Material.ARROW, "箭矢"); m.put(Material.SPECTRAL_ARROW, "光灵箭");
        m.put(Material.TIPPED_ARROW, "药水箭"); m.put(Material.BONE, "骨头");
        m.put(Material.BONE_MEAL, "骨粉"); m.put(Material.DIAMOND, "钻石");
        m.put(Material.EMERALD, "绿宝石"); m.put(Material.GOLD_INGOT, "金锭");
        m.put(Material.IRON_INGOT, "铁锭"); m.put(Material.NETHERITE_INGOT, "下界合金锭");
        m.put(Material.NETHERITE_SCRAP, "下界合金碎片"); m.put(Material.COAL, "煤炭");
        m.put(Material.CHARCOAL, "木炭"); m.put(Material.REDSTONE, "红石");
        m.put(Material.LAPIS_LAZULI, "青金石");
        m.put(Material.DIAMOND_HELMET, "钻石头盔"); m.put(Material.DIAMOND_CHESTPLATE, "钻石胸甲");
        m.put(Material.DIAMOND_LEGGINGS, "钻石护腿"); m.put(Material.DIAMOND_BOOTS, "钻石靴子");
        m.put(Material.IRON_HELMET, "铁头盔"); m.put(Material.IRON_CHESTPLATE, "铁胸甲");
        m.put(Material.IRON_LEGGINGS, "铁护腿"); m.put(Material.IRON_BOOTS, "铁靴子");
        m.put(Material.GOLDEN_HELMET, "金头盔"); m.put(Material.GOLDEN_CHESTPLATE, "金胸甲");
        m.put(Material.GOLDEN_LEGGINGS, "金护腿"); m.put(Material.GOLDEN_BOOTS, "金靴子");
        m.put(Material.LEATHER_HELMET, "皮革头盔"); m.put(Material.LEATHER_CHESTPLATE, "皮革胸甲");
        m.put(Material.LEATHER_LEGGINGS, "皮革护腿"); m.put(Material.LEATHER_BOOTS, "皮革靴子");
        m.put(Material.CHAINMAIL_HELMET, "锁链头盔"); m.put(Material.CHAINMAIL_CHESTPLATE, "锁链胸甲");
        m.put(Material.CHAINMAIL_LEGGINGS, "锁链护腿"); m.put(Material.CHAINMAIL_BOOTS, "锁链靴子");
        m.put(Material.NETHERITE_HELMET, "下界合金头盔"); m.put(Material.NETHERITE_CHESTPLATE, "下界合金胸甲");
        m.put(Material.NETHERITE_LEGGINGS, "下界合金护腿"); m.put(Material.NETHERITE_BOOTS, "下界合金靴子");
        m.put(Material.TURTLE_HELMET, "海龟头盔"); m.put(Material.ELYTRA, "鞘翅");
        m.put(Material.TOTEM_OF_UNDYING, "不死图腾"); m.put(Material.EXPERIENCE_BOTTLE, "经验瓶");
        m.put(Material.ENDER_PEARL, "末影珍珠"); m.put(Material.ENDER_EYE, "末影之眼");
        m.put(Material.ENDER_CHEST, "末影箱"); m.put(Material.BREAD, "面包");
        m.put(Material.COOKED_BEEF, "熟牛排"); m.put(Material.COOKED_PORKCHOP, "熟猪排");
        m.put(Material.COOKED_MUTTON, "熟羊肉"); m.put(Material.COOKED_CHICKEN, "熟鸡肉");
        m.put(Material.COOKED_RABBIT, "熟兔肉"); m.put(Material.COOKED_COD, "熟鳕鱼");
        m.put(Material.COOKED_SALMON, "熟鲑鱼"); m.put(Material.GOLDEN_APPLE, "金苹果");
        m.put(Material.ENCHANTED_GOLDEN_APPLE, "附魔金苹果"); m.put(Material.APPLE, "苹果");
        m.put(Material.CARROT, "胡萝卜"); m.put(Material.GOLDEN_CARROT, "金胡萝卜");
        m.put(Material.POTATO, "土豆"); m.put(Material.BAKED_POTATO, "烤土豆");
        m.put(Material.MUSHROOM_STEW, "蘑菇煲"); m.put(Material.BEETROOT, "甜菜根");
        m.put(Material.BEETROOT_SOUP, "甜菜汤"); m.put(Material.MELON_SLICE, "西瓜片");
        m.put(Material.PUMPKIN_PIE, "南瓜派"); m.put(Material.COOKIE, "曲奇");
        m.put(Material.CAKE, "蛋糕"); m.put(Material.WITHER_SKELETON_SPAWN_EGG, "凋灵骷髅刷怪蛋");
        m.put(Material.ZOMBIE_SPAWN_EGG, "僵尸刷怪蛋"); m.put(Material.SKELETON_SPAWN_EGG, "骷髅刷怪蛋");
        m.put(Material.CREEPER_SPAWN_EGG, "苦力怕刷怪蛋"); m.put(Material.SPIDER_SPAWN_EGG, "蜘蛛刷怪蛋");
        m.put(Material.PIG_SPAWN_EGG, "猪刷怪蛋"); m.put(Material.COW_SPAWN_EGG, "牛刷怪蛋");
        m.put(Material.CHICKEN_SPAWN_EGG, "鸡刷怪蛋"); m.put(Material.SHEEP_SPAWN_EGG, "羊刷怪蛋");
        m.put(Material.PLAYER_HEAD, "玩家头颅"); m.put(Material.SKELETON_SKULL, "骷髅头颅");
        m.put(Material.WITHER_SKELETON_SKULL, "凋灵骷髅头颅"); m.put(Material.ZOMBIE_HEAD, "僵尸头颅");
        m.put(Material.CREEPER_HEAD, "苦力怕头颅"); m.put(Material.DRAGON_HEAD, "龙头");
        m.put(Material.END_CRYSTAL, "末地水晶"); m.put(Material.BEDROCK, "基岩");
        m.put(Material.BARRIER, "屏障"); m.put(Material.COMMAND_BLOCK, "命令方块");
        m.put(Material.KNOWLEDGE_BOOK, "知识之书"); m.put(Material.ENCHANTED_BOOK, "附魔书");
        m.put(Material.WRITTEN_BOOK, "成书");
        return m;
    }

    @Override
    public File getConfigFile() { return configManager.getConfigFile(); }

    @Override
    public File getDataDirectory() { return runtimeDataFolder; }

    @Override
    public String getBotAppId() { return configManager.botAppId(); }

    @Override
    public String getBotSecret() { return configManager.botSecret(); }

    @Override
    public agent.provider.ChatFormat getChatFormat() { return configManager.chatFormat(); }

    @Override
    public agent.provider.PlayerEventFormat getPlayerEventFormat() { return configManager.playerEventFormat(); }

    @Override
    public Map<String, String> getMarkdownFiles() { return configManager.markdownFiles(); }

    @Override
    public agent.provider.Motd getMotd() { return configManager.motd(); }

    @Override
    public agent.provider.WhiteList getWhiteList() { return configManager.whiteList(); }

    @Override
    public List<String> getFilterRegexList() { return configManager.filterRegexList(); }

    @Override
    public agent.provider.AdminMode getAdminMode() { return configManager.adminMode(); }

    @Override
    public List<String> getAdminList() { return configManager.adminOpenIds(); }

    @Override
    public int getBridgePort() { return configManager.bridgePort(); }

    @Override
    public String getBridgeToken() { return configManager.bridgeToken(); }

    @Override
    public boolean getBridgeAllowCommands() { return configManager.bridgeAllowCommands(); }

    @Override
    public boolean removeGroupOpenId(String openId) {
        if (!configReady()) return false;
        try {
            return configManager.removeGroupOpenId(openId);
        } catch (Exception error) {
            return false;
        }
    }

    @Override
    public List<String> getGroupOpenIdList() { return configManager.groupOpenIds(); }

    @Override
    public boolean isUpdateCheckEnabled() { return configManager.isUpdateCheckEnabled(); }

    @Override
    public String getUpdateCheckUrls() { return configManager.updateCheckUrls(); }

    @Override
    public boolean isAgentFetchResultHidden() { return configManager.isAgentFetchResultHidden(); }

    @Override
    public boolean isPlaceholderApiEnabled() { return configManager.isPlaceholderApiEnabled(); }

    @Override
    public String applyPlaceholders(String playerName, String text) {
        return PlaceholderApiSupport.apply(playerName, text);
    }

    @Override
    public boolean addGroupOpenId(String groupOpenId) {
        String openId = groupOpenId.trim();
        if (openId.isEmpty() || !configManager.isAutoAddGroupsEnabled()) return false;
        if (configManager.groupOpenIds().contains(openId)) return false;
        try {
            List<String> groups = new ArrayList<>(configManager.groupOpenIds());
            groups.add(openId);
            getConfig().set("bot.groups", groups);
            saveConfig();
            GroupCommandConfigStore.syncFolders(groups);
            log_info("已自动把群 " + openId + " 添加到 bot.groups");
            reloadRuntimeConfig();
            return true;
        } catch (Exception error) {
            log_error("自动添加群 " + openId + " 失败: " + messageOf(error));
            return false;
        }
    }

    @Override
    public boolean installAddon(String fileName, byte[] bytes) {
        return writeAddonFile(fileName, file -> {
            try {
                java.nio.file.Files.write(file.toPath(), bytes);
            } catch (Exception error) {
                throw new IllegalStateException(error);
            }
        });
    }

    @Override
    public boolean removeAddon(String fileName) {
        String safeName = fileName.trim();
        if (!isSafeAddonFileName(safeName)) {
            log_warning("拒绝删除非法的附属插件文件名: " + fileName);
            return false;
        }
        try {
            File target = new File(pluginsFolder(), safeName);
            // 文件已不存在时同样视为删除成功，交由调用方清理安装记录
            return !target.exists() || target.delete();
        } catch (Exception error) {
            log_error("删除附属插件 " + safeName + " 失败: " + messageOf(error));
            return false;
        }
    }

    private boolean writeAddonFile(String fileName, java.util.function.Consumer<File> write) {
        String safeName = fileName.trim();
        if (!isSafeAddonFileName(safeName)) {
            log_warning("拒绝写入非法的附属插件文件名: " + fileName);
            return false;
        }
        try {
            File folder = pluginsFolder();
            if (!folder.isDirectory() && !folder.mkdirs()) return false;
            write.accept(new File(folder, safeName));
            return true;
        } catch (Exception error) {
            log_error("写入附属插件 " + safeName + " 失败: " + messageOf(error));
            return false;
        }
    }

    private File pluginsFolder() {
        File parent = getDataFolder().getParentFile();
        return parent != null && parent.isDirectory() ? parent : new File("plugins");
    }

    private boolean isSafeAddonFileName(String name) {
        return !name.isEmpty() && !name.contains("..") && !name.contains("/") && !name.contains("\\");
    }

    @Override
    public boolean shouldSuppressQqBotConsoleOutput() {
        return configManager.suppressQqBotConsoleOutput();
    }

    @Override
    public boolean getFullAmount() { return configManager.fullForwardingByDefault(); }

    @Override
    public Map<String, Boolean> getCommandList() { return configManager.commandSwitches(); }

    @Override
    public boolean isCommandAllowedForGroup(String command, String groupId, boolean enabled) {
        if (!enabled) return false;
        if (!configManager.commandWildcardEnabled()) return false;
        String base = "commands." + command + ".";
        if (groupId != null) {
            if (configManager.commandGroupList(base + "blacklist").contains(groupId)) return false;
            List<String> whitelist = configManager.commandGroupList(base + "whitelist");
            if (!whitelist.isEmpty() && !whitelist.contains(groupId)) return false;
        }
        return true;
    }

    @Override
    public String getAuditBaseUrl() { return configManager.auditBaseUrl(); }

    @Override
    public String getAuditApiKey() { return configManager.auditApiKey(); }

    @Override
    public String getAuditModel() { return configManager.auditModel(); }

    @Override
    public boolean isModerationAiReviewEnabled() { return configManager.moderationAiReviewEnabled(); }

    @Override
    public boolean isModerationAutoRecallEnabled() { return configManager.moderationAutoRecallEnabled(); }

    @Override
    public boolean isModerationAllowNone() { return configManager.moderationAllowNone(); }

    @Override
    public boolean isModerationNotifyUserEnabled() { return configManager.moderationNotifyUser(); }

    @Override
    public boolean isAgentMemoryEnabled() { return configManager.agentMemoryEnabled(); }

    @Override
    public boolean isBindingCardEnabled() { return configManager.bindingCardEnabled(); }

    @Override
    public boolean isDailyReportEnabled() { return configManager.dailyReportEnabled(); }

    @Override
    public String getDailyReportTime() { return configManager.dailyReportTime(); }

    @Override
    public byte[] getPlayerInfoCardImage(String playerName) {
        try {
            return agent.render.PlayerInfoCardRenderer.render(activityStore,
                buildInfoPrepared(playerName, "玩家信息"));
        } catch (Throwable error) {
            return null;
        }
    }

    /** 构建「玩家信息 / 我的绑定」大卡片的渲染输入（头像+模型+环境数据）。 */
    private agent.render.PlayerInfoCardRenderer.Prepared buildInfoPrepared(String playerName, String headerTitle) {
        org.bukkit.entity.Player onlinePlayer = null;
        try {
            onlinePlayer = Bukkit.getPlayerExact(playerName);
        } catch (Throwable ignored) { }
        java.awt.image.BufferedImage avatar = null;
        try {
            agent.render.PlayerSkin skin = agent.spigot.inventory.SkinFetcher.fetchSkin(playerName);
            if (skin != null) {
                java.awt.image.BufferedImage head = skin.image.getSubimage(8, 8, 8, 8);
                java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(
                    54, 54, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                java.awt.Graphics2D g = img.createGraphics();
                g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                g.drawImage(head, 0, 0, 54, 54, null);
                g.dispose();
                avatar = img;
            }
        } catch (Throwable ignored) { }
        java.awt.image.BufferedImage model = null;
        try {
            agent.render.PlayerSkin skin = agent.spigot.inventory.SkinFetcher.fetchSkin(playerName);
            if (skin != null) {
                agent.render.PlayerModelRenderer renderer = new agent.render.PlayerModelRenderer(220, 372);
                if (onlinePlayer != null) {
                    List<ItemStack> armorItems = new ArrayList<>();
                    org.bukkit.inventory.ItemStack[] contents =
                        onlinePlayer.getEquipment() != null ? onlinePlayer.getEquipment().getArmorContents() : new org.bukkit.inventory.ItemStack[0];
                    for (org.bukkit.inventory.ItemStack entry : contents) {
                        armorItems.add(entry);
                    }
                    agent.render.ArmorEquipmentSet equipment =
                        ArmorVisualBukkit.armorEquipmentSetFromItems(armorItems);
                    agent.render.EquipmentAssetResolver assets = new agent.render.EquipmentAssetResolver();
                    try {
                        model = renderer.render(skin, equipment, assets);
                    } catch (Throwable ignored) { }
                    if (model == null) {
                        try { model = renderer.render(skin); } catch (Throwable ignored) { }
                    }
                } else {
                    try { model = renderer.render(skin); } catch (Throwable ignored) { }
                }
            }
        } catch (Throwable ignored) { }
        String world = onlinePlayer != null && onlinePlayer.getWorld() != null
            ? onlinePlayer.getWorld().getName() : "";
        String font = null;
        try { font = agent.spigot.manager.FontManager.chooseFont(""); } catch (Throwable ignored) { }
        int ping = -1;
        try {
            if (onlinePlayer != null) ping = onlinePlayer.getPing();
        } catch (Throwable ignored) { }
        String team = "";
        try {
            org.bukkit.scoreboard.Team entryTeam = Bukkit.getScoreboardManager() != null
                ? Bukkit.getScoreboardManager().getMainScoreboard().getEntryTeam(playerName) : null;
            if (entryTeam != null) team = entryTeam.getName();
        } catch (Throwable ignored) { }
        long firstPlayed = -1L;
        try {
            long value = Bukkit.getOfflinePlayer(playerName).getFirstPlayed();
            if (value > 0) firstPlayed = value;
        } catch (Throwable ignored) { }
        return new agent.render.PlayerInfoCardRenderer.Prepared(
            playerName, null, onlinePlayer != null, avatar, model,
            world, font, ping, team, headerTitle, firstPlayed);
    }

    @Override
    public byte[] getBindingCardImage(String qqUserId) {
        if (!configManager.bindingCardEnabled()) return null;
        agent.datapack.BindingInfo bound = agent.state.CommandRepositories.bindings.getBinding(qqUserId);
        if (bound == null) return null;
        List<String> names = bound.getPlayerNames();
        if (names.isEmpty()) return null;
        try {
            if (names.size() == 1) {
                // 单绑定：与「玩家信息」同款大卡片，左上标题为「我的绑定」
                return agent.render.PlayerInfoCardRenderer.render(activityStore,
                    buildInfoPrepared(names.get(0), "我的绑定"));
            }
            return agent.spigot.inventory.BindingCardRenderer.render(this, names, "我的绑定");
        } catch (Throwable error) {
            log_warning("绑定卡片渲染失败: " + messageOf(error));
            return null;
        }
    }

    @Override
    public int getAgentMemoryMaxItems() { return configManager.agentMemoryMaxItems(); }

    @Override
    public Map<String, String> getAgentExtraHeaders() { return configManager.agentExtraHeaders(); }

    @Override
    public List<CustomCommandDetail> getCustomCommands() { return configManager.customCommands(); }

    @Override
    public String getBotName() { return configManager.botName(); }

    @Override
    public String getServerName() { return configManager.serverName(); }

    /** Paper 系 API 存在即视为 Paper；Folia 同样带这些类，但已在 getPlatform 里先分支处理。 */
    private boolean isPaperServer() {
        Boolean cached = paperServer;
        if (cached != null) return cached;
        boolean value;
        try {
            Class.forName("com.destroystokyo.paper.PaperConfig");
            value = true;
        } catch (Throwable first) {
            try {
                Class.forName("io.papermc.paper.configuration.Configuration");
                value = true;
            } catch (Throwable second) {
                value = false;
            }
        }
        paperServer = value;
        return value;
    }

    // 报告实际运行平台：Folia 与混合端的调度语义完全不同，只写死 "Spigot" 会让 /hb info 误导排查。
    @Override
    public String getPlatform() {
        switch (FoliaScheduler.mode()) {
            case FOLIA: return "Folia";
            case HYBRID: return "Folia (Hybrid)";
            // 不用 server.name：纯 Spigot 下它返回 CraftBukkit，反而偏离原有显示。
            case PAPER: default: return isPaperServer() ? "Paper" : "Spigot";
        }
    }

    @Override
    public String getPluginVersion() {
        return getDescription() != null ? getDescription().getVersion() : "";
    }

    @Override
    public String getServerVersion() { return getServer().getVersion(); }

    @Override
    public boolean getAgentEnabled() { return configManager.agentEnabled(); }

    @Override
    public String getAgentBaseUrl() { return configManager.agentBaseUrl(); }

    @Override
    public String getAgentApiKey() { return configManager.agentApiKey(); }

    @Override
    public List<String> getAgentApiKeys() { return configManager.aiAgentKeys(); }

    @Override
    public List<String> getAgentFallbackModels() { return configManager.aiAgentFallbackModels(); }

    @Override
    public String getAgentBackupBaseUrl() { return configManager.aiAgentBackupBaseUrl(); }

    @Override
    public List<String> getAgentBackupKeys() { return configManager.aiAgentBackupKeys(); }

    @Override
    public String getAgentBackupModel() { return configManager.aiAgentBackupModel(); }

    @Override
    public List<String> getAgentWhitelist() { return configManager.aiAgentWhitelist(); }

    @Override
    public List<String> getAgentBlacklist() { return configManager.aiAgentBlacklist(); }

    @Override
    public String getAgentParam(String path) { return configManager.aiParam(path); }

    @Override
    public boolean getAgentMemoryGraphEnabled() { return configManager.aiAgentMemoryGraphEnabled(); }

    @Override
    public String getAgentMemoryBank() { return configManager.aiAgentMemoryBank(); }

    @Override
    public int getAgentMemoryGraphInject() { return configManager.aiAgentMemoryGraphInject(); }

    @Override
    public String getOcrBaseUrl() { return configManager.aiOcrBaseUrl(); }

    @Override
    public String getOcrApiKey() { return configManager.aiOcrApiKey(); }

    @Override
    public String getOcrModel() { return configManager.aiOcrModel(); }

    @Override
    public String getAsrBaseUrl() { return configManager.aiAsrBaseUrl(); }

    @Override
    public String getAsrApiKey() { return configManager.aiAsrApiKey(); }

    @Override
    public String getAsrModel() { return configManager.aiAsrModel(); }

    @Override
    public String getImageGenBaseUrl() { return configManager.aiImageGenBaseUrl(); }

    @Override
    public String getImageGenApiKey() { return configManager.aiImageGenApiKey(); }

    @Override
    public String getImageGenModel() { return configManager.aiImageGenModel(); }

    @Override
    public String getAgentModel() { return configManager.agentModel(); }

    @Override
    public String getAgentWireApi() { return configManager.agentWireApi(); }

    @Override
    public AgentCommandMode getAgentCommandMode() { return configManager.agentCommandMode(); }

    @Override
    public boolean getAgentThink() { return configManager.agentThink(); }

    @Override
    public int getBotActivePerMinute() { return configManager.botActivePerMinute(); }

    @Override
    public int getAgentMaxTokens() { return configManager.agentMaxTokens(); }

    @Override
    public int getAgentTimeoutSeconds() { return configManager.agentTimeoutSeconds(); }

    @Override
    public int getAgentMaxSteps() { return configManager.agentMaxSteps(); }

    @Override
    public int getAgentMaxWaitSeconds() { return configManager.agentMaxWaitSeconds(); }

    @Override
    public String getAgentSystemPrompt() { return configManager.agentSystemPrompt(); }

    @Override
    public List<String> getAgentTools() { return configManager.agentTools(); }

    @Override
    public String getAgentSearchProvider() { return configManager.agentSearchProvider(); }

    @Override
    public String getAgentSearchApiUrl() { return configManager.agentSearchApiUrl(); }

    @Override
    public String getAgentSearchApiKey() { return configManager.agentSearchApiKey(); }

    @Override
    public String getStorageType() { return configManager.storageType(); }

    @Override
    public String getLanguage() { return configManager.language(); }

    @Override
    public boolean isDebugEnabled() { return configManager.debugEnabled(); }

    @Override
    public boolean getChatAiEnabled() { return configManager.chatAiEnabled(); }
    @Override
    public boolean getChatAiGroupManagementEnabled() { return configManager.getChatAiGroupManagementEnabled(); }
    @Override
    public boolean getChatAiAutoAuditEnabled() { return configManager.getChatAiAutoAuditEnabled(); }
    @Override
    public boolean getChatAiAutoDigestEnabled() { return configManager.getChatAiAutoDigestEnabled(); }

    @Override
    public String getChatAiBaseUrl() { return configManager.chatAiBaseUrl(); }

    @Override
    public String getChatAiApiKey() { return configManager.chatAiApiKey(); }

    @Override
    public List<String> getChatAiApiKeys() { return configManager.aiChatKeys(); }

    @Override
    public List<String> getChatAiFallbackModels() { return configManager.aiChatFallbackModels(); }

    @Override
    public String getChatAiBackupBaseUrl() { return configManager.aiChatBackupBaseUrl(); }

    @Override
    public List<String> getChatAiBackupKeys() { return configManager.aiChatBackupKeys(); }

    @Override
    public String getChatAiBackupModel() { return configManager.aiChatBackupModel(); }

    @Override
    public List<String> getChatAiWhitelist() { return configManager.aiChatWhitelist(); }

    @Override
    public List<String> getChatAiBlacklist() { return configManager.aiChatBlacklist(); }

    @Override
    public String getChatAiModel() { return configManager.chatAiModel(); }

    @Override
    public String getChatAiTrigger() { return configManager.chatAiTrigger(); }

    @Override
    public boolean getChatAiThink() { return configManager.chatAiThink(); }

    @Override
    public String getChatAiThinkLevel() { return configManager.chatAiThinkLevel(); }

    @Override
    public String getChatAiThinkParam() { return configManager.chatAiThinkParam(); }

    @Override
    public String getChatAiSystemPrompt() { return configManager.chatAiSystemPrompt(); }

    @Override
    public List<String> getChatAiTools() { return configManager.chatAiTools(); }

    @Override
    public int getChatAiMaxContext() { return configManager.chatAiMaxContext(); }

    @Override
    public int getChatAiCompressTarget() { return configManager.chatAiCompressTarget(); }

    @Override
    public int getChatAiCompressKeep() { return configManager.chatAiCompressKeep(); }

    @Override
    public String getChatAiSearchProvider() { return configManager.chatAiSearchProvider(); }

    @Override
    public String getChatAiSearchApiUrl() { return configManager.chatAiSearchApiUrl(); }

    @Override
    public String getChatAiSearchApiKey() { return configManager.chatAiSearchApiKey(); }

    @Override
    public String getSearchProvider() { return configManager.searchProvider(); }

    @Override
    public String getSearchApiUrl() { return configManager.searchApiUrl(); }

    @Override
    public String getSearchApiKey() { return configManager.searchApiKey(); }

    @Override
    public int getSearchResultCount() { return configManager.searchResultCount(); }

    @Override
    public boolean getSearchFetchPages() { return configManager.searchFetchPages(); }

    @Override
    public String getSearchJsCode() { return configManager.searchJsCode(); }

    @Override
    public boolean getProxyEnabled() { return configManager.proxyEnabled(); }

    @Override
    public boolean isTtsEnabled() { return configManager.ttsEnabled(); }

    @Override
    public String getTtsBaseUrl() { return configManager.ttsBaseUrl(); }

    @Override
    public String getTtsApiKey() { return configManager.ttsApiKey(); }

    @Override
    public String getTtsPublicBaseUrl() { return configManager.ttsPublicBaseUrl(); }

    @Override
    public String getTtsFormat() { return configManager.ttsFormat(); }

    @Override
    public String getTtsPresetModel() { return configManager.ttsPresetModel(); }

    @Override
    public String getTtsNaturalModel() { return configManager.ttsNaturalModel(); }

    @Override
    public String getTtsCloneModel() { return configManager.ttsCloneModel(); }

    @Override
    public String getTtsPresetDefaultVoice() { return configManager.ttsPresetDefaultVoice(); }

    @Override
    public String getTtsNaturalDefaultVoice() { return configManager.ttsNaturalDefaultVoice(); }

    @Override
    public String getTtsCloneVoicesDir() { return configManager.ttsCloneVoicesDir(); }

    @Override
    public String getTtsCloneDefaultVoice() { return configManager.ttsCloneDefaultVoice(); }

    @Override
    public int getTtsMaxPerTurn() { return configManager.ttsMaxPerTurn(); }

    @Override
    public String getTtsUploadMode() { return configManager.getTtsUploadMode(); }

    @Override
    public String getSendPolicy() { return configManager.sendPolicy(); }

    @Override
    public int getGroupPassiveReplyLimit(String groupOpenId) {
        return configManager.groupPassiveReplyLimit(groupOpenId);
    }

    @Override
    public boolean isMemberCheckEnabled() { return configManager.memberCheckEnabled(); }

    @Override
    public int getMemberCheckIntervalMinutes() { return configManager.memberCheckIntervalMinutes(); }

    @Override
    public boolean isMemberCheckNotifyGroup() { return configManager.memberCheckNotifyGroup(); }

    @Override
    public List<String> getBlacklistOpenIds() { return configManager.blacklistOpenIds(); }

    @Override
    public boolean isBlacklistBlockMessages() { return configManager.blacklistBlockMessages(); }

    @Override
    public Map<String, String> getCommandAliasMap() { return configManager.commandAliasMap(); }

    @Override
    public Map<String, String> getCommandAliasRename() { return configManager.commandAliasRename(); }

    @Override
    public String getProxyType() { return configManager.proxyType(); }

    @Override
    public String getProxyHost() { return configManager.proxyHost(); }

    @Override
    public int getProxyPort() { return configManager.proxyPort(); }

    @Override
    public boolean isJoinApproveEnabled() { return configManager.joinApproveEnabled(); }

    @Override
    public int getJoinApproveIntervalSeconds() { return configManager.joinApproveIntervalSeconds(); }

    @Override
    public List<JSONObject> getJoinApproveStrategies() { return configManager.joinApproveStrategies(); }

    @Override
    public String getServerDiagnostics() {
        try {
            return buildServerDiagnostics();
        } catch (Throwable error) {
            return null;
        }
    }

    @Override
    public String getPlayerStatsText(String playerName) {
        org.bukkit.entity.Player player = getServer().getPlayerExact(playerName);
        if (player == null) return null;
        if (FoliaScheduler.owns(player)) {
            try { return buildPlayerStats(playerName); } catch (Throwable error) { return null; }
        }
        if (FoliaScheduler.isTickThread()) return null;
        try {
            return FoliaScheduler.entityFuture(this, player, () -> buildPlayerStats(playerName))
                .get(5, TimeUnit.SECONDS);
        } catch (Throwable error) {
            return null;
        }
    }

    @Override
    public String getProtocolSummary() {
        try {
            return buildProtocolSummary();
        } catch (Throwable error) {
            return null;
        }
    }

    /** 协议与跨版本支持摘要：本服协议 + ViaVersion 支持范围（防御式反射，失败返回 null）。 */
    private String buildProtocolSummary() {
        try {
            Class<?> via = Class.forName("com.viaversion.viaversion.api.Via");
            Object api = via.getMethod("getAPI").invoke(null);
            Object supported = agent.spigot.onlinelist.SkinResolver.call(api, "getSupportedVersions");
            if (!(supported instanceof java.util.Collection)) return null;
            Class<?> pv = Class.forName("com.viaversion.viaversion.api.protocol.version.ProtocolVersion");
            java.lang.reflect.Method get = pv.getMethod("getProtocol", int.class);
            List<int[]> pairs = new ArrayList<>();
            List<String> labels = new ArrayList<>();
            for (Object item : (java.util.Collection<?>) supported) {
                if (!(item instanceof Number)) continue;
                int id = ((Number) item).intValue();
                Object value = get.invoke(null, id);
                Object name = agent.spigot.onlinelist.SkinResolver.call(value, "getName");
                if (name == null) continue;
                String label = name.toString();
                if (label.toLowerCase(Locale.ROOT).contains("snapshot")
                    || label.toLowerCase(Locale.ROOT).contains("unknown")) continue;
                pairs.add(new int[]{id});
                labels.add(label);
            }
            for (int i = 0; i < pairs.size(); i++) {
                for (int j = i + 1; j < pairs.size(); j++) {
                    if (pairs.get(j)[0] < pairs.get(i)[0]) {
                        int[] p = pairs.get(i); pairs.set(i, pairs.get(j)); pairs.set(j, p);
                        String l = labels.get(i); labels.set(i, labels.get(j)); labels.set(j, l);
                    }
                }
            }
            if (labels.isEmpty()) return null;
            return labels.get(0) + " ~ " + labels.get(labels.size() - 1) + "（Via 转换范围）";
        } catch (Throwable error) {
            return null;
        }
    }

    /** 服务器实时诊断文本（TPS 反射 Paper/Spigot 双兼容，失败项自动跳过）。 */
    private String buildServerDiagnostics() {
        Runtime runtime = Runtime.getRuntime();
        long usedMb = (runtime.totalMemory() - runtime.freeMemory()) / 1048576;
        long maxMb = runtime.maxMemory() / 1048576;
        long uptimeMin = java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime() / 60000;
        double[] tps = null;
        try {
            Object spigot = Bukkit.class.getMethod("spigot").invoke(null);
            Object value = spigot.getClass().getMethod("getTPS").invoke(spigot);
            if (value instanceof double[]) tps = (double[]) value;
        } catch (Throwable ignored) { }
        Double mspt = null;
        try {
            Object value = Bukkit.getServer().getClass().getMethod("getAverageTickTime")
                .invoke(Bukkit.getServer());
            if (value instanceof Number) mspt = ((Number) value).doubleValue();
        } catch (Throwable ignored) { }
        StringBuilder sb = new StringBuilder();
        sb.append("服务端: ").append(Bukkit.getName()).append(' ').append(Bukkit.getVersion()).append('\n');
        if (tps != null && tps.length >= 3) {
            sb.append(String.format(Locale.ROOT, "TPS(1m/5m/15m): %.1f / %.1f / %.1f%n", tps[0], tps[1], tps[2]));
        }
        if (mspt != null) sb.append(String.format(Locale.ROOT, "平均 MSPT: %.1f ms%n", mspt));
        sb.append("内存: ").append(usedMb).append("MB 已用 / ").append(maxMb).append("MB 上限").append('\n');
        sb.append("在线玩家: ").append(getServer().getOnlinePlayers().size())
            .append('/').append(getServer().getMaxPlayers()).append('\n');
        sb.append("运行时长: ").append(uptimeMin).append(" 分钟");
        return sb.toString().trim();
    }

    /** 玩家统计文本（在线玩家；统计枚举名跨版本防御）。 */
    private String buildPlayerStats(String playerName) {
        org.bukkit.entity.Player player = getServer().getPlayerExact(playerName);
        if (player == null) return null;
        class Stat {
            int of(String name) {
                try {
                    return player.getStatistic(Statistic.valueOf(name));
                } catch (Throwable error) {
                    return -1;
                }
            }
        }
        Stat stat = new Stat();
        int kills = stat.of("PLAYER_KILLS");
        int mobKills = stat.of("MOB_KILLS");
        int deaths = stat.of("DEATHS");
        int playTicks = stat.of("TOTAL_WORLD_TIME") >= 0
            ? stat.of("TOTAL_WORLD_TIME") : stat.of("PLAY_ONE_MINUTE");
        int minutes = playTicks > 0 ? playTicks / (20 * 60) : 0;
        org.bukkit.Location loc = player.getLocation();
        StringBuilder sb = new StringBuilder();
        sb.append("玩家 ").append(player.getName()).append(":\n");
        if (kills >= 0) sb.append("击杀(玩家/生物): ").append(kills).append(" / ").append(mobKills).append('\n');
        if (deaths >= 0) sb.append("死亡: ").append(deaths).append('\n');
        if (minutes > 0) sb.append("游戏时长: 约 ").append(minutes).append(" 分钟\n");
        sb.append("等级: ").append(player.getLevel())
            .append("(经验 ").append(player.getTotalExperience()).append(")\n");
        sb.append(String.format(Locale.ROOT, "生命: %.1f/20 饥饿: %d/20%n",
            player.getHealth(), player.getFoodLevel()));
        sb.append("位置: ").append(loc.getWorld() != null ? loc.getWorld().getName() : "?")
            .append(" @ ").append(loc.getBlockX()).append(", ").append(loc.getBlockY())
            .append(", ").append(loc.getBlockZ());
        return sb.toString().trim();
    }

    @Override
    public String getAgentThinkVisibility() { return configManager.agentThinkVisibility(); }

    @Override
    public String getAgentThinkLevel() { return configManager.agentThinkLevel(); }

    @Override
    public String getAgentThinkParam() { return configManager.agentThinkParam(); }

    @Override
    public boolean getAgentThinkGuide() { return configManager.agentThinkGuide(); }

    @Override
    public String getAgentThinkGuidePrompt() { return configManager.agentThinkGuidePrompt(); }

    @Override
    public int getAgentCompressTarget() { return configManager.agentCompressTarget(); }

    @Override
    public int getAgentCompressKeep() { return configManager.agentCompressKeep(); }

    @Override
    public String getAgentCompressPrompt() { return configManager.agentCompressPrompt(); }

    @Override
    public int getAgentTruncateDrop() { return configManager.agentTruncateDrop(); }

    @Override
    public boolean setAgentThink(boolean enabled) { return saveAgentConfig("agent.think", enabled); }

    @Override
    public boolean setAgentThinkVisibility(String visibility) {
        return saveAgentConfig("agent.think-visibility", visibility);
    }

    @Override
    public boolean setAgentThinkLevel(String level) {
        return saveAgentConfig("agent.think-level", level);
    }

    @Override
    public boolean setAgentThinkGuide(boolean enabled) {
        return saveAgentConfig("agent.think-guide", enabled);
    }

    @Override
    public boolean setAgentCompressTarget(int target) {
        return saveAgentConfig("agent.context.compress.target", target);
    }

    @Override
    public boolean setAgentCompressKeep(int keep) {
        return saveAgentConfig("agent.context.compress.keep", keep);
    }

    /**
     * 写入单个 Agent 配置项。
     *
     * 深度思考、上下文压缩等设置通过 WebUI 修改，效果必须立刻生效，
     * 因此统一走 applyWebUiConfigChanges 这条通道：写 config.yml、刷新配置缓存，不用重启。
     */
    private boolean saveAgentConfig(String path, Object value) {
        JSONObject changes = new JSONObject();
        changes.put(path, value);
        return applyWebUiConfigChanges(changes);
    }

    @Override
    public boolean getBindingRequireGameVerification() {
        return configManager.bindingRequireGameVerification();
    }

    @Override
    public int getMaxBindings() { return configManager.maxBindings(); }

    @Override
    public boolean isForceBindEnabled() { return configManager.isForceBindEnabled(); }

    @Override
    public List<String> getForceBindGroups() { return configManager.forceBindGroups(); }

    @Override
    public List<String> getVerifyExemptPlayers() { return configManager.verifyExemptPlayers(); }

    /**
     * 写回免验证名单。
     *
     * 走 applyWebUiConfigChanges 这条通用写入通道，保证 config.yml 落盘后
     * 配置缓存同步刷新，不必重启即可生效。
     */
    private boolean saveVerifyExemptPlayers(List<String> players) {
        JSONObject changes = new JSONObject();
        changes.put("binding.verify-exempt", new JSONArray(players));
        return applyWebUiConfigChanges(changes);
    }

    @Override
    public boolean addVerifyExemptPlayer(String playerName) {
        if (playerName == null || playerName.trim().isEmpty()) return false;
        if (isVerifyExempt(playerName)) return true;
        List<String> players = new ArrayList<>(configManager.verifyExemptPlayers());
        players.add(playerName);
        return saveVerifyExemptPlayers(players);
    }

    @Override
    public boolean removeVerifyExemptPlayer(String playerName) {
        if (playerName == null || playerName.trim().isEmpty()) return false;
        List<String> remaining = new ArrayList<>();
        for (String entry : configManager.verifyExemptPlayers()) {
            if (!entry.equalsIgnoreCase(playerName)) remaining.add(entry);
        }
        return saveVerifyExemptPlayers(remaining);
    }

    /**
     * 解绑后立即踢出在线玩家（仅强制绑定开启时由调用方触发）。
     */
    @Override
    public boolean kickUnboundPlayer(String playerName) {
        // 免验证玩家解绑后照样能进服，踢出没有意义
        if (isVerifyExempt(playerName)) return false;
        org.bukkit.entity.Player target = getServer().getPlayerExact(playerName);
        if (target == null) return false;
        String separator = ChatColor.DARK_GRAY.toString() + ChatColor.STRIKETHROUGH
            + new String(new char[30]).replace('\0', '─');
        String reason = separator + "\n"
            + ChatColor.RED.toString() + ChatColor.BOLD + "绑定已解除\n"
            + separator + "\n"
            + ChatColor.GRAY + "你的 QQ 绑定已被解除，本次游戏会话已结束。\n"
            + ChatColor.GRAY + "重新进入服务器时需要重新绑定。";
        // 放到下一 tick，避免在消息回调里直接改变玩家状态（Folia 下必须走实体区域线程）
        FoliaScheduler.runForEntity(this, target, () -> target.kickPlayer(reason));
        log_info("强制绑定: " + playerName + " 已解除绑定，踢出在线会话");
        return true;
    }

    /**
     * 账号被锁定后立即踢出在线玩家。
     * 免验证名单同样不豁免：锁定的优先级高于免验证。
     */
    @Override
    public boolean kickLockedPlayer(String playerName) {
        org.bukkit.entity.Player target = getServer().getPlayerExact(playerName);
        if (target == null) return false;
        String separator = ChatColor.DARK_GRAY.toString() + ChatColor.STRIKETHROUGH
            + new String(new char[30]).replace('\0', '─');
        String reason = separator + "\n"
            + ChatColor.RED.toString() + ChatColor.BOLD + "账号已被锁定\n"
            + separator + "\n"
            + ChatColor.GRAY + "该游戏账号已被绑定者锁定，本次游戏会话已结束。\n"
            + ChatColor.GRAY + "如需恢复，请在 QQ 群执行 /解除锁定 后再重新连接。";
        // 放到下一 tick，避免在消息回调里直接改变玩家状态（Folia 下必须走实体区域线程）
        FoliaScheduler.runForEntity(this, target, () -> target.kickPlayer(reason));
        log_info("账号锁定: " + playerName + " 已被锁定，踢出在线会话");
        return true;
    }

    /**
     * 强制绑定的前置条件是 QQ 机器人可用：玩家被踢出后要能在 QQ 群完成绑定。
     *
     * QQ 连接失败时若仍开着强制绑定，所有未绑定玩家都会被挡在门外且无法完成绑定，
     * 因此这里直接把开关改回 false 并落盘。
     *
     * @return 强制绑定最终是否处于开启状态
     */
    public boolean ensureForceBindAvailable() {
        if (!configManager.isForceBindEnabled()) return false;
        if (QClient.getStarter() != null) return true;
        log_error("QQ 机器人未连接，无法完成强制绑定的验证码流程，已自动关闭 binding.force-bind");
        getConfig().set("binding.force-bind", false);
        saveConfig();
        return false;
    }

    @Override
    public List<String> getCommandBlacklist() { return configManager.commandBlacklist(); }

    /**
     * 命令表（CraftServer#getCommandMap()）不在 Bukkit API 里，只能反射取一次。
     *
     * 取不到就返回 null，黑名单退化为纯文本匹配；取到后可以用它把 /pl 这类别名还原成主名，
     * 否则黑名单里写 plugins、实际执行 pl 就能绕过去。
     */
    private CommandMap resolveCommandMap() {
        CommandMap cached = commandMapCache;
        if (cached != null) return cached;
        try {
            for (java.lang.reflect.Method method : getServer().getClass().getMethods()) {
                if (method.getName().equals("getCommandMap") && method.getParameterCount() == 0) {
                    Object result = method.invoke(getServer());
                    if (result instanceof CommandMap) {
                        commandMapCache = (CommandMap) result;
                        return commandMapCache;
                    }
                }
            }
        } catch (Throwable ignored) { }
        return null;
    }

    @Override
    public String resolveCommandName(String command) {
        try {
            String name = command.trim();
            if (name.startsWith("/")) name = name.substring(1);
            int colon = name.lastIndexOf(':');
            if (colon >= 0) name = name.substring(colon + 1);
            name = name.trim();
            if (name.isEmpty()) return null;
            CommandMap map = resolveCommandMap();
            Command found = map != null ? map.getCommand(name) : null;
            return found != null ? found.getName().toLowerCase(Locale.ROOT) : null;
        } catch (Throwable error) {
            return null;
        }
    }

    @Override
    public int getWebUiPort() {
        return getConfig().getInt("webui-port", 5678);
    }

    @Override
    public String getWebUiBindAddress() {
        String value = getConfig().getString("webui-bind-address", "127.0.0.1");
        return value != null && !value.trim().isEmpty() ? value : "127.0.0.1";
    }

    @Override
    public Map<String, Object> getWebUiConfigValues() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : getConfig().getValues(true).entrySet()) {
            if (!(entry.getValue() instanceof org.bukkit.configuration.ConfigurationSection)) {
                out.put(entry.getKey(), entry.getValue());
            }
        }
        out.put("command-panel.show-admin-commands", configManager.showAdminCommandsInMenu());
        out.put("bot.auto-add-groups", configManager.isAutoAddGroupsEnabled());
        out.put("update-check.enabled", configManager.isUpdateCheckEnabled());
        out.put("update-check.url", configManager.updateCheckUrls());
        out.put("placeholder-api.enabled", configManager.isPlaceholderApiEnabled());
        out.put("agent.hide-fetch-results", configManager.isAgentFetchResultHidden());
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        for (agent.events.commands.RegisteredCommand command : BaseCommand.allCommands()) {
            String name = command.command;
            if (!seen.add(name)) continue;
            if (!out.containsKey("commands." + name) && !out.containsKey("commands." + name + ".enable")) {
                out.put("commands." + name + ".enable", true);
            }
            if (!out.containsKey("commands." + name + ".pushMenu")) {
                out.put("commands." + name + ".pushMenu", true);
            }
            if (!out.containsKey("commands." + name + ".priority")) {
                out.put("commands." + name + ".priority", name.equals("agent") ? 0 : 100);
            }
        }
        return out;
    }

    @Override
    public boolean applyManagedWebUiConfigChanges(JSONObject changes, String revision,
                                                  kotlin.jvm.functions.Function0<Boolean> guard) {
        if (stopping || FoliaScheduler.isTickThread()) return false;
        CompletableFuture<Boolean> waiter = new CompletableFuture<>();
        try {
            reloadExecutor.execute(() -> {
                try {
                    if (!agent.remote.RemoteOperations.revision(this).equals(revision) || !guard.invoke()) {
                        waiter.complete(false);
                        return;
                    }
                    Map<String, Object> snapshot = new LinkedHashMap<>();
                    for (Map.Entry<String, Object> entry : changes.entrySet()) {
                        snapshot.put(entry.getKey(), convertJsonValue(entry.getValue()));
                    }
                    configManager.updateFile(snapshot);
                    requestConfigReload(false, waiter);
                } catch (Exception error) {
                    waiter.complete(false);
                }
            });
            return waiter.get(35, TimeUnit.SECONDS);
        } catch (Exception error) {
            return false;
        }
    }

    @Override
    public boolean applyWebUiConfigChanges(JSONObject changes) {
        if (stopping) return false;
        Map<String, Object> snapshot = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : changes.entrySet()) {
            snapshot.put(entry.getKey(), convertJsonValue(entry.getValue()));
        }
        // 主线程调用方只拿“已受理”；HTTP / 扫码线程必须等到新快照真正切进内存，
        // 否则它紧接着读配置会读到旧值，表现为“第一次保存静默失效”。
        CompletableFuture<Boolean> waiter = FoliaScheduler.isTickThread() ? null : new CompletableFuture<>();
        try {
            reloadExecutor.execute(() -> {
                try {
                    configManager.updateFile(snapshot);
                    requestConfigReload(false, waiter);
                } catch (Exception error) {
                    log_error("WebUI 保存配置失败，原配置保留：" + messageOf(error));
                    if (waiter != null) waiter.complete(false);
                }
            });
            return waiter != null ? waiter.get(30, TimeUnit.SECONDS) : true;
        } catch (java.util.concurrent.TimeoutException error) {
            log_error("等待配置重载超时，保存结果未知，请查看控制台重载日志");
            return false;
        } catch (Exception error) {
            log_error("无法提交配置后台保存：" + messageOf(error));
            return false;
        }
    }

    /**
     * 应用 WebPanel 下发的完整 config.yml。
     *
     * 与 applyWebUiConfigChanges 的逐项写入不同，这里保留“网页上看到的最终文件”语义：
     * 用户在面板里删掉的条目也不会残留在本地。校验通过后先写临时文件再原子替换，
     * 随后走 requestConfigReload 的完整重载通道，不需要重启服务器进程。
     */
    public boolean applyWebPanelConfig(String text) {
        if (stopping) return false;
        try {
            YamlConfiguration incoming = new YamlConfiguration();
            incoming.loadFromString(text);
            // Spigot 的 serverName 是顶层键，并没有 server: 段；用 bot + config-version 校验。
            if (!incoming.contains("bot", true) || !incoming.contains("config-version", true)) {
                log_error("WebPanel 下发的 config.yml 缺少 bot/config-version，已拒绝覆盖");
                return false;
            }
        } catch (Exception error) {
            log_error("WebPanel 下发的 config.yml 无效，原配置保留：" + messageOf(error));
            return false;
        }
        File target = new File(getDataFolder(), "config.yml");
        File temp = new File(target.getParentFile(), "config.yml.webpanel.tmp");
        CompletableFuture<Boolean> waiter = new CompletableFuture<>();
        try {
            reloadExecutor.execute(() -> {
                try {
                    java.nio.file.Files.write(temp.toPath(), text.getBytes(StandardCharsets.UTF_8));
                    java.nio.file.Files.move(temp.toPath(), target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    requestConfigReload(true, waiter);
                } catch (Exception error) {
                    try { temp.delete(); } catch (Throwable ignored) { }
                    log_error("WebPanel 写入 config.yml 失败，原配置保留：" + messageOf(error));
                    waiter.complete(false);
                }
            });
            return waiter.get(60, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException error) {
            log_error("等待 WebPanel 配置重载超时，请查看控制台重载日志");
            return false;
        } catch (Exception error) {
            log_error("无法提交 WebPanel 配置写入：" + messageOf(error));
            return false;
        }
    }

    @Override
    public Map<String, Object> getWebUiGroupConfigValues(String groupId) {
        Map<String, Object> global = new LinkedHashMap<>(getWebUiConfigValues());
        // 在全局值基础上叠加该群的有效命令/面板配置
        String gid = groupId.trim();
        global.put("__groupId", gid);
        global.put("__groupHasOverrides", GroupCommandConfigStore.hasOverrides(gid));
        global.put("command-panel.show-admin-commands", showAdminCommandsInMenu(gid));
        Map<String, Boolean> cmdList = getCommandList(gid);
        Map<String, Boolean> menuList = getCommandMenuList(gid);
        Map<String, Integer> priorities = getCommandMenuPriorities(gid);
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        names.addAll(cmdList.keySet());
        names.addAll(menuList.keySet());
        names.addAll(priorities.keySet());
        for (agent.events.commands.RegisteredCommand command : BaseCommand.allCommands()) names.add(command.command);
        for (String name : names) {
            global.put("commands." + name + ".enable", cmdList.containsKey(name) ? cmdList.get(name) : Boolean.TRUE);
            global.put("commands." + name + ".pushMenu",
                menuList.containsKey(name) ? menuList.get(name) : !COMMANDS_HIDDEN_FROM_MENU_WEBUI.contains(name));
            global.put("commands." + name + ".priority",
                priorities.containsKey(name) ? priorities.get(name) : (name.equals("agent") ? 0 : 100));
            // 兼容 boolean-map/旧读取形态
            global.put("commands." + name, global.get("commands." + name + ".enable"));
        }
        return global;
    }

    @Override
    public boolean applyWebUiGroupConfigChanges(String groupId, JSONObject changes) {
        String gid = groupId.trim();
        if (gid.isEmpty()) return false;
        try {
            Map<String, Object> filtered = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : changes.entrySet()) {
                if (GroupCommandConfigStore.isOverridable(entry.getKey())) {
                    filtered.put(entry.getKey(), convertJsonValue(entry.getValue()));
                }
            }
            if (!GroupCommandConfigStore.applyChanges(gid, filtered)) return false;
            GroupCommandConfigStore.clearCache(gid);
            QClient.syncGroupPanels();
            return true;
        } catch (Exception error) {
            log_error("保存群配置失败 (" + groupId + "): " + messageOf(error));
            return false;
        }
    }

    @Override
    public boolean resetWebUiGroupConfig(String groupId) {
        String gid = groupId.trim();
        if (gid.isEmpty()) return false;
        boolean ok = GroupCommandConfigStore.clear(gid);
        if (ok) {
            GroupCommandConfigStore.syncFolders(configManager.groupOpenIds());
            QClient.syncGroupPanels();
        }
        return ok;
    }

    /** 将 fastjson 值转换为 Bukkit 配置可接受的 Java 类型。 */
    private Object convertJsonValue(Object value) {
        if (value instanceof JSONObject) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : ((JSONObject) value).entrySet()) {
                out.put(entry.getKey(), convertJsonValue(entry.getValue()));
            }
            return out;
        }
        if (value instanceof JSONArray) {
            List<Object> out = new ArrayList<>();
            for (Object entry : (JSONArray) value) out.add(convertJsonValue(entry));
            return out;
        }
        return value;
    }

    @Override
    public List<String> getServerPluginList() {
        List<String> out = new ArrayList<>();
        for (org.bukkit.plugin.Plugin plugin : getServer().getPluginManager().getPlugins()) {
            out.add(plugin.getName());
        }
        java.util.Collections.sort(out);
        return out;
    }

    @Override
    public String getServerCommandHelp(String pluginName, String commandName) {
        if (commandName != null) return formatSingleCommand(commandName);
        if (pluginName != null) return formatPluginCommands(pluginName);
        return formatAllCommands();
    }

    private String formatSingleCommand(String commandName) {
        Command cmd = findCommand(commandName);
        if (cmd == null) return "未找到命令: /" + commandName;
        return formatCommandDetail(cmd);
    }

    /** 查找命令：优先插件命令，其次命令表（兼容原版命令与别名）。 */
    private Command findCommand(String commandName) {
        PluginCommand pluginCommand = getServer().getPluginCommand(commandName);
        if (pluginCommand != null) return pluginCommand;
        Object resolved = resolveCommandMapObject();
        if (resolved instanceof CommandMap) {
            try {
                Command found = ((CommandMap) resolved).getCommand(commandName);
                if (found != null) return found;
            } catch (Exception ignored) { }
        }
        Map<String, Command> known = resolved != null ? readKnownCommands(resolved) : null;
        if (known != null) {
            Command found = known.get(commandName.toLowerCase(Locale.ROOT));
            if (found != null) return found;
            for (Command entry : known.values()) {
                if (entry.getName().equalsIgnoreCase(commandName)) return entry;
            }
        }
        return null;
    }

    /** 统一格式化命令详情，兼容插件命令与原版（默认）命令。 */
    private String formatCommandDetail(Command cmd) {
        StringBuilder sb = new StringBuilder();
        sb.append("命令：/").append(cmd.getName()).append('\n');
        if (!cmd.getAliases().isEmpty()) {
            sb.append("别名：").append(String.join(", ", cmd.getAliases())).append('\n');
        }
        if (cmd.getDescription() != null && !cmd.getDescription().trim().isEmpty()) {
            sb.append("描述：").append(cmd.getDescription()).append('\n');
        }
        String usage = cmd.getUsage() != null ? cmd.getUsage().trim() : "";
        if (!usage.isEmpty() && !usage.equals("/<command>")) {
            sb.append("用法：").append(usage).append('\n');
        }
        if (cmd.getPermission() != null && !cmd.getPermission().trim().isEmpty()) {
            sb.append("权限：").append(cmd.getPermission()).append('\n');
        }
        if (cmd instanceof PluginCommand) {
            org.bukkit.plugin.Plugin owner = ((PluginCommand) cmd).getPlugin();
            if (owner != null) sb.append("所属插件：").append(owner.getName()).append('\n');
        } else {
            sb.append("类型：原版命令（服务器版本：").append(getServer().getVersion()).append("）\n");
            sb.append("提示：原版命令的具体参数与语法请按服务器版本使用，可在游戏内执行 /help <命令> 查看。");
        }
        return sb.toString().trim();
    }

    private String formatPluginCommands(String pluginName) {
        org.bukkit.plugin.Plugin plugin = getServer().getPluginManager().getPlugin(pluginName);
        if (plugin == null) {
            return "未找到插件：" + pluginName + "（可用插件：" + String.join(", ", getServerPluginList()) + "）";
        }
        Map<String, Map<String, Object>> commands = plugin.getDescription().getCommands();
        if (commands == null || commands.isEmpty()) {
            return "插件 " + plugin.getName() + " 没有注册命令。";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("插件 ").append(plugin.getName()).append(" 注册的命令：\n");
        List<String> labels = new ArrayList<>(commands.keySet());
        java.util.Collections.sort(labels);
        for (String label : labels) {
            Map<String, Object> meta = commands.get(label);
            String desc = "";
            if (meta != null && meta.get("description") != null) {
                String value = meta.get("description").toString().trim();
                if (!value.isEmpty()) desc = " - " + value;
            }
            sb.append('/').append(label).append(desc).append('\n');
        }
        return sb.toString().trim();
    }

    private String formatAllCommands() {
        Object resolved = resolveCommandMapObject();
        Map<String, Command> known = resolved != null ? readKnownCommands(resolved) : null;
        java.util.SortedMap<String, List<String>> perPlugin = new java.util.TreeMap<>();
        if (known != null) {
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (Command cmd : known.values()) {
                String label = cmd.getName();
                if (label == null || !seen.add(label)) continue;
                String owner = cmd instanceof PluginCommand && ((PluginCommand) cmd).getPlugin() != null
                    ? ((PluginCommand) cmd).getPlugin().getName() : "原版命令";
                List<String> labels = perPlugin.get(owner);
                if (labels == null) {
                    labels = new ArrayList<>();
                    perPlugin.put(owner, labels);
                }
                labels.add(label);
            }
        } else {
            for (org.bukkit.plugin.Plugin plugin : getServer().getPluginManager().getPlugins()) {
                Map<String, Map<String, Object>> commands = plugin.getDescription().getCommands();
                if (commands != null && !commands.isEmpty()) {
                    perPlugin.put(plugin.getName(), new ArrayList<>(commands.keySet()));
                }
            }
        }
        if (perPlugin.isEmpty()) return "服务器没有可查询的命令。";
        StringBuilder sb = new StringBuilder();
        sb.append("服务器命令概览：\n");
        for (Map.Entry<String, List<String>> entry : perPlugin.entrySet()) {
            List<String> labels = new ArrayList<>(entry.getValue());
            java.util.Collections.sort(labels);
            sb.append("- ").append(entry.getKey()).append("：").append(String.join(", ", labels)).append('\n');
        }
        if (known == null) sb.append("（仅列出插件命令，原版命令表访问失败）");
        return sb.toString().trim();
    }

    /** 从命令表对象中读取全部命令映射，兼容不同版本字段名。 */
    private Map<String, Command> readKnownCommands(Object commandMap) {
        for (String fieldName : new String[]{"knownCommands", "commandMap"}) {
            try {
                java.lang.reflect.Field field = commandMap.getClass().getDeclaredField(fieldName);
                field.setAccessible(true);
                Object map = field.get(commandMap);
                if (map instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Command> typed = (Map<String, Command>) map;
                    return typed;
                }
            } catch (Exception error) {
                log_debug("Agent 读取 " + fieldName + " 字段失败: " + messageOf(error));
            }
        }
        try {
            java.lang.reflect.Method method = commandMap.getClass().getMethod("getKnownCommands");
            Object map = method.invoke(commandMap);
            if (map instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Command> typed = (Map<String, Command>) map;
                return typed;
            }
        } catch (Exception error) {
            log_debug("Agent 调用 getKnownCommands 失败: " + messageOf(error));
        }
        return null;
    }

    private Object resolveCommandMapObject() {
        // 1) 直接调用 getCommandMap()
        try {
            java.lang.reflect.Method method = getServer().getClass().getMethod("getCommandMap");
            Object result = method.invoke(getServer());
            if (result != null) return result;
            log_debug("Agent getCommandMap() 返回 null");
        } catch (Exception error) {
            log_debug("Agent 反射 getCommandMap 失败: " + messageOf(error));
        }
        // 2) 遍历方法，找返回 CommandMap 的无参方法
        try {
            for (java.lang.reflect.Method method : getServer().getClass().getMethods()) {
                if (method.getParameterCount() == 0
                    && CommandMap.class.isAssignableFrom(method.getReturnType())) {
                    Object result = method.invoke(getServer());
                    if (result != null) return result;
                }
            }
        } catch (Exception error) {
            log_debug("Agent 遍历命令表方法失败: " + messageOf(error));
        }
        log_warning("Agent 无法访问服务器命令表，AI 命令帮助功能将不可用");
        return null;
    }

    @Override
    public String getServerLogs(Integer lines, String keyword) {
        File logFile = resolveLogFile();
        if (logFile == null) return "无法定位服务端日志文件（logs/latest.log）";
        List<String> allLines;
        try {
            allLines = java.nio.file.Files.readAllLines(logFile.toPath(), StandardCharsets.UTF_8);
        } catch (Throwable error) {
            return "读取服务端日志失败：" + messageOf(error);
        }
        int lineCount = Math.min(Math.max(lines != null ? lines : 50, 1), 500);
        String kw = keyword != null ? keyword.trim() : "";
        if (kw.isEmpty()) kw = null;
        int context = 5;
        List<String> selected;
        Integer matchCount = null;
        if (kw != null) {
            List<Integer> indices = new ArrayList<>();
            for (int i = 0; i < allLines.size(); i++) {
                if (allLines.get(i).toLowerCase(Locale.ROOT).contains(kw.toLowerCase(Locale.ROOT))) {
                    indices.add(i);
                }
            }
            if (indices.isEmpty()) {
                return "未在服务端日志中找到包含「" + kw + "」的内容。";
            }
            matchCount = indices.size();
            int from = Math.max(indices.get(0) - context, 0);
            int to = Math.min(indices.get(indices.size() - 1) + context, allLines.size() - 1);
            selected = allLines.subList(from, to + 1);
        } else {
            selected = new ArrayList<>(allLines.subList(
                Math.max(allLines.size() - lineCount, 0), allLines.size()));
        }
        String content = String.join("\n", selected);
        String tip = matchCount != null
            ? "\n\n(按关键词「" + kw + "」过滤，共匹配 " + matchCount + " 处)" : "";
        return content + tip;
    }

    /** 定位服务端日志文件 logs/latest.log。 */
    private File resolveLogFile() {
        List<File> candidates = new ArrayList<>();
        try {
            candidates.add(new File(new File(getServer().getWorldContainer(), "logs"), "latest.log"));
        } catch (Throwable ignored) { }
        try {
            File parent = getServer().getWorldContainer().getParentFile();
            if (parent != null) candidates.add(new File(new File(parent, "logs"), "latest.log"));
        } catch (Throwable ignored) { }
        candidates.add(new File("logs/latest.log"));
        for (File candidate : candidates) {
            if (candidate.isFile()) return candidate;
        }
        return null;
    }

    @Override
    public void log_info(String msg) { getLogger().info(msg); }

    @Override
    public void log_warning(String msg) { getLogger().warning(msg); }

    @Override
    public void log_error(String msg) { getLogger().severe(msg); }

    @Override
    public void log_debug(String msg) { getLogger().info(msg); }
}
