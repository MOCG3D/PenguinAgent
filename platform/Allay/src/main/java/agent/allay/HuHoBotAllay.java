package agent.allay;

import agent.HuHoBot;
import agent.provider.ChatFormat;
import agent.provider.HExecution;
import agent.provider.Motd;
import agent.provider.PlayerEventFormat;
import agent.provider.WhiteList;
import agent.tools.Cancelable;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.allaymc.api.plugin.Plugin;
import org.allaymc.api.server.Server;

/**
 * HuHoBot 原生 Allay 适配器（Java 手写版）。
 *
 * 复用 common-Bot 全部公共运行时（QQ 客户端、AI Agent、WebUI、存储、远程管理），
 * 这里只做平台原语：日志、配置、调度、命令执行、事件桥接。
 */
public class HuHoBotAllay extends Plugin implements HuHoBot {

    /** 仓库核心版本（与主插件 HuHoBot-Penguin 一致）。 */
    public static final String CORE_VERSION = "2.2.0";
    /** Allay 平台适配层自身版本（独立演进）。 */
    public static final String ADAPTER_VERSION = "1.0.0";

    private static volatile HuHoBotAllay instance;

    private AllayConfigManager configManager;
    private agent.render.ActivityStore activityStore;

    public static HuHoBotAllay getInstance() { return instance; }

    public AllayConfigManager getConfigManager() { return configManager; }

    public agent.render.ActivityStore getActivityStore() { return activityStore; }

    @Override
    public void onEnable() {
        instance = this;
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true");
        }
        configManager = new AllayConfigManager(this);
        configManager.initialize();
        // 分支迁移：其它发行版/分支的 jar 直接替换为本分支时，自动迁移配置并矫正 URL
        agent.migration.BranchMigration.setFlatYamlLoader(AllayConfigManager::parseYaml);
        try {
            agent.migration.BranchMigration.run(
                getPluginContainer().dataFolder().toFile(), configManager.configFile,
                message -> { log_info(message); return kotlin.Unit.INSTANCE; });
        } catch (Throwable t) {
            log_warning("分支迁移跳过: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
        }
        log_info("HuHoBot Penguin（Allay 原生版）核心 v" + CORE_VERSION
            + " · 适配 v" + ADAPTER_VERSION + " 正在加载…");
        // ── 全端通用功能：玩家统计 / 聊天记录 / 每日群报 / 在线历史 ──
        activityStore = new agent.render.ActivityStore(new File(configManager.dataDirectory(), "activity.db"));
        activityStore.start();
        agent.chatlog.ChatLogStore.configure(configManager.chatlogKeep());
        agent.monitor.DailyReportTask.start(this);
        File dataDirectory = configManager.dataDirectory();
        agent.monitor.OnlineHistoryStore.configure(
            dataDirectory.getParentFile() != null ? dataDirectory.getParentFile() : new File("."));

        // 公共运行时：配置、Markdown 模板、WebUI、远程管理、QQ 客户端、OTA 检查
        initializeRuntime();
        GameEvents.registerAll(this);
        log_info("HuHoBot Penguin（Allay 原生版）已加载；WebUI 端口 " + getWebUiPort());
    }

    @Override
    public void onDisable() {
        if (activityStore != null) activityStore.stop();
        stopBridgeServer();
        shutdownRuntime();
    }

    /* ───────────────── LoggerProvider ───────────────── */

    @Override
    public void log_info(String message) { getPluginLogger().info(message); }

    @Override
    public void log_warning(String message) { getPluginLogger().warn(message); }

    @Override
    public void log_error(String message) { getPluginLogger().error(message); }

    @Override
    public void log_debug(String message) { getPluginLogger().debug(message); }

    /* ───────────────── 配置 ───────────────── */

    @Override
    public File getConfigFile() { return configManager.configFile; }

    @Override
    public String getBotAppId() { return configManager.botAppId(); }

    @Override
    public String getBotSecret() { return configManager.botSecret(); }

    @Override
    public String getBotName() { return configManager.botName(); }

    @Override
    public String getPlatform() { return "Allay"; }

    @Override
    public String getPluginVersion() { return CORE_VERSION; }

    @Override
    public ChatFormat getChatFormat() { return configManager.chatFormat(); }

    @Override
    public Motd getMotd() { return configManager.motd(); }

    @Override
    public PlayerEventFormat getPlayerEventFormat() { return configManager.playerEventFormat(); }

    @Override
    public WhiteList getWhiteList() { return configManager.whiteList(); }

    @Override
    public List<String> getFilterRegexList() { return configManager.filterRegexList(); }

    @Override
    public agent.provider.AdminMode getAdminMode() { return configManager.adminMode(); }

    @Override
    public List<String> getAdminList() { return configManager.adminOpenIds(); }

    @Override
    public List<String> getGroupOpenIdList() { return configManager.groupOpenIds(); }

    @Override
    public int getWebUiPort() { return configManager.webUiPort(); }

