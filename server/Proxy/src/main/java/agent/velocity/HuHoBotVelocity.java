package agent.velocity;

import agent.adapter.config.YamlConfig;
import agent.provider.AdminMode;
import agent.provider.ChatFormat;
import agent.provider.CustomCommandDetail;
import agent.provider.HExecution;
import agent.provider.Motd;
import agent.provider.PlayerEventFormat;
import agent.provider.WhiteList;
import agent.tools.Cancelable;
import agent.proxy.HuHoBotProxy;
import agent.proxy.redis.RedisManager;
import agent.provider.LogSafety;
import com.alibaba.fastjson.JSONObject;
import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import kotlin.jvm.functions.Function0;
import org.slf4j.Logger;

/** HuHoBot Penguin Velocity 适配器（Java 手写版）。 */
public class HuHoBotVelocity implements agent.proxy.HuHoBotProxy {
    private final ProxyServer server;
    private final Logger logger;
    private final Path dataDirectory;
    private final PluginContainer pluginContainer;
    private YamlConfig config;
    private RedisManager redisManagerField;

    @Inject
    public HuHoBotVelocity(ProxyServer server, Logger logger, @DataDirectory Path dataDirectory,
                           PluginContainer pluginContainer) {
        this.server = server;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
        this.pluginContainer = pluginContainer;
    }

    @Override
    public RedisManager getRedisManager() { return redisManagerField; }

    public void setRedisManager(RedisManager manager) { redisManagerField = manager; }

    public ProxyServer getServer() { return server; }

    @Subscribe
    public void onProxyInitialization(ProxyInitializeEvent event) {
        for (String line : agent.provider.StartupBanner.lines(getPluginVersion(), "Velocity", false)) {
            log_info(line);
        }
        config = new YamlConfig(dataDirectory.resolve("config.yml").toFile(), 25565,
            message -> log_warning(message));
        config.initialize(() -> getClass().getClassLoader().getResourceAsStream("proxy-config.yml"));
        initializeRedis();
        server.getCommandManager().register(
            server.getCommandManager().metaBuilder("huhobot").aliases("hb").build(),
            new agent.velocity.commands.HuHoBotCommand(this));
        server.getEventManager().register(this, new agent.velocity.events.GameChat());
        initializeRuntime();
        log_info("HuHoBotPenguin Velocity 已加载");
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        if (redisManagerField != null) redisManagerField.disconnect();
        redisManagerField = null;
        shutdownRuntime();
    }

    @Override
    public void reloadPluginConfig() {
        for (String line : agent.provider.StartupBanner.lines(getPluginVersion(), "Velocity", true)) {
            log_info(line);
        }
        config.reload();
        reconnectRedis();
        reloadRuntimeConfig();
    }

    @Override
    public HExecution createCommandExecutor() { return new agent.velocity.commands.VelocityConsoleSender(this); }

    @Override
    public void broadcastMessage(String msg) {
        server.getAllPlayers().forEach(player -> HostText.send(player, msg));
        if (redisManagerField != null) redisManagerField.broadcast(msg);
    }

    private void initializeRedis() {
        if (!redisEnabled()) {
            log_info("Redis 未启用，带服务器前缀的命令将无法发送到子服务器");
            return;
        }
        RedisManager manager = new RedisManager(this);
        redisManagerField = manager;
        manager.connect(redisHost(), redisPort(), redisPassword());
    }

    @Override
    public boolean reconnectRedis() {
        if (redisManagerField != null) redisManagerField.disconnect();
        redisManagerField = null;
        if (!redisEnabled()) return false;

        RedisManager manager = new RedisManager(this);
        redisManagerField = manager;
        manager.connect(redisHost(), redisPort(), redisPassword());
        return manager.isConnected();
    }

    @Override
    public Cancelable submit(Runnable task) {
        return new HuHoBotTask(server.getScheduler().buildTask(this, task).schedule());
    }

