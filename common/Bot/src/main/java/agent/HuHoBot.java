package agent;

import agent.ai.AgentCommandMode;
import agent.ai.AgentConfig;
import agent.ai.AgentContextConfig;
import agent.ai.AgentThinkVisibility;
import agent.addon.InstalledAddonStore;
import agent.events.commands.CustomCommandRegistry;
import agent.events.commands.SensitiveFilter;
import agent.provider.BotShared;
import agent.provider.CommandProvider;
import agent.provider.ConfigProvider;
import agent.provider.HExecution;
import agent.provider.LogSafety;
import agent.provider.LoggerProvider;
import agent.provider.MessageProvider;
import agent.provider.SchedulerProvider;
import agent.state.CommandRepositories;
import agent.update.UpdateChecker;
import agent.web.QrAuthState;
import agent.web.WebUiServer;
import java.io.File;
import com.alibaba.fastjson.JSONObject;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import io.github.kloping.qqbot.entities.ex.Keyboard;
import io.github.kloping.qqbot.utils.LoggerImpl;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import kotlin.jvm.functions.Function0;

/**
 * 所有服务器端实现共享的 HuHoBot 基类接口（Java 手写版）。
 *
 * 平台端只需实现日志、配置、调度、广播和 createCommandExecutor 等原语；
 * 配置状态、自定义命令解析及敏感词审核由这里统一提供。
 */
public interface HuHoBot extends LoggerProvider, ConfigProvider, CommandProvider, SchedulerProvider, MessageProvider {

    Map<String, String> DEFAULT_MARKDOWN_TEMPLATES = createDefaultMarkdownTemplates();

