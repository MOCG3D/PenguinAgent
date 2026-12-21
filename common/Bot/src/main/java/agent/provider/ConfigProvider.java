package agent.provider;

import agent.tools.MiniMessageSupport;
import agent.tools.Utilities;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 平台配置接口（原 KT interface 语义 1:1，全部业务平台覆盖读取层）。 */
public interface ConfigProvider {
    Pattern AMP_COLOUR = Pattern.compile("&([\\da-fk-orA-FK-OR])");

    Map<String, String> DEFAULT_MARKDOWN_FILES = createDefaultMarkdownFiles();

    static Map<String, String> createDefaultMarkdownFiles() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("queryOnline", "online.md");
        out.put("motd", "motd.md");
        return out;
    }

    /** 是否屏蔽 QQ Bot SDK 直接写入 System.out 的调试输出。 */
    default boolean shouldSuppressQqBotConsoleOutput() { return true; }

    /** OpenAI 兼容审核服务；留空时只执行本地敏感词首检。 */
    default String getAuditBaseUrl() { return System.getenv("HUHOBOT_AUDIT_BASE_URL"); }

    default String getAuditApiKey() { return System.getenv("HUHOBOT_AUDIT_API_KEY"); }

    default String getAuditModel() { return System.getenv("HUHOBOT_AUDIT_MODEL"); }

    /** AI second review is opt-in; local built-ins remain active by default. */
    default boolean isModerationAiReviewEnabled() { return false; }

    /** Automatically attempt to recall an offending inbound QQ message. */
    default boolean isModerationAutoRecallEnabled() { return false; }

    /** Explicitly disables built-in words. This is intentionally off by default. */
    default boolean isModerationAllowNone() { return false; }

    /** 违禁词命中后是否发送拦截提示；false=只撤回不打扰群。 */
    default boolean isModerationNotifyUserEnabled() { return false; }

    /** AI 长期记忆开关。 */
    default boolean isAgentMemoryEnabled() { return true; }

    /** 「我的绑定」个人卡片图开关。 */
    default boolean isBindingCardEnabled() { return true; }

    /** 每日群报开关（默认关闭）。 */
    default boolean isDailyReportEnabled() { return false; }

    /** 每日群报发送时间（HH:mm）。 */
    default String getDailyReportTime() { return "08:00"; }

    /** 每个群最多保留的记忆条数。 */
    default int getAgentMemoryMaxItems() { return 200; }

    /** AI 接口自定义请求头。 */
    default Map<String, String> getAgentExtraHeaders() { return new LinkedHashMap<>(); }

    default List<String> getSensitiveWords() {
        List<File> directories = new ArrayList<>();
        File dataDirectory = getDataDirectory();
        if (dataDirectory != null) directories.add(new File(dataDirectory, "sensitive-words"));
        File configFile = getConfigFile();
        if (configFile != null && configFile.getParentFile() != null) {
            directories.add(new File(configFile.getParentFile(), "sensitive-words"));
        }
        List<String> out = new ArrayList<>();
        for (File dir : directories) {
            if (!dir.isDirectory()) continue;
            File[] files = dir.listFiles(file -> file.isFile() && file.getName().toLowerCase().endsWith(".txt"));
            if (files == null) continue;
            for (File file : files) {
                try {
                    for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                        String trimmed = line.trim();
                        if (trimmed.length() >= 2 && !trimmed.startsWith("#") && !trimmed.startsWith(";")
                            && !out.contains(trimmed)) {
                            out.add(trimmed);
                        }
                    }
                } catch (IOException ignored) { }
            }
        }
        return out;
    }

    ChatFormat getChatFormat();

    /** Bot 维度主动消息每分钟上限：认证 60（默认），未认证的机器人应在平台配置调为 30。 */
    default int getBotActivePerMinute() { return 60; }

    default PlayerEventFormat getPlayerEventFormat() {
        return new PlayerEventFormat(
            true, "[游戏] {name} 加入了服务器",
            true, "[游戏] {name} 离开了服务器");
    }

    Motd getMotd();

    default WhiteList getWhiteList() {
        return new WhiteList("whitelist add {name}", "whitelist remove {name}");
    }

    default File getConfigFile() { return null; }

    /** 运行状态、缓存和可恢复数据目录；配置文件本身仍位于 getConfigFile() 同级。 */
    default File getDataDirectory() {
        File configFile = getConfigFile();
        return configFile != null && configFile.getParentFile() != null
            ? new File(configFile.getParentFile(), "data") : null;
    }

    default List<String> getFilterRegexList() { return new ArrayList<>(); }

    default String filterText(String text) {
        return Utilities.filterTextByRegex(text, getFilterRegexList());
    }

    default String formatGroupMessage(String name, String message) {
        String filtered = filterText(message);
        // QQ 用户名和消息内容来自用户，先转义 MiniMessage 标签
        String safeName = MiniMessageSupport.escape(name);
        String safeMessage = MiniMessageSupport.escape(filtered);
        String result = getChatFormat().fromGroup
            .replace("{name}", safeName)
            .replace("{nick}", safeName)
            .replace("{message}", safeMessage)
            .replace("{msg}", safeMessage);
        // 模板支持 MiniMessage 与旧式 & 颜色码，统一转成 § 码。
        return convertAmpersandColors(MiniMessageSupport.toLegacy(result));
    }

    default String formatGameMessage(String name, String message) {
        String filtered = filterText(message);
        String result = getChatFormat().fromGame
            .replace("{name}", name)
            .replace("{message}", filtered)
            .replace("{msg}", filtered);
        // 这条消息发到 QQ，QQ 不支持 § 颜色码，所以这里不做颜色转换。
        return result;
    }

    default String formatPlayerJoinMessage(String name) {
        return formatPlayerEventMessage(getPlayerEventFormat().joinFormat, name);
    }

    default String formatPlayerQuitMessage(String name) {
        return formatPlayerEventMessage(getPlayerEventFormat().quitFormat, name);
    }

    /** 格式化死亡播报。 */
    default String formatPlayerDeathMessage(String name, String deathMessage, String killerName) {
        String message = deathMessage != null && !deathMessage.trim().isEmpty() ? filterText(deathMessage) : "";
        String killer = killerName != null && !killerName.trim().isEmpty() ? killerName : "未知";
        String result = getPlayerEventFormat().deathFormat
            .replace("{message}", message)
            .replace("{killer}", killer)
            .replace("{name}", name)
            .replace("{player}", name)
            .replace("{server}", getServerName())
            .replace("{platform}", getPlatform())
            .trim();
        return applyPlaceholders(name, result);
    }

    default String formatPlayerDeathMessage(String name, String deathMessage) {
        return formatPlayerDeathMessage(name, deathMessage, null);
    }

    default String formatPlayerEventMessage(String format, String name) {
        String result = format
            .replace("{name}", name)
            .replace("{player}", name)
            .replace("{server}", getServerName())
            .replace("{platform}", getPlatform());
        return applyPlaceholders(name, result);
    }

    /** 将 & 颜色符号转换为 Minecraft § 颜色代码，用于发进游戏的消息。 */
    default String convertAmpersandColors(String text) {
        Matcher m = AMP_COLOUR.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            m.appendReplacement(sb, "§" + m.group(1).toLowerCase());
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** Markdown 配置键到 Markdown 目录内文件名的映射。 */
    default Map<String, String> getMarkdownFiles() { return DEFAULT_MARKDOWN_FILES; }

    /** 读取插件配置目录下 Markdown 目录中的文件。 */
    default String getMarkdown(String key) {
        String fileName = getMarkdownFiles().containsKey(key)
            ? getMarkdownFiles().get(key) : DEFAULT_MARKDOWN_FILES.get(key);
        if (fileName == null || fileName.trim().isEmpty()) return null;
        File configDirectory = getDataDirectory();
        if (configDirectory == null) return null;
        try {
            File markdownDirectory = new File(configDirectory.getAbsoluteFile(), "Markdown").getCanonicalFile();
            File markdownFile = new File(markdownDirectory, fileName).getCanonicalFile();
            if (!markdownFile.toPath().startsWith(markdownDirectory.toPath()) || !markdownFile.isFile()) {
                return null;
            }
            return new String(Files.readAllBytes(markdownFile.toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    /** 解析第三方占位符；未安装对应插件时默认原样返回。 */
    default String applyPlaceholders(String playerName, String text) { return text; }

    /** 是否启用 PlaceholderAPI 占位符解析。 */
    default boolean isPlaceholderApiEnabled() { return true; }

    /** 自定义更新检查数据源（逗号分隔的 URL），留空使用内置数据源。 */
    default String getUpdateCheckUrls() { return ""; }

    /** 是否启用启动时与 /版本 的 GitHub Release 更新检查。 */
    default boolean isUpdateCheckEnabled() { return true; }

    default AdminMode getAdminMode() { return AdminMode.BOTH; }

    default List<String> getAdminList() { return new ArrayList<>(); }

    default List<String> getGroupOpenIdList() { return new ArrayList<>(); }

    default boolean getFullAmount() { return false; }

    default Map<String, Boolean> getCommandList() { return new LinkedHashMap<>(); }

    /** 按群解析的可用命令开关；默认等同全局。 */
    default Map<String, Boolean> getCommandList(String groupId) {
        Map<String, Boolean> effective = agent.state.GroupCommandConfigStore.effectiveCommandSwitches(
            groupId, getCommandList());
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (Map.Entry<String, Boolean> entry : effective.entrySet()) {
            out.put(entry.getKey(), isCommandAllowedForGroup(entry.getKey(), groupId, entry.getValue()));
        }
        return out;
    }

    /** 命令的群级策略（通配默认开关 / 黑名单 / 白名单）。 */
    default boolean isCommandAllowedForGroup(String command, String groupId, boolean enabled) { return enabled; }

    /** 获取命令面板开关列表。 */
    default Map<String, Boolean> getCommandMenuList() { return new LinkedHashMap<>(); }

    /** 按群解析的命令面板开关；默认等同全局。 */
    default Map<String, Boolean> getCommandMenuList(String groupId) {
        return agent.state.GroupCommandConfigStore.effectiveCommandMenuSwitches(groupId, getCommandMenuList());
    }

    /** 数值越小越先进入 QQ 面板；只影响面板，不影响命令执行。 */
    default Map<String, Integer> getCommandMenuPriorities() { return new LinkedHashMap<>(); }

    /** 按群解析的命令面板优先级；默认等同全局。 */
    default Map<String, Integer> getCommandMenuPriorities(String groupId) {
        return agent.state.GroupCommandConfigStore.effectiveCommandMenuPriorities(
            groupId, getCommandMenuPriorities());
    }

    /** 展示管理员命令不放宽实际执行权限。 */
    default boolean showAdminCommandsInMenu() { return true; }

    /** 按群解析的管理员命令面板可见性。 */
    default boolean showAdminCommandsInMenu(String groupId) {
        return agent.state.GroupCommandConfigStore.effectiveBoolean(
            groupId, "command-panel.show-admin-commands", showAdminCommandsInMenu());
    }

    String getBotName();

    default String getServerName() { return getBotName(); }

    String getPlatform();

    String getPluginVersion();

    default List<CustomCommandDetail> getCustomCommands() { return new ArrayList<>(); }

    /** 服务器 Minecraft 版本信息（供 AI Agent 生成匹配的命令语法）。 */
    default String getServerVersion() { return "未知"; }

    /** AI Agent 总开关；关闭时 /agent 命令不可用。 */
    default boolean getAgentEnabled() { return false; }

    default String getAgentBaseUrl() { return System.getenv("HUHOBOT_AGENT_BASE_URL"); }

    default String getAgentApiKey() { return System.getenv("HUHOBOT_AGENT_API_KEY"); }

    default String getAgentModel() { return System.getenv("HUHOBOT_AGENT_MODEL"); }

    default agent.ai.AgentCommandMode getAgentCommandMode() { return agent.ai.AgentCommandMode.MANUAL; }

    /** Agent 请求的 max_tokens 上限；0 表示不在请求体中出现。 */
    default int getAgentMaxTokens() { return 0; }

    /** Agent 请求的读超时（秒）。 */
    default int getAgentTimeoutSeconds() { return 120; }

    default int getAgentMaxSteps() { return 15; }

    default int getAgentMaxWaitSeconds() { return 300; }

    /** Agent 自定义系统提示词；留空 = 使用内置默认提示词。 */
    default String getAgentSystemPrompt() { return ""; }

    /** Agent 允许的工具名列表；空 = 全部可用。 */
    default List<String> getAgentTools() { return new ArrayList<>(); }

    // ── ai.yml：密钥池 / 降级模型 / 备用 API / 黑白名单 ──

    default List<String> getAgentApiKeys() { return new ArrayList<>(); }

    default List<String> getAgentFallbackModels() { return new ArrayList<>(); }

    default String getAgentBackupBaseUrl() { return null; }

    default List<String> getAgentBackupKeys() { return new ArrayList<>(); }

    default String getAgentBackupModel() { return null; }

    default List<String> getAgentWhitelist() { return new ArrayList<>(); }

    default List<String> getAgentBlacklist() { return new ArrayList<>(); }

    // ── 媒体管线（ai.yml media 节） ──

    default String getOcrBaseUrl() { return null; }
    default String getOcrApiKey() { return null; }
    default String getOcrModel() { return null; }
    default String getAsrBaseUrl() { return null; }
    default String getAsrApiKey() { return null; }
    default String getAsrModel() { return null; }
    default String getImageGenBaseUrl() { return null; }
    default String getImageGenApiKey() { return null; }
    default String getImageGenModel() { return null; }

    // ── 跨服务端桥（bridge） ──

    default int getBridgePort() { return 0; }
    default String getBridgeToken() { return ""; }
    default boolean getBridgeAllowCommands() { return false; }

    /** ai.yml params：原始字符串；null = 未配置。 */
    default String getAgentParam(String path) { return null; }

    default boolean getAgentMemoryGraphEnabled() { return false; }
    default String getAgentMemoryBank() { return "default"; }
    default int getAgentMemoryGraphInject() { return 0; }

    default List<String> getChatAiApiKeys() { return new ArrayList<>(); }
    default List<String> getChatAiFallbackModels() { return new ArrayList<>(); }
    default String getChatAiBackupBaseUrl() { return null; }
    default List<String> getChatAiBackupKeys() { return new ArrayList<>(); }
    default String getChatAiBackupModel() { return null; }
    default List<String> getChatAiWhitelist() { return new ArrayList<>(); }
    default List<String> getChatAiBlacklist() { return new ArrayList<>(); }

    default String getAgentSearchProvider() { return ""; }
    default String getAgentSearchApiUrl() { return ""; }
    default String getAgentSearchApiKey() { return ""; }

    // ------------------------------------------------------ 存储 / 语言 / 调试

    /** 存储后端：file（默认）| sqlite */
    default String getStorageType() { return "sqlite"; }

    /** 界面语言：zh_CN（默认）| en_US */
    default String getLanguage() { return "zh_CN"; }

    /** Platform command path, including any live conflict fallback. */
    default String getGameCommandPath(String command) { return "/" + command; }

    /** 调试模式：输出更详细的诊断日志。 */
    default boolean isDebugEnabled() { return false; }

    // ------------------------------------------------------ 群员聊天 AI

    default boolean getChatAiEnabled() { return false; }
    default String getChatAiBaseUrl() { return null; }
    default String getChatAiApiKey() { return null; }
    default String getChatAiModel() { return null; }
    /** 触发前缀（可选）；默认 "ai"。空 = 任何 @机器人 的非命令消息都会触发聊天 AI。 */
    default String getChatAiTrigger() { return "ai"; }
    default boolean getChatAiThink() { return false; }
    default String getChatAiThinkLevel() { return ""; }
    default String getChatAiThinkParam() { return "reasoning_effort"; }
    default String getChatAiSystemPrompt() { return ""; }
    default List<String> getChatAiTools() { return new ArrayList<>(); }
    /** 同群共享上下文保留条数。 */
    default int getChatAiMaxContext() { return 30; }

    // ------------------------------------------------------ TTS 语音合成

    default boolean isTtsEnabled() { return false; }
    default String getTtsBaseUrl() { return "https://api.xiaomimimo.com/v1"; }
    default String getTtsApiKey() { return ""; }
    /** WebUI 对外的公网地址；QQ 服务器经此拉取音频。 */
    default String getTtsPublicBaseUrl() { return ""; }
    /** 音频格式：wav / mp3 / pcm16。 */
    default String getTtsFormat() { return "wav"; }
    default String getTtsPresetModel() { return "mimo-v2.5-tts"; }
    default String getTtsNaturalModel() { return ""; }
    default String getTtsCloneModel() { return ""; }
    default String getTtsPresetDefaultVoice() { return "mimo_default"; }
    default String getTtsNaturalDefaultVoice() { return "温柔亲切的中文女声"; }
    default String getTtsCloneVoicesDir() { return "tts-voices"; }
    default String getTtsCloneDefaultVoice() { return ""; }
    default int getTtsMaxPerTurn() { return 2; }
    /** 语音上传方式：url=需要 public-base-url；qq-upload=尝试通过 QQ 上传。 */
    default String getTtsUploadMode() { return "url"; }

    /** 发送策略：auto=被动优先(默认)，active=总是主动发送。 */
    default String getSendPolicy() { return "auto"; }

    /** 50 only for explicitly confirmed developer-admin groups, never inferred from bot role. */
    default int getGroupPassiveReplyLimit(String groupOpenId) { return 5; }

    /**
     * 单聊被动回复次数上限（官方 api-v2 概述页：单聊 60 分钟内每条消息最多回复 4 次；
     * 群聊是 5 次、机器人管理员身份时 50 次——不要与群聊共用此值）。
     */
    default int getC2cPassiveReplyLimit() { return 4; }

    // ------------------------------------------------------ 退群解绑与黑名单

    default boolean isMemberCheckEnabled() { return false; }
    default int getMemberCheckIntervalMinutes() { return 30; }
    default boolean isMemberCheckNotifyGroup() { return true; }
    default List<String> getBlacklistOpenIds() { return new ArrayList<>(); }
    default boolean isBlacklistBlockMessages() { return true; }

    // ------------------------------------------------------ 命令映射与切换

    /** 映射：原名 → 新名，原名与新名都可用。 */
    default Map<String, String> getCommandAliasMap() { return new LinkedHashMap<>(); }

    /** 切换：原名 → 新名，只有新名可用。 */
    default Map<String, String> getCommandAliasRename() { return new LinkedHashMap<>(); }

    default int getChatAiCompressTarget() { return 4000; }
    default int getChatAiCompressKeep() { return 20; }
    default String getChatAiSearchProvider() { return ""; }
    default String getChatAiSearchApiUrl() { return ""; }
    default String getChatAiSearchApiKey() { return ""; }

    // ------------------------------------------------------ 全局搜索

    /** none | bing（原生必应抓取，无需密钥）| custom */
    default String getSearchProvider() { return "none"; }
    default String getSearchApiUrl() { return ""; }
    default String getSearchApiKey() { return ""; }
    default int getSearchResultCount() { return 5; }
    default boolean getSearchFetchPages() { return false; }
    default String getSearchJsCode() { return ""; }

    // ------------------------------------------------------ 网络代理

    default boolean getProxyEnabled() { return false; }
    default String getProxyType() { return "http"; }
    default String getProxyHost() { return ""; }
    default int getProxyPort() { return 8080; }

    // ------------------------------------------------------ 入群自动审批

    default boolean isJoinApproveEnabled() { return false; }
    default int getJoinApproveIntervalSeconds() { return 30; }
    default List<com.alibaba.fastjson.JSONObject> getJoinApproveStrategies() { return new ArrayList<>(); }

    /** 平台服务器诊断文本（TPS/MSPT/内存/运行时长）；未实现返回 null。 */
    default String getServerDiagnostics() { return null; }

    /** 玩家统计文本；玩家不在线返回 null。 */
    default String getPlayerStatsText(String playerName) { return null; }

    /** 协议/版本支持摘要；未实现或检测失败返回 null。 */
    default String getProtocolSummary() { return null; }

    /** 获取类工具结果只交给 AI，不在群里发卡片（默认开启）。 */
    default boolean isAgentFetchResultHidden() { return true; }

    // ------------------------------------------------------ Agent 深度思考

    default boolean getAgentThink() { return false; }
    default String getAgentThinkVisibility() { return "log"; }
    default String getAgentThinkLevel() { return ""; }
    default String getAgentThinkParam() { return "reasoning_effort"; }
    /** AI 接口协议路径：chat（默认）/ responses / claude / gemini。 */
    default String getAgentWireApi() { return "chat"; }
    default boolean getAgentThinkGuide() { return false; }
    default String getAgentThinkGuidePrompt() { return ""; }

    // ------------------------------------------------------ Agent 上下文压缩

    default int getAgentCompressTarget() { return 4000; }
    default int getAgentCompressKeep() { return 20; }
    default String getAgentCompressPrompt() { return ""; }
    default int getAgentTruncateDrop() { return 10; }

    // ------------------------------------------------------ Agent 配置写入

    default boolean setAgentThink(boolean enabled) { return false; }
    default boolean setAgentThinkVisibility(String visibility) { return false; }
    default boolean setAgentThinkLevel(String level) { return false; }
    default boolean setAgentThinkGuide(boolean enabled) { return false; }
    default boolean setAgentCompressTarget(int target) { return false; }
    default boolean setAgentCompressKeep(int keep) { return false; }

    /** Agent Pro 模式开关：启用后 AI 可实时编写/热加载/热卸载扩展（需平台提供扩展桥）。 */
    default boolean isAgentProEnabled() { return false; }

    /** 绑定时是否需要游戏内 /qqbind 验证；关闭时直接绑定。 */
    default boolean getBindingRequireGameVerification() { return true; }

    /** 一个 QQ 号最多可绑定的游戏账号数。 */
    default int getMaxBindings() { return 1; }

    /** 账号被锁定后立即断开该角色的在线会话。 */
    default boolean kickLockedPlayer(String playerName) { return false; }

    /** Send a private moderation warning to one online Minecraft player; never broadcasts it. */
    default boolean sendPlayerWarning(String playerName, String message) { return false; }

    /** 是否开启强制绑定。 */
    default boolean isForceBindEnabled() { return false; }

    /** 强制绑定提示里展示的 QQ 群号列表；留空则不提示具体群号。 */
    default List<String> getForceBindGroups() { return new ArrayList<>(); }

    /** 免验证名单：这些玩家无需 QQ 绑定即可进入服务器。 */
    default List<String> getVerifyExemptPlayers() { return new ArrayList<>(); }

    /** 该玩家是否在免验证名单中（大小写不敏感）。 */
    default boolean isVerifyExempt(String playerName) {
        for (String player : getVerifyExemptPlayers()) {
            if (player.equalsIgnoreCase(playerName)) return true;
        }
        return false;
    }

    default boolean addVerifyExemptPlayer(String playerName) { return false; }

    default boolean removeVerifyExemptPlayer(String playerName) { return false; }

    /** 强制绑定场景下，玩家解除绑定后立即断开其在线连接。 */
    default boolean kickUnboundPlayer(String playerName) { return false; }

    /** /执行 命令黑名单。 */
    default List<String> getCommandBlacklist() { return new ArrayList<>(); }

    /** 把命令名解析成服务器认的规范名；平台层拿不到命令表时返回 null。 */
    default String resolveCommandName(String command) { return null; }

    default List<String> getServerPluginList() { return new ArrayList<>(); }

    default String getServerCommandHelp(String plugin, String command) { return "当前平台不支持查询命令信息"; }

    default String getServerLogs(Integer lines, String keyword) { return "当前平台不支持读取服务端日志"; }
}
