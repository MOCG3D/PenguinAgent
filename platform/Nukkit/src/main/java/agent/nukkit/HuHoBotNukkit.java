package agent.nukkit;

import agent.HuHoBot;
import agent.ai.ExtensionBridge;
import agent.provider.AdminMode;
import agent.provider.ChatFormat;
import agent.provider.CustomCommandDetail;
import agent.provider.HExecution;
import agent.provider.Motd;
import agent.provider.PlayerEventFormat;
import agent.provider.WhiteList;
import agent.tools.Cancelable;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import kotlin.Pair;
import org.powernukkitx.Player;
import org.powernukkitx.command.Command;
import org.powernukkitx.command.CommandSender;
import org.powernukkitx.command.ConsoleCommandSender;
import org.powernukkitx.event.EventHandler;
import org.powernukkitx.event.Listener;
import org.powernukkitx.event.player.PlayerChatEvent;
import org.powernukkitx.event.player.PlayerDeathEvent;
import org.powernukkitx.event.player.PlayerJoinEvent;
import org.powernukkitx.event.player.PlayerQuitEvent;
import org.powernukkitx.plugin.PluginBase;

/**
 * HuHoBot 原生 Nukkit / PowerNukkitX 适配器（Java 手写版）。
 *
 * 复用 common-Bot 全部公共运行时（QQ 客户端、AI Agent、WebUI、存储、远程管理），
 * 这里只做平台原语：日志、配置、调度、命令执行、事件桥接。
 */
public class HuHoBotNukkit extends PluginBase implements HuHoBot, Listener {

    /** 仓库核心版本（与主插件 HuHoBot-Penguin 一致）。 */
    public static final String CORE_VERSION = "2.2.0";
    /** Nukkit 平台适配层自身版本（独立演进）。 */
    public static final String ADAPTER_VERSION = "1.0.0";

    private static volatile HuHoBotNukkit instance;

    private NukkitConfigManager configManager;
    private agent.render.ActivityStore activityStore;

    public static HuHoBotNukkit getInstance() { return instance; }

    public NukkitConfigManager getConfigManager() { return configManager; }

    public agent.render.ActivityStore getActivityStore() { return activityStore; }