    static Map<String, String> createDefaultMarkdownTemplates() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("online.md", "Markdown/online.md");
        out.put("motd.md", "Markdown/motd.md");
        return out;
    }

    /** QQ 开放平台 AppID；留空时公共运行时不会启动 QQ 客户端。 */
    String getBotAppId();

    /** QQ 开放平台 Secret；留空时公共运行时不会启动 QQ 客户端。 */
    String getBotSecret();

    /** 创建当前服务端平台的原生命令执行器。 */
    HExecution createCommandExecutor();

    /** 重读当前适配器配置，并刷新公共运行时配置。 */
    void reloadPluginConfig();

    /** 查询指定群内 OpenID 已认证的 QQ 号；未认证时返回 null。 */
    default String getAuthenticatedQq(String groupOpenId, String openId) { return null; }

    /** 群 OpenID 不在配置中时自动收录；返回是否新增成功。 */
    /** 聊天AI 群管理工具开关（chat-ai.group-management.enabled）。 */
    default boolean getChatAiGroupManagementEnabled() { return false; }
    default boolean getChatAiAutoAuditEnabled() { return false; }
    default boolean getChatAiAutoDigestEnabled() { return false; }

    default boolean addGroupOpenId(String groupOpenId) { return false; }

    /** 把下载到的附属插件写入服务端插件目录（只写文件不做热加载）。 */
    default boolean installAddon(String fileName, byte[] bytes) { return false; }

    /** 删除已下载的附属插件文件。 */
    default boolean removeAddon(String fileName) { return false; }

    /** 向配置中的所有 QQ 群发送普通文本。 */
    @Override
    default void sendText(String text) {
        QClient.sendTextToGroups(text, "发送文本");
    }

    /** 向配置中的所有 QQ 群发送自定义 Markdown。 */
    @Override
    default void sendMarkdown(String markdownContent, Keyboard keyboard) {
        QClient.sendMarkdown(markdownContent, keyboard);
    }

    /** 向指定 QQ 群发送自定义 Markdown。 */
    @Override
    default String sendMarkdownToGroup(String groupOpenId, String markdownContent, Keyboard keyboard) {
        return QClient.sendMarkdownToGroup(groupOpenId, markdownContent, keyboard);
    }

    /** 回复触发消息所在的 QQ 群，发送普通文本。 */
    @Override
    default boolean replyText(GroupMessageEvent event, String text) {
        return QClient.replyText(event, text);
    }

    /** 回复触发消息所在的 QQ 群，发送自定义 Markdown。 */
    @Override
    default boolean replyMarkdown(GroupMessageEvent event, String markdownContent, Keyboard keyboard) {
        return QClient.replyMarkdown(event, markdownContent, keyboard);
    }

    /** 回复带按钮的帮助消息：不自动撤回，保证按钮长期可点。 */
    default boolean replyMarkdownPersistent(GroupMessageEvent event, String markdownContent, Keyboard keyboard) {
        return QClient.replyMarkdownPersistent(event, markdownContent, keyboard);
    }

    /** 回复触发消息所在的 QQ 群，同时发送文本和网络图片。 */
    @Override
    default boolean replyWithImg(GroupMessageEvent event, String text, String imgUrl) {
        return QClient.replyWithImg(event, text, imgUrl);
    }

    /**
     * QQ SDK 的按日日志文件格式。默认放到当前客户端配置目录的 logs 下。
     */
    default String getQqBotLogFilePattern() {
        File directory = getDataDirectory();
        if (directory == null) return null;
        return new File(directory, "logs/Bot-%s.log").getPath();
    }

    /** 平台启动时调用：注册平台实例、初始化公共状态并异步启动 QQ 客户端。 */
    default void initializeRuntime() {
        BotShared.setInstance(this);
        final HuHoBot logger = this;
        LoggerImpl.setLogSink(new LoggerImpl.LogSink() {
            @Override
            public void log(String message, int level) {
                // SDK 的连接日志会带机器人昵称/AppID，公开日志中一律不落。
                if (message.contains("connected!") || message.contains("Bot(")) return;
                if (level == LoggerImpl.LogSink.ERROR_LEVEL) {
                    logger.log_error("QQ SDK: " + LogSafety.clean(message));
                } else if (level == LoggerImpl.LogSink.DEBUG_LEVEL) {
                    logger.log_debug("QQ SDK: " + LogSafety.clean(message));
                }
                // Normal SDK traffic stays in data/logs/Bot-*.log only.
            }
        });
        agent.state.DataLayout.migrate(getConfigFile() != null ? getConfigFile().getParentFile() : null,
            this::log_info);
        agent.messages.Messages.initialize(getLanguage());
        CommandRepositories.initialize(getDataDirectory(),
            message -> { log_info(message); return kotlin.Unit.INSTANCE; });
        InstalledAddonStore.load();
        reloadRuntimeConfig();
        // WebUI 先启动：未配置机器人凭据时也要能打开管理页面完成扫码授权。
        WebUiServer.start();
        agent.remote.RemoteManagement.start(this);
        launchQqClient();
        // OTA 检查失败不应阻止插件启动
        try {
            UpdateChecker.checkOnStartup(this);
        } catch (Throwable t) {
            log_warning("OTA 检查跳过: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
        }
    }

    /** 平台停止时调用，释放 SDK 日志桥接和公共运行时资源。 */
    default void shutdownRuntime() {
        try {
            UpdateChecker.shutdown();
            agent.ai.AgentManager.cancelAllSessions();
            cancelQrAuth();
            QClient.shutdown();
        } finally {
            agent.remote.RemoteManagement.stop();
            WebUiServer.stop();
            LoggerImpl.clearLogSink();
        }
    }

    /** 配置重载后调用，使公共自定义命令表立即更新。 */
    default void reloadRuntimeConfig() {
        initializeMarkdownTemplates();
        CustomCommandRegistry.replace(getCustomCommands());
        QClient.syncGroupPanels();
    }

    /** 创建 Markdown 目录，并补充不存在的内置模板；不会覆盖用户已经编辑的文件。 */
    default void initializeMarkdownTemplates() {
        File dataDirectory = getDataDirectory();
        File configDirectory = dataDirectory != null ? dataDirectory.getAbsoluteFile() : null;
        if (configDirectory == null) {
            log_warning("无法确定插件配置目录，未初始化 Markdown 模板");
            return;
        }

        File markdownDirectory = new File(configDirectory, "Markdown");
        if (!markdownDirectory.isDirectory() && !markdownDirectory.mkdirs()) {
            log_warning("无法创建 Markdown 目录: " + markdownDirectory.getPath());
            return;
        }

        for (Map.Entry<String, String> entry : DEFAULT_MARKDOWN_TEMPLATES.entrySet()) {
            String fileName = entry.getKey();
            String resourcePath = entry.getValue();
            File target = new File(markdownDirectory, fileName);
            if (target.exists()) continue;

            java.io.InputStream resource = HuHoBot.class.getClassLoader().getResourceAsStream(resourcePath);
            if (resource == null) {
                log_warning("找不到内置 Markdown 模板资源: " + resourcePath);
                continue;
            }

            try {
                try (java.io.InputStream input = resource) {
                    Files.copy(input, target.toPath());
                }
                log_info("已初始化 Markdown 模板: " + target.getPath());
            } catch (FileAlreadyExistsException ignored) {
                // 另一个初始化流程已经创建了文件，保留现有内容。
            } catch (Exception error) {
                log_warning("初始化 Markdown 模板 " + target.getPath() + " 失败: " + error.getMessage());
            }
        }
    }

    /** 把 ai.yml params 的字符串配置转成数值请求参数；全空返回 null。 */
    static JSONObject buildRequestParams(String... values) {
        JSONObject obj = new JSONObject();
        List<String> keys = Arrays.asList("temperature", "top_p", "frequency_penalty", "presence_penalty");
        for (int index = 0; index < values.length && index < keys.size(); index++) {
            String value = values[index];
            if (value == null || value.trim().isEmpty()) continue;
            try {
                obj.put(keys.get(index), Double.parseDouble(value.trim()));
            } catch (NumberFormatException ignored) { }
        }
        return obj.isEmpty() ? null : obj;
    }

    /** 启动跨服务端桥（bridge.port>0 且 token 非空时）。 */
    default void startBridgeServer() {
        int p = getBridgePort();
        if (p > 0) {
            boolean allow = getBridgeAllowCommands();
            agent.bridge.BridgeServer.CommandRunner runner = allow ? command -> {
                try {
                    return dispatchCommand(command).toCompletableFuture().get().getRawString();
                } catch (Throwable t) {
                    return "执行异常: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                }
            } : null;
            agent.bridge.BridgeServer.start(p, getBridgeToken(), runner, allow);
        }
    }

    default void stopBridgeServer() {
        agent.bridge.BridgeServer.stop();
    }

    /** 群连续投递失败后自动移出 bot.groups；平台实现负责落盘与热重载。 */
    default boolean removeGroupOpenId(String openId) { return false; }

    @Override
    default CompletableFuture<HExecution> dispatchCommand(String command) {
        String cleaned = command.startsWith("/") ? command.substring(1) : command;
        return createCommandExecutor().execute(cleaned);
    }

    /** 组装 AI Agent 配置；未启用或缺少接口地址/密钥时返回 null。 */
    default AgentConfig getAgentConfig() {
        String baseUrl = getAgentBaseUrl();
        String apiKey = getAgentApiKey();
        if (baseUrl == null || baseUrl.trim().isEmpty() || apiKey == null || apiKey.trim().isEmpty()) return null;
        String model = getAgentModel();
        AgentThinkVisibility visibility = AgentThinkVisibility.from(getAgentThinkVisibility());
        return new AgentConfig(
            getAgentEnabled(),
            baseUrl,
            apiKey,
            model != null && !model.trim().isEmpty() ? model : "gpt-4o-mini",
            getAgentCommandMode(),
            getAgentThink(),
            getAgentThinkLevel(),
            getAgentThinkParam(),
            visibility != null ? visibility : AgentThinkVisibility.LOG,
            getAgentThinkGuide(),
            getAgentThinkGuidePrompt(),
            new AgentContextConfig(
                getAgentCompressTarget(),
                getAgentCompressKeep(),
                getAgentCompressPrompt(),
                getAgentTruncateDrop()),
            getAgentMaxTokens() > 0 ? getAgentMaxTokens() : null,
            Math.min(Math.max(getAgentTimeoutSeconds(), 30), 600),
            Math.min(Math.max(getAgentMaxSteps(), 1), 100),
            Math.min(Math.max(getAgentMaxWaitSeconds(), 1), 86_400),
            getAgentSystemPrompt(),
            getAgentTools(),
            getAgentSearchProvider(),
            getAgentSearchApiUrl(),
            getAgentSearchApiKey(),
            getSearchFetchPages(),
            getSearchJsCode(),
            getAgentExtraHeaders(),
            getAgentApiKeys(),
            getAgentFallbackModels(),
            getAgentBackupBaseUrl(),
            getAgentBackupKeys(),
            getAgentBackupModel(),
            HuHoBot.buildRequestParams(
                getAgentParam("agent.params.temperature"), getAgentParam("agent.params.top-p"),
                getAgentParam("agent.params.frequency-penalty"), getAgentParam("agent.params.presence-penalty")),
            getAgentWireApi(),
            getAgentMemoryGraphEnabled(),
            getAgentMemoryBank(),
            getAgentMemoryGraphInject());
    }

    // ---------------------------------------------------------------- WebUI 配置桥接

    /** WebUI 读取当前配置（嵌套 Map，键与 config.yml 的层级一致）。 */
    default Map<String, Object> getWebUiConfigValues() { return new LinkedHashMap<>(); }

    /** Optional read-only, platform-specific management data. */
    default JSONObject remoteManagementOperation(String operation, JSONObject arguments) { return null; }

    /** WebUI 读取指定群的可覆盖配置。未实现时返回空 Map。 */
    default Map<String, Object> getWebUiGroupConfigValues(String groupId) { return new LinkedHashMap<>(); }

    /** WebUI 保存配置：应用扁平 dotted-path 变更并持久化 + 重载。 */
    default boolean applyWebUiConfigChanges(JSONObject changes) { return false; }

    /** Revision and local authorisation are checked again at the actual commit boundary. */
    default boolean applyManagedWebUiConfigChanges(JSONObject changes, String revision, Function0<Boolean> guard) {
        return agent.remote.RemoteOperations.revision(this).equals(revision)
            && Boolean.TRUE.equals(guard.invoke())
            && applyWebUiConfigChanges(changes);
    }

    /** WebUI 保存指定群的覆盖配置。未实现时返回 false。 */
    default boolean applyWebUiGroupConfigChanges(String groupId, JSONObject changes) { return false; }

    /** 删除指定群的覆盖配置，恢复使用全局设置。 */
    default boolean resetWebUiGroupConfig(String groupId) { return false; }

    // ---------------------------------------------------------------- WebUI 扫码授权

    /** WebUI 扫码授权：读取当前授权任务状态快照。 */
    default QrAuthState getQrAuthState() { return QrAuthState.UNSUPPORTED; }

    /** WebUI 扫码授权：开启一次授权任务。 */
    default boolean startQrAuth() { return false; }

    /** WebUI 扫码授权：取消进行中的授权任务。 */
    default boolean cancelQrAuth() { return false; }

    /** 异步启动 QQ 客户端，避免阻塞各服务端平台的主线程。 */
    default void launchQqClient() {
        String appId = getBotAppId();
        String secret = getBotSecret();
        if (appId.trim().isEmpty() || secret.trim().isEmpty()) {
            log_warning("未配置 bot.app-id 或 bot.secret，QQ 机器人未启动");
            return;
        }
        submitAsync(() -> {
            try {
                QClient.launchClient(appId, secret, getQqBotLogFilePattern());
            } catch (Exception error) {
                log_error("QQ 机器人启动失败: " + error.getMessage());
            }
        });
    }

    /** Agent Pro 扩展桥：平台实现脚本扩展系统时返回实例；未实现返回 null（Agent Pro 工具对 AI 隐藏）。 */
    default agent.ai.ExtensionBridge getExtensionBridge() { return null; }

    /** QQ 模拟网关（tests/qq-mock）：true 时连接本地 mock（sandbox HTTP + ws://127.0.0.1:9001），测试专用。 */
    default boolean isQqMockGateway() { return false; }

    /** Agent Pro 模式开关（透传 ConfigProvider，便于 AgentProTools 统一访问）。 */
    @Override
    default boolean isAgentProEnabled() {
        return agent.provider.ConfigProvider.super.isAgentProEnabled();
    }

    /**
     * 统一命令入口。普通服务器命令直接交给平台；huhobot run/adminrun 会先解析
     * custom-commands，完成权限和占位符替换后再交给平台执行。
     */
    default CompletableFuture<HExecution> sendCommand(String command) {
        agent.datapack.ResolvedCommand resolved = CustomCommandRegistry.resolve(command);
        if (resolved.getError() != null) {
            return CompletableFuture.completedFuture(new TextExecution(resolved.getError(), this));
        }
        return dispatchCommand(applyPlaceholders(null, resolved.getCommand()));
    }

    /** 统一执行正则过滤、本地敏感词首检和可选 AI 二审。 */
    default SensitiveFilter.SensitiveAuditResult audit(String text) {
        return SensitiveFilter.inspect(
            filterText(text),
            getSensitiveWords(),
            isModerationAllowNone(),
            getAuditBaseUrl(),
            getAuditApiKey(),
            getAuditModel(),
            isModerationAiReviewEnabled());
    }

    default String auditText(String text) { return audit(text).getSanitized(); }

    /** WebUI 服务端口；默认 5678。 */
    default int getWebUiPort() { return 5678; }

    /** WebUI 绑定地址；默认 127.0.0.1，需要局域网访问时显式改为 0.0.0.0。 */
    default String getWebUiBindAddress() { return "127.0.0.1"; }

    @Override
    default boolean getSearchFetchPages() { return false; }

    @Override
    default String getSearchJsCode() { return ""; }

    List<String> getOnlineList();

    /** 获取指定在线玩家的背包内容（文本格式）；玩家离线返回 null。 */
    default String getPlayerInventory(String playerName) { return null; }

    /** 「我的绑定」个人卡片图；未启用或无绑定返回 null。 */
    default byte[] getBindingCardImage(String qqUserId) { return null; }

    /** 「玩家信息」大卡片图；平台未实现或无记录返回 null。 */
    default byte[] getPlayerInfoCardImage(String playerName) { return null; }

    /** 获取指定在线玩家的背包 PNG 图片字节数组。 */
    default byte[] getPlayerInventoryImage(String playerName) { return null; }

    /** 获取指定在线玩家的末影箱 PNG 图片字节数组。 */
    default byte[] getPlayerEnderChestImage(String playerName) { return null; }

    /** Render one original inventory slot (0-40) or ender slot (0-26). */
    default byte[] getPlayerInventoryItemImage(String playerName, int slot, boolean enderChest, int innerSlot) {
        return null;
    }

    default byte[] getPlayerInventoryItemImage(String playerName, int slot) {
        return getPlayerInventoryItemImage(playerName, slot, false, -1);
    }

    default String getPlayerInventoryItemInfo(String playerName, int slot, boolean enderChest, int innerSlot) {
        return null;
    }

    default String getPlayerInventoryItemInfo(String playerName, int slot) {
        return getPlayerInventoryItemInfo(playerName, slot, false, -1);
    }
}