    @Override
    public String getWebUiBindAddress() { return configManager.webUiBindAddress(); }

    @Override
    public void reloadPluginConfig() {
        configManager.reload();
        reloadRuntimeConfig();
    }

    /* ───────────────── CommandProvider ───────────────── */

    @Override
    public HExecution createCommandExecutor() { return new AllayConsoleExecution(); }

    @Override
    public boolean sendPlayerWarning(String playerName, String message) {
        for (org.allaymc.api.player.Player player
            : Server.getInstance().getPlayerManager().getPlayers().values()) {
            if (player.getOriginName().equals(playerName)) {
                try { player.sendMessage("§c[消息审核] §f" + message); } catch (Throwable ignored) { }
                return true;
            }
        }
        return false;
    }

    /* ───────────────── MessageProvider ───────────────── */

    @Override
    public void broadcastMessage(String msg) {
        for (org.allaymc.api.player.Player player
            : Server.getInstance().getPlayerManager().getPlayers().values()) {
            try { player.sendMessage(msg); } catch (Throwable ignored) { }
        }
        Server.getInstance().sendMessage(msg);
    }

    @Override
    public void broadcastMessage(String msg, List<String> highlightedPlayers) {
        for (org.allaymc.api.player.Player player
            : Server.getInstance().getPlayerManager().getPlayers().values()) {
            try { player.sendMessage(msg); } catch (Throwable ignored) { }
        }
        Server.getInstance().sendMessage(msg);
    }

    /* ───────────────── 玩家信息卡片（与 Spigot 端同链路） ───────────────── */

    @Override
    public byte[] getPlayerInfoCardImage(String playerName) {
        try {
            agent.render.ActivityStore store = activityStore;
            if (store == null) return null;
            org.allaymc.api.player.Player online = null;
            for (org.allaymc.api.player.Player player
                : Server.getInstance().getPlayerManager().getPlayers().values()) {
                if (player.getOriginName().equals(playerName)) { online = player; break; }
            }
            String uuid = online != null ? online.toString() : store.findUuidByName(playerName);
            agent.render.PlayerSkin skin;
            try { skin = agent.render.DefaultPlayerSkinProvider.defaultSkin(); }
            catch (Throwable ignored) { skin = null; }
            BufferedImage model = null;
            if (skin != null) {
                try {
                    model = new agent.render.PlayerModelRenderer(180, 360).render(skin);
                } catch (Throwable ignored) { }
            }
            BufferedImage head = null;
            if (skin != null) {
                try {
                    BufferedImage head0 = skin.getImage().getSubimage(8, 8, 8, 8);
                    BufferedImage img = new BufferedImage(54, 54, BufferedImage.TYPE_INT_ARGB);
                    java.awt.Graphics2D g = img.createGraphics();
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                    g.drawImage(head0, 0, 0, 54, 54, null);
                    g.dispose();
                    head = img;
                } catch (Throwable ignored) { }
            }
            return agent.render.PlayerInfoCardRenderer.render(store,
                new agent.render.PlayerInfoCardRenderer.Prepared(
                    playerName, online != null, head, model, "", null));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /* ───────────────── SchedulerProvider（tick = 50ms，Allay 20tps） ───────────────── */

    private org.allaymc.api.scheduler.Scheduler scheduler() {
        return Server.getInstance().getScheduler();
    }

    @Override
    public Cancelable submit(Runnable task) {
        scheduler().scheduleDelayed(this, task, 0);
        return new Cancelable() {
            @Override
            public void cancel() { }
        };
    }

    @Override
    public Cancelable submitLater(long delay, Runnable task) {
        int ticks = (int) Math.max(delay / 50, 0);
        scheduler().scheduleDelayed(this, task, ticks);
        return new Cancelable() {
            @Override
            public void cancel() { }
        };
    }

    @Override
    public Cancelable submitTimer(long delay, long period, Runnable task) {
        int periodTicks = (int) Math.max(period / 50, 1);
        scheduler().scheduleRepeating(this, task, periodTicks);
        return new Cancelable() {
            @Override
            public void cancel() { }
        };
    }

    /* ───────────────── 平台数据 ───────────────── */

    @Override
    public List<String> getOnlineList() {
        List<String> out = new ArrayList<>();
        for (org.allaymc.api.player.Player player
            : Server.getInstance().getPlayerManager().getPlayers().values()) {
            out.add(player.getOriginName());
        }
        return out;
    }

    @Override
    public boolean installAddon(String fileName, byte[] bytes) {
        try {
            File dir = new File(getPluginContainer().dataFolder().toFile(), "addons");
            dir.mkdirs();
            java.nio.file.Files.write(new File(dir, fileName).toPath(), bytes);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public boolean removeAddon(String fileName) {
        File dir = new File(getPluginContainer().dataFolder().toFile(), "addons");
        return new File(dir, fileName).delete();
    }
}