    @Override
    public void onEnable() {
        instance = this;
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true");
        }
        configManager = new NukkitConfigManager(this);
        configManager.initialize();
        new File(getDataFolder(), "data").mkdirs();
        log_info("HuHoBot Penguin（Nukkit 原生版）核心 v" + CORE_VERSION
            + " · 适配 v" + ADAPTER_VERSION + " 正在加载…");
        // 公共运行时：配置、Markdown 模板、WebUI、远程管理、QQ 客户端、OTA 检查
        try {
            initializeRuntime();
            // ── 全端通用功能：玩家统计 / 聊天记录 / 每日群报 / 在线历史 ──
            activityStore = new agent.render.ActivityStore(new File(configManager.dataDirectory(), "activity.db"));
            activityStore.start();
            agent.chatlog.ChatLogStore.configure(configManager.chatlogKeep());
            agent.monitor.DailyReportTask.start(this);
            File dataDirectory = configManager.dataDirectory();
            agent.monitor.OnlineHistoryStore.configure(
                dataDirectory.getParentFile() != null ? dataDirectory.getParentFile() : new File("."));
        } catch (Throwable t) {
            log_error("公共运行时启动失败，完整堆栈如下：");
            t.printStackTrace();
            throw t;
        }
        getServer().getPluginManager().registerEvents(this, this);
        startBridgeServer();
        log_info("HuHoBot Penguin（Nukkit 原生版）已加载；WebUI 端口 " + getWebUiPort());
    }

    @Override
    public void onDisable() {
        stopBridgeServer();
        agent.monitor.DailyReportTask.stop();
        agent.monitor.OnlineHistoryStore.closeAsync();
        if (activityStore != null) activityStore.stop();
        shutdownRuntime();
    }

    /* ───────────────── LoggerProvider ───────────────── */

    @Override
    public void log_info(String message) { getLogger().info(message); }

    @Override
    public void log_warning(String message) { getLogger().warning(message); }

    @Override
    public void log_error(String message) { getLogger().error(message); }

    @Override
    public void log_debug(String message) { getLogger().debug(message); }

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
    public String getPlatform() { return "Nukkit"; }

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
    public AdminMode getAdminMode() { return configManager.adminMode(); }

    @Override
    public List<String> getAdminList() { return configManager.adminOpenIds(); }

    @Override
    public List<String> getGroupOpenIdList() { return configManager.groupOpenIds(); }

    @Override
    public List<CustomCommandDetail> getCustomCommands() { return configManager.customCommands(); }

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
    public HExecution createCommandExecutor() { return new ConsoleExecution(this); }

    @Override
    public boolean sendPlayerWarning(String playerName, String message) {
        for (Player player : getServer().getOnlinePlayers().values()) {
            if (player.getName().equals(playerName)) {
                player.sendMessage("§c[消息审核] §f" + message);
                return true;
            }
        }
        return false;
    }

    /* ───────────────── MessageProvider ───────────────── */

    @Override
    public void broadcastMessage(String msg) {
        for (Player player : getServer().getOnlinePlayers().values()) player.sendMessage(msg);
        ((CommandSender) getServer()).sendMessage(msg);
    }

    @Override
    public void broadcastMessage(String msg, List<String> highlightedPlayers) {
        for (Player player : getServer().getOnlinePlayers().values()) {
            player.sendMessage(msg);
            // 提示音：PNX 端 Player 无 playSound，先用纯文本高亮
        }
        ((CommandSender) getServer()).sendMessage(msg);
    }

    /* ───────────────── SchedulerProvider ───────────────── */

    @Override
    public Cancelable submit(Runnable task) {
        org.powernukkitx.scheduler.TaskHandler handler = getServer().getScheduler().scheduleTask(this, task);
        return new Cancelable() {
            @Override
            public void cancel() { handler.cancel(); }
        };
    }

    @Override
    public Cancelable submitLater(long delay, Runnable task) {
        int ticks = (int) Math.max(delay / 50, 0);
        org.powernukkitx.scheduler.TaskHandler handler = getServer().getScheduler().scheduleDelayedTask(task, ticks);
        return new Cancelable() {
            @Override
            public void cancel() { handler.cancel(); }
        };
    }

    @Override
    public Cancelable submitTimer(long delay, long period, Runnable task) {
        int periodTicks = (int) Math.max(period / 50, 1);
        org.powernukkitx.scheduler.TaskHandler handler = getServer().getScheduler().scheduleRepeatingTask(this, task, periodTicks);
        return new Cancelable() {
            @Override
            public void cancel() { handler.cancel(); }
        };
    }

    /* ───────────────── 平台数据 ───────────────── */

    @Override
    public List<String> getOnlineList() {
        List<String> out = new ArrayList<>();
        for (Player player : getServer().getOnlinePlayers().values()) out.add(player.getName());
        return out;
    }

    @Override
    public boolean installAddon(String fileName, byte[] bytes) {
        try {
            File addons = new File(getDataFolder().getParentFile(), "HuHoBotPenguin-addons");
            addons.mkdirs();
            java.nio.file.Files.write(new File(addons, fileName).toPath(), bytes);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public boolean removeAddon(String fileName) {
        File addons = new File(getDataFolder().getParentFile(), "HuHoBotPenguin-addons");
        return new File(addons, fileName).delete();
    }

    /* ───────────────── Agent Pro 扩展桥（Nukkit 无脚本引擎，暂不提供） ───────────────── */

    /* ───────────────── /huhobot 管理命令（plugin.yml 声明） ───────────────── */

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String first = args.length > 0 ? args[0].toLowerCase() : "";
        switch (first) {
            case "reload": {
                reloadPluginConfig();
                sender.sendMessage("§a[HuHoBot] 配置已重载");
                break;
            }
            case "status": {
                sender.sendMessage("§a[HuHoBot] 核心版本: v" + CORE_VERSION
                    + "（仓库） · Nukkit 适配: v" + ADAPTER_VERSION);
                sender.sendMessage("§a[HuHoBot] 在线: " + getOnlineList().size() + " 人");
                sender.sendMessage("§a[HuHoBot] WebUI: " + getWebUiBindAddress() + ":" + getWebUiPort());
                break;
            }
            default:
                sender.sendMessage("§e[HuHoBot] 用法: /huhobot <reload|status>");
        }
        return true;
    }

    /* ───────────────── 玩家信息卡片（与 Spigot 端同链路） ───────────────── */

    @Override
    public byte[] getPlayerInfoCardImage(String playerName) {
        try {
            agent.render.ActivityStore store = activityStore;
            if (store == null) return null;
            Player online = null;
            try {
                for (Player player : getServer().getOnlinePlayers().values()) {
                    if (player.getName().equals(playerName)) { online = player; break; }
                }
            } catch (Throwable ignored) { }
            String uuid = online != null
                ? online.getUniqueId().toString()
                : store.findUuidByName(playerName);
            // 皮肤：默认皮肤提供器（Steve/Alex 按 uuid 分布）；网络皮肤获取为 Nukkit 端增强项
            agent.render.PlayerSkin skin = null;
            try {
                skin = agent.render.DefaultPlayerSkinProvider.defaultSkin(uuid, "1.21");
            } catch (Throwable ignored) { }
            BufferedImage model = null;
            if (skin != null) {
                try {
                    agent.render.PlayerModelRenderer renderer = new agent.render.PlayerModelRenderer(180, 360);
                    if (online != null) {
                        agent.render.ArmorEquipmentSet equipment = null;
                        try {
                            equipment = agent.render.ArmorEquipmentSet.fromDescriptors(buildArmorDescriptors(online));
                        } catch (Throwable ignored) { }
                        agent.render.EquipmentAssetResolver assets = null;
                        try { assets = new agent.render.EquipmentAssetResolver(); } catch (Throwable ignored) { }
                        model = renderer.render(skin, equipment, assets);
                    } else {
                        model = renderer.render(skin);
                    }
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
            String worldName = "";
            try {
                if (online != null && online.getLevel() != null) worldName = online.getLevel().getFolderName();
            } catch (Throwable ignored) { }
            return agent.render.PlayerInfoCardRenderer.render(store,
                new agent.render.PlayerInfoCardRenderer.Prepared(playerName, online != null, head, model, worldName, null));
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 平台侧盔甲描述符构建（Nukkit 物品 → 视觉描述符）。 */
    private Map<agent.render.ArmorSlot, agent.render.ArmorVisualDescriptor> buildArmorDescriptors(Player player) {
        Map<agent.render.ArmorSlot, agent.render.ArmorVisualDescriptor> out = new LinkedHashMap<>();
        try {
            Object inv = player.getInventory();
            List<Pair<agent.render.ArmorSlot, Object>> slots = new ArrayList<>();
            slots.add(new Pair<>(agent.render.ArmorSlot.HEAD, callInv(inv, "getHelmet")));
            slots.add(new Pair<>(agent.render.ArmorSlot.CHEST, callInv(inv, "getChestplate")));
            slots.add(new Pair<>(agent.render.ArmorSlot.LEGS, callInv(inv, "getLeggings")));
            slots.add(new Pair<>(agent.render.ArmorSlot.FEET, callInv(inv, "getBoots")));
            for (Pair<agent.render.ArmorSlot, Object> pair : slots) {
                Object item = pair.getSecond();
                if (item == null) continue;
                Object idObj = callGetter(item, "getId");
                String name = String.valueOf(idObj).toLowerCase();
                String family;
                if (name.contains("netherite")) family = "netherite";
                else if (name.contains("diamond")) family = "diamond";
                else if (name.contains("golden") || name.contains("gold")) family = "gold";
                else if (name.contains("iron")) family = "iron";
                else if (name.contains("chain")) family = "chainmail";
                else if (name.contains("leather")) family = "leather";
                else if (name.contains("turtle")) family = "turtle_scute";
                else if (name.contains("copper")) family = "copper";
                else continue;
                out.put(pair.getFirst(),
                    new agent.render.ArmorVisualDescriptor(pair.getFirst(), family, null, null, null, false));
            }
        } catch (Throwable ignored) { }
        return out;
    }

    private Object callInv(Object inv, String method) {
        try { return inv.getClass().getMethod(method).invoke(inv); } catch (Throwable ignored) { return null; }
    }

    private Object callGetter(Object target, String method) {
        try { return target.getClass().getMethod(method).invoke(target); } catch (Throwable ignored) { return null; }
    }

    /* ───────────────── 事件桥接：游戏 → QQ ───────────────── */

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        GameEvents.onJoin(this, event.getPlayer().getName());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        GameEvents.onQuit(this, event.getPlayer().getName());
    }

    @EventHandler
    public void onChat(PlayerChatEvent event) {
        if (event.isCancelled()) return;
        GameEvents.onChat(this, event.getPlayer().getName(), event.getMessage());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        String deathMessage = "";
        try {
            Object message = event.getDeathMessage();
            if (message != null) {
                Object text = message.getClass().getMethod("getText").invoke(message);
                deathMessage = text instanceof String ? (String) text : "";
            }
        } catch (Throwable ignored) { }
        GameEvents.onDeath(this, event.getEntity().getName(), deathMessage);
    }
}