    @Override
    public Cancelable submitLater(long delay, Runnable task) {
        return new HuHoBotTask(server.getScheduler().buildTask(this, task)
            .delay(delay * 50, TimeUnit.MILLISECONDS).schedule());
    }

    @Override
    public Cancelable submitTimer(long delay, long period, Runnable task) {
        return new HuHoBotTask(server.getScheduler().buildTask(this, task)
            .delay(delay * 50, TimeUnit.MILLISECONDS)
            .repeat(period * 50, TimeUnit.MILLISECONDS).schedule());
    }

    @Override
    public List<String> getOnlineList() {
        List<String> out = new ArrayList<>();
        server.getAllPlayers().forEach(player -> out.add(player.getUsername()));
        return out;
    }

    @Override
    public boolean redisEnabled() { return config.redisEnabled(); }

    @Override
    public String redisHost() { return config.redisHost(); }

    @Override
    public int redisPort() { return config.redisPort(); }

    @Override
    public String redisPassword() { return config.redisPassword(); }

    @Override
    public String redisChannel() { return config.redisChannel(); }

    @Override
    public File getConfigFile() { return config.file; }

    @Override
    public Map<String, Object> getWebUiConfigValues() { return config.webUiValues(); }

    @Override
    public JSONObject remoteManagementOperation(String operation, JSONObject arguments) {
        if ("backup.changes".equals(operation)) {
            JSONObject out = new JSONObject();
            out.putAll(config.snapshotValues(arguments.getString("content")));
            return out;
        }
        return null;
    }

    @Override
    public boolean applyWebUiConfigChanges(JSONObject changes) {
        boolean applied = config.updateWebUiValues(changes);
        if (applied) reloadPluginConfig();
        return applied;
    }

    @Override
    public boolean applyManagedWebUiConfigChanges(JSONObject changes, String revision, Function0<Boolean> guard) {
        boolean applied = config.updateWebUiValues(changes, revision, guard);
        if (applied) reloadPluginConfig();
        return applied;
    }

    @Override
    public String getBotAppId() { return config.botAppId(); }

    @Override
    public String getBotSecret() { return config.botSecret(); }

    @Override
    public ChatFormat getChatFormat() { return config.chatFormat(); }

    @Override
    public PlayerEventFormat getPlayerEventFormat() { return config.playerEventFormat(); }

    @Override
    public Map<String, String> getMarkdownFiles() { return config.markdownFiles(); }

    @Override
    public Motd getMotd() { return config.motd(); }

    @Override
    public WhiteList getWhiteList() { return config.whiteList(); }

    @Override
    public List<String> getFilterRegexList() { return config.filterRegexList(); }

    @Override
    public AdminMode getAdminMode() { return config.adminMode(); }

    @Override
    public List<String> getAdminList() { return config.adminOpenIds(); }

    @Override
    public List<String> getGroupOpenIdList() { return config.groupOpenIds(); }

    @Override
    public boolean shouldSuppressQqBotConsoleOutput() { return config.suppressQqBotConsoleOutput(); }

    @Override
    public boolean getFullAmount() { return config.fullForwardingByDefault(); }

    @Override
    public Map<String, Boolean> getCommandList() { return config.commandSwitches(); }

    @Override
    public String getAuditBaseUrl() { return config.auditBaseUrl(); }

    @Override
    public String getAuditApiKey() { return config.auditApiKey(); }

    @Override
    public String getAuditModel() { return config.auditModel(); }

    @Override
    public List<CustomCommandDetail> getCustomCommands() { return config.customCommands(); }

    @Override
    public String getBotName() { return config.botName(); }

    @Override
    public String getServerName() { return config.serverName(); }

    @Override
    public String getPlatform() { return "Velocity"; }

    @Override
    public String getPluginVersion() {
        return pluginContainer.getDescription().getVersion().orElse("unknown");
    }

    @Override
    public void log_info(String msg) { logger.info(msg); }

    @Override
    public void log_warning(String msg) { logger.warn(msg); }

    @Override
    public void log_error(String msg) { logger.error(msg); }
}
