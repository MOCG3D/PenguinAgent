package agent.config;

import agent.ai.AgentCommandMode;
import agent.provider.AdminMode;
import agent.provider.ChatFormat;
import agent.provider.CustomCommandDetail;
import agent.provider.Motd;
import agent.provider.PlayerEventFormat;
import agent.provider.WhiteList;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 平台无关的强类型配置读取器（从 Spigot ConfigManager 下沉；Java 手写版）。
 *
 * 各平台适配器继承本类并实现基础读取层（raw 系与 ai 系方法），即可获得与 Spigot 版
 * 完全一致的配置语义（含 ai.yml 优先回退），WebUI schema 全字段生效。
 */
public abstract class AgentConfigReader {

    /* ── 平台注入的基础读取层（raw 系列 = config.yml；ai 系列 = ai.yml 优先回退） ── */

    protected abstract String rawStr(String path, String def);

    protected abstract boolean rawBool(String path, boolean def);

    protected abstract int rawInt(String path, int def);

    protected abstract long rawLong(String path, long def);

    protected abstract double rawDouble(String path, double def);

    protected abstract List<String> rawStrList(String path);

    protected abstract List<Map<?, ?>> rawMapList(String path);

    protected abstract Object rawAny(String path);

    protected abstract List<Object> rawAnyList(String path);

    protected abstract boolean rawHas(String path, boolean ignoreCase);

    protected abstract boolean rawIsList(String path);

    protected abstract List<String> rawSectionKeys(String path);

    protected abstract Map<String, Object> rawSectionValues(String path);

    protected abstract String aiStr(String path, String def);

    protected abstract boolean aiBool(String path, boolean def);

    protected abstract int aiInt(String path, int def);

    protected abstract List<String> aiStrList(String path);

    protected abstract List<String> aiSectionKeys(String path);

    protected abstract Map<String, Object> aiSectionValues(String path);

    protected abstract boolean aiHas(String path);

    protected abstract void cfgWarn(String msg);

    protected abstract void cfgInfo(String msg);

    protected abstract int fallbackServerPort();

    /** 插件数据目录（KT 子类以 override val dataDir 覆盖，生成 getDataDir() 与本签名匹配）。 */
    protected abstract File getDataDir();

    /** 配置变化后需要重新激活的键集合（KT override val changedOnActivation → getChangedOnActivation()）。 */
    protected abstract Set<String> getChangedOnActivation();

    /* ── 原平台实现下沉：基于抽象层的通用实现 ── */

    /** 面板容量有限，这些低频运维指令不放进按钮菜单。 */
    private static final Set<String> COMMANDS_HIDDEN_FROM_MENU = new HashSet<>(Arrays.asList(
        "blockMotd", "unblockMotd", "压缩", "压缩token", "压缩保留", "删除信息", "锁定", "解除锁定"));

    public Map<String, Boolean> commandSwitches() {
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (String commandName : rawSectionKeys("commands")) {
            out.put(commandName, rawBool("commands." + commandName + ".enable",
                rawBool("commands." + commandName, true)));
        }
        return out;
    }

    public Map<String, Boolean> commandMenuSwitches() {
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (String commandName : rawSectionKeys("commands")) {
            String path = "commands." + commandName;
            if (rawBool(path + ".menu-hidden", COMMANDS_HIDDEN_FROM_MENU.contains(commandName))) continue;
            out.put(commandName, rawBool(path + ".pushMenu", true));
        }
        return out;
    }

    public Map<String, Integer> commandMenuPriorities() {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (String commandName : rawSectionKeys("commands")) {
            int prio = rawInt("commands." + commandName + ".menu-priority", 0);
            if (prio != 0) out.put(commandName, prio);
        }
        return out;
    }

    public Map<String, String> markdownFiles() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : rawSectionValues("markdown").entrySet()) {
            if (entry.getValue() != null) out.put(entry.getKey(), entry.getValue().toString());
        }
        return out;
    }

    public Map<String, String> readStringMap(String path) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : rawSectionValues(path).entrySet()) {
            if (entry.getValue() != null) out.put(entry.getKey(), entry.getValue().toString());
        }
        return out;
    }

    protected String aiGetString(String path) { return aiGetString(path, ""); }

    protected String aiGetString(String path, String def) {
        return aiHas(path) ? aiStr(path, def) : rawStr(path, def);
    }

    protected boolean aiGetBoolean(String path) { return aiGetBoolean(path, false); }

    protected boolean aiGetBoolean(String path, boolean def) {
        return aiHas(path) ? aiBool(path, def) : rawBool(path, def);
    }

    protected int aiGetInt(String path) { return aiGetInt(path, 0); }

    protected int aiGetInt(String path, int def) {
        return aiHas(path) ? aiInt(path, def) : rawInt(path, def);
    }

    protected List<String> aiGetStringList(String path) {
        return aiHas(path) ? aiStrList(path) : rawStrList(path);
    }

    protected List<Map<?, ?>> aiGetMapList(String path) {
        return rawMapList(path);
    }

    private List<String> aiList(String path) {
        List<String> out = new ArrayList<>();
        for (String item : aiStrList(path)) {
            String trimmed = item == null ? "" : item.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    private String aiString(String path) {
        String value = aiStr(path, "");
        return value != null ? value.trim() : "";
    }

    public List<String> aiAgentKeys() { return aiList("agent.keys"); }

    public List<String> aiAgentFallbackModels() { return aiList("agent.fallback-models"); }

    public String aiAgentBackupBaseUrl() {
        String value = aiString("agent.backup-api.base-url");
        return value.isEmpty() ? null : value;
    }

    public List<String> aiAgentBackupKeys() { return aiList("agent.backup-api.keys"); }

    public String aiAgentBackupModel() {
        String value = aiString("agent.backup-api.model");
        return value.isEmpty() ? null : value;
    }

    public List<String> aiAgentWhitelist() { return aiList("agent.whitelist"); }

    public List<String> aiAgentBlacklist() { return aiList("agent.blacklist"); }

    public boolean aiAgentMemoryGraphEnabled() { return aiBool("agent.memory-graph.enabled", false); }

    public String aiAgentMemoryBank() {
        String value = aiString("agent.memory-graph.bank");
        return value.isEmpty() ? "default" : value;
    }

    public int aiAgentMemoryGraphInject() { return aiInt("agent.memory-graph.inject", 0); }

    // ── 跨服务端桥（bridge）──

    public int bridgePort() { return rawInt("bridge.port", 0); }

    public String bridgeToken() {
        String value = rawStr("bridge.token", "");
        return value != null ? value.trim() : "";
    }

    public boolean bridgeAllowCommands() { return rawBool("bridge.allow-commands", false); }

    /** ai.yml params 原始字符串；null = 未配置。 */
    public String aiParam(String path) {
        String value = aiGetString(path);
        if (value == null || value.trim().isEmpty() || "null".equals(value)) return null;
        return value;
    }

    // ── ai.yml media 节：OCR / ASR / 图像生成 ──

    public String aiOcrBaseUrl() { String v = aiString("media.ocr.base-url"); return v.isEmpty() ? null : v; }

    public String aiOcrApiKey() { String v = aiString("media.ocr.api-key"); return v.isEmpty() ? null : v; }

    public String aiOcrModel() { String v = aiString("media.ocr.model"); return v.isEmpty() ? null : v; }

    public String aiAsrBaseUrl() { String v = aiString("media.asr.base-url"); return v.isEmpty() ? null : v; }

    public String aiAsrApiKey() { String v = aiString("media.asr.api-key"); return v.isEmpty() ? null : v; }

    public String aiAsrModel() { String v = aiString("media.asr.model"); return v.isEmpty() ? null : v; }

    public String aiImageGenBaseUrl() { String v = aiString("media.image-gen.base-url"); return v.isEmpty() ? null : v; }

    public String aiImageGenApiKey() { String v = aiString("media.image-gen.api-key"); return v.isEmpty() ? null : v; }

    public String aiImageGenModel() { String v = aiString("media.image-gen.model"); return v.isEmpty() ? null : v; }

    public List<String> aiChatKeys() { return aiList("chat-ai.keys"); }

    public List<String> aiChatFallbackModels() { return aiList("chat-ai.fallback-models"); }

    public String aiChatBackupBaseUrl() { String v = aiString("chat-ai.backup-api.base-url"); return v.isEmpty() ? null : v; }

    public List<String> aiChatBackupKeys() { return aiList("chat-ai.backup-api.keys"); }

    public String aiChatBackupModel() { String v = aiString("chat-ai.backup-api.model"); return v.isEmpty() ? null : v; }

    public List<String> aiChatWhitelist() { return aiList("chat-ai.whitelist"); }

    public List<String> aiChatBlacklist() { return aiList("chat-ai.blacklist"); }

    /** 聊天 AI 上下文条数：0 = 跟随 config.yml。 */
    public int aiChatMaxContext() { return aiInt("chat-ai.max-context", 0); }

    /** 非空时覆盖 config.yml 的聊天 AI 系统提示词。 */
    public String aiChatSystemPrompt() { return aiString("chat-ai.system-prompt"); }

    /** 非空时覆盖 config.yml 的 Agent 系统提示词。 */
    public String aiAgentSystemPrompt() { return aiString("agent.system-prompt"); }

    public String botAppId() {
        String value = rawStr("bot.app-id", "");
        return value != null ? value : "";
    }

    public String botSecret() {
        String value = rawStr("bot.secret", "");
        return value != null ? value : "";
    }

    public String botName() {
        String value = rawStr("bot.name", "HuHoBot");
        return value != null && !value.isEmpty() ? value : "HuHoBot";
    }

    /** 返回服主配置的原始名称；图片渲染器解析颜色，游戏提示在发送前转成 § 码。 */
    public String serverName() {
        String value = rawStr("serverName", "");
        if (value != null && !value.trim().isEmpty()) return value;
        return botName();
    }

    public List<String> groupOpenIds() { return rawStrList("bot.groups"); }

    /** 群连续多次发送失败（已解散/机器人被移出）后自动移出 bot.groups。 */
    public boolean suppressQqBotConsoleOutput() { return rawBool("bot.suppress-console-output", true); }

    public String commandSender() { return rawStr("command-sender", "Hybrid"); }

    public ChatFormat chatFormat() {
        return new ChatFormat(
            rawStr("chat-format.from-game", "[游戏] {name}: {message}"),
            rawStr("chat-format.from-group", "[QQ] {name}: {message}"),
            rawBool("chat-format.post-chat", true),
            rawStr("chat-format.start-with", ""),
            rawBool("chat-format.strip-colour-codes", true));
    }

    public PlayerEventFormat playerEventFormat() {
        return new PlayerEventFormat(
            rawBool("player-events.join.enabled", true),
            rawStr("player-events.join.format", "[游戏] {name} 加入了服务器"),
            rawBool("player-events.quit.enabled", true),
            rawStr("player-events.quit.format", "[游戏] {name} 离开了服务器"),
            rawBool("player-events.always-forward", false),
            rawBool("player-events.death.enabled", true),
            rawStr("player-events.death.format", "[游戏] {message}"),
            false,
            rawInt("player-events.broadcast.aggregate-window-seconds", 5),
            rawInt("player-events.broadcast.aggregate-max-lines", 10));
    }

    /** Bot 维度主动消息每分钟上限（官方：认证 60/分钟，未认证 30/分钟）。 */
    public int botActivePerMinute() { return rawInt("bot.active-per-minute", 60); }

    public boolean serverNotifyEnabled() { return rawBool("server-notify.enabled", true); }

    public boolean serverNotifyShutdownEnabled() {
        return serverNotifyEnabled() && rawBool("server-notify.shutdown.enabled", true);
    }

    public String serverNotifyShutdownMessage() {
        return rawStr("server-notify.shutdown.message", "服务器已正常关闭");
    }

    public boolean serverNotifyRestartEnabled() {
        return serverNotifyEnabled() && rawBool("server-notify.restart.enabled", true);
    }

    public String serverNotifyRestartMessage() {
        return rawStr("server-notify.restart.message", "服务器已重启完成");
    }

    public boolean serverNotifyCrashEnabled() {
        return serverNotifyEnabled() && rawBool("server-notify.crash.enabled", true);
    }

    public String serverNotifyCrashMessage() {
        return rawStr("server-notify.crash.message",
            "服务器意外关闭（崩溃或被强制结束），请管理员检查控制台");
    }

    /** 上次正常关闭后多少秒内重新启动算作一次重启。 */
    public long serverNotifyRestartWindow() {
        long value = rawLong("server-notify.restart-window", 180L);
        return Math.min(Math.max(value, 0L), 3600L);
    }

    // ---------------------------------------------------------------- 在线列表渲染

    public boolean onlineListEnabled() { return rawBool("online-list.enabled", true); }

    public int onlineListPageSize() {
        return Math.min(Math.max(rawInt("online-list.page-size", 27), 1), 300);
    }

    /** 图片顶部标题，可直接配置 MiniMessage、§ 或 & 颜色码。 */
    public String onlineListTitle() {
        String value = rawStr("online-list.title", "");
        if (value != null && !value.trim().isEmpty()) return value;
        return "<gradient:#62d6df:#ad9cff>在线列表</gradient>";
    }

    public String onlineListAdminPermission() {
        String value = rawStr("online-list.admin-permission", "");
        return value != null ? value : "";
    }

    public boolean onlineListSkinEnabled() { return rawBool("online-list.skin.enabled", true); }

    /** null = auto (runtime classes decide); explicit values are for hybrid forks. */
    public boolean offlineDefaultSkins() { return rawBool("online-list.skin.offline-default-skins", true); }

    public boolean chatLogEnabled() { return rawBool("chat-log.enabled", true); }

    public int chatLogKeep() {
        return Math.min(Math.max(rawInt("chat-log.keep", 300), 30), 5000);
    }

    public int chatLogPageSize() {
        return Math.min(Math.max(rawInt("chat-log.page-size", 30), 5), 100);
    }

    public int chatLogMaxLength() {
        return Math.min(Math.max(rawInt("chat-log.max-length", 80), 20), 300);
    }

    public long chatLogCooldownSeconds() {
        return Math.min(Math.max(rawLong("chat-log.cooldown-seconds", 3), 0), 60);
    }

    public int onlineListSkinTimeoutMs() {
        int legacyConnect = rawInt("online-list.skin.connect-timeout-ms", 0);
        int legacyRead = rawInt("online-list.skin.read-timeout-ms", 0);
        int configured;
        if (rawHas("online-list.skin.timeout-ms", true)) {
            configured = rawInt("online-list.skin.timeout-ms", 5000);
        } else if (legacyConnect > 0 || legacyRead > 0) {
            configured = Math.max(legacyConnect, legacyRead);
        } else {
            configured = 5000;
        }
        return Math.min(Math.max(configured, 500), 15000);
    }

    public int onlineListSkinCacheSize() {
        return Math.max(rawInt("online-list.skin.cache-size", 200), 8);
    }

    public int onlineListSkinDownloadThreads() {
        return Math.min(Math.max(rawInt("online-list.skin.download-threads", 4), 1), 12);
    }

    public long onlineListCooldownSeconds() {
        return Math.max(rawLong("online-list.cooldown-seconds", 3L), 0L);
    }

    public int onlineListRenderColumns() {
        String path;
        if (rawHas("online-list.columns", true)) path = "online-list.columns";
        else if (rawHas("online-list.render.columns", true)) path = "online-list.render.columns";
        else path = "online-list.columns";
        return Math.min(Math.max(rawInt(path, 3), 1), 3);
    }

    /** 仅显示主动配置的连接地址，不自动探测，不回退到 MOTD 查询地址。 */
    public String onlineListAddress() {
        String path;
        if (rawHas("online-list.address", true)) path = "online-list.address";
        else if (rawHas("online-list.display.address", true)) path = "online-list.display.address";
        else path = "online-list.address";
        String value = rawStr(path, "");
        return value != null ? value.trim() : "";
    }

    /** 是否显示 LuckPerms 前缀（称号）。 */
    public String onlineListBrand() {
        String value = rawStr("online-list.display.core-name", "");
        return value != null ? value : "";
    }

    public String onlineListPrefixTemplate() {
        String value = rawStr("online-list.display.prefix-format", "");
        return value != null ? value : "";
    }

    public String onlineListSuffixTemplate() {
        String value = rawStr("online-list.display.suffix-format", "");
        return value != null ? value : "";
    }

    public boolean onlineListShowPrefix() { return rawBool("online-list.display.prefix", true); }

    /** 是否显示 LuckPerms 后缀。 */
    public boolean onlineListShowSuffix() { return rawBool("online-list.display.suffix", true); }

    /** 这些 LuckPerms 组的成员在列表中按管理员高亮。 */
    public List<String> onlineListAdminGroups() {
        List<String> out = new ArrayList<>();
        for (String item : rawStrList("online-list.display.admin-groups")) {
            String trimmed = item == null ? "" : item.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    /** 单张图片最多渲染的玩家数；超出部分用 Markdown 文字列表补全。 */
    public int onlineListMaxRenderPlayers() {
        return Math.min(Math.max(rawInt("online-list.max-render-players", 27), 1), 200);
    }

    public String onlineListRenderFontFamily() {
        String value = rawStr("online-list.render.font-family", "");
        return value != null ? value : "";
    }

    public String onlineListRenderFooterText() {
        String path;
        if (rawHas("online-list.footer-text", true)) path = "online-list.footer-text";
        else if (rawHas("online-list.render.footer-text", true)) path = "online-list.render.footer-text";
        else path = "online-list.footer-text";
        String value = rawStr(path, "Powered by HuHoBot");
        return value != null ? value : "Powered by HuHoBot";
    }

    public int onlineListImageMaxBytes() {
        return rawInt("online-list.image-max-bytes", 20 * 1024 * 1024);
    }

    public WhiteList whiteList() {
        return new WhiteList(
            rawStr("whitelist.add-command", "whitelist add {name}"),
            rawStr("whitelist.del-command", "whitelist remove {name}"));
    }

    public Motd motd() {
        String api = rawStr("motd.api", "");
        if (api == null || api.trim().isEmpty()) {
            api = "https://motd.minebbs.com/api/status?ip={ip}&stype=auto";
        }
        return new Motd(
            rawStr("motd.server-ip", "127.0.0.1"),
            rawInt("motd.server-port", fallbackServerPort()),
            api,
            rawStr("motd.text", ""),
            rawBool("motd.post-img", true),
            rawBool("motd.use-markdown", true));
    }

    public String motdText() {
        String value = rawStr("motd.text", "");
        return value != null ? value : "";
    }

    public boolean memberCheckEnabled() { return rawBool("binding.member-check.enabled", false); }

    public int memberCheckIntervalMinutes() { return rawInt("binding.member-check.interval-minutes", 30); }

    public boolean memberCheckNotifyGroup() { return rawBool("binding.member-check.notify-group", true); }

    public List<String> blacklistOpenIds() {
        List<String> out = new ArrayList<>();
        for (String item : rawStrList("moderation.blacklist")) {
            String trimmed = item == null ? "" : item.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    public boolean blacklistBlockMessages() { return rawBool("moderation.block-messages", true); }

    public boolean performanceNotifyEnabled() { return rawBool("server-notify.performance.enabled", true); }

    public double performanceTpsThreshold() { return rawDouble("server-notify.performance.tps-threshold", 15.0); }

    public double performanceMemoryThreshold() { return rawDouble("server-notify.performance.memory-threshold", 0.9); }

    /** 发送策略：auto=被动优先(默认)，active=总是主动。 */
    public String sendPolicy() {
        String value = rawStr("message.send-policy", "auto");
        String trimmed = (value != null ? value : "auto").trim().toLowerCase();
        return "active".equals(trimmed) ? "active" : "auto";
    }

    public int groupPassiveReplyLimit(String groupOpenId) {
        return rawStrList("message.passive-reply.enhanced-groups").contains(groupOpenId) ? 50 : 5;
    }

    public String motdServerIp() {
        String value = rawStr("motd.server-ip", "127.0.0.1");
        return value != null ? value : "127.0.0.1";
    }

    public int motdServerPort() { return rawInt("motd.server-port", fallbackServerPort()); }

    public List<String> filterRegexList() { return rawStrList("filter-regex"); }

    public AdminMode adminMode() {
        AdminMode mode = AdminMode.from(rawStr("admin.mode", "both"));
        return mode != null ? mode : AdminMode.BOTH;
    }

    public List<String> adminOpenIds() { return rawStrList("admin.openids"); }

    public boolean fullForwardingByDefault() { return rawBool("features.full-amount", false); }

    /** 通配默认开关：commands.'*'.enable（缺省 true）。 */
    public boolean commandWildcardEnabled() { return rawBool("commands.'*'.enable", true); }

    /** 背包图片材质包：data/inventory-textures/ 下的 zip/目录文件名；空 = 合并全部。 */
    public String texturePack() {
        String value = rawStr("inventory.render.texture-pack", "");
        return value != null ? value.trim() : "";
    }

    /** 读取命令的群白/黑名单（自动兼容单值写法）。 */
    public List<String> commandGroupList(String path) {
        if (rawIsList(path)) return rawStrList(path);
        String value = rawStr(path, "");
        String single = value != null ? value.trim() : "";
        List<String> out = new ArrayList<>();
        if (!single.isEmpty()) out.add(single);
        return out;
    }

    public boolean showAdminCommandsInMenu() { return rawBool("command-panel.show-admin-commands", true); }

    public boolean isUpdateCheckEnabled() { return rawBool("update-check.enabled", true); }

    public String updateCheckUrls() {
        String value = rawStr("update-check.url", "");
        return value != null ? value : "";
    }

    public boolean isPlaceholderApiEnabled() { return rawBool("placeholder-api.enabled", true); }

    public boolean isAutoAddGroupsEnabled() { return rawBool("bot.auto-add-groups", true); }

    public String auditBaseUrl() {
        String value = aiGetString("audit.base-url");
        return value != null && !value.trim().isEmpty() ? value : null;
    }

    public String auditApiKey() {
        String value = aiGetString("audit.api-key");
        return value != null && !value.trim().isEmpty() ? value : null;
    }

    public String auditModel() {
        String value = aiGetString("audit.model");
        return value != null && !value.trim().isEmpty() ? value : null;
    }

    public boolean moderationAiReviewEnabled() { return rawBool("moderation.sensitive-words.ai-review", false); }

    public boolean moderationAutoRecallEnabled() { return rawBool("moderation.sensitive-words.auto-recall", false); }

    public boolean moderationAllowNone() { return rawBool("moderation.sensitive-words.allow-none", false); }

    public boolean moderationNotifyUser() { return rawBool("moderation.sensitive-words.notify-user", false); }

    public boolean agentMemoryEnabled() { return aiGetBoolean("agent.memory.enabled", true); }

    public int agentMemoryMaxItems() { return aiGetInt("agent.memory.max-items", 200); }

    public boolean bindingCardEnabled() { return rawBool("binding.card.enabled", true); }

    public boolean dailyReportEnabled() { return rawBool("daily-report.enabled", false); }

    public String dailyReportTime() {
        String value = rawStr("daily-report.time", "08:00");
        String trimmed = value != null ? value.trim() : "";
        return trimmed.isEmpty() ? "08:00" : trimmed;
    }

    public Map<String, String> agentExtraHeaders() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : aiSectionValues("agent.headers").entrySet()) {
            if (entry.getValue() == null) continue;
            String value = entry.getValue().toString();
            if (!value.trim().isEmpty()) out.put(entry.getKey(), value);
        }
        return out;
    }

    public List<CustomCommandDetail> customCommands() {
        List<CustomCommandDetail> out = new ArrayList<>();
        for (Map<?, ?> map : rawMapList("custom-commands")) {
            CustomCommandDetail detail = parseCustomCommand(map);
            if (detail != null) out.add(detail);
        }
        return out;
    }

    public boolean agentEnabled() { return aiGetBoolean("agent.enabled", false); }

    /** Agent Pro 模式：AI 实时编写扩展并热加载（需平台扩展桥支持）。 */
    public boolean agentProEnabled() { return aiGetBoolean("agent-pro.enabled", false); }

    public String agentBaseUrl() {
        String value = aiGetString("agent.base-url");
        return value != null && !value.trim().isEmpty() ? value : null;
    }

    public String agentApiKey() {
        String value = aiGetString("agent.api-key");
        return value != null && !value.trim().isEmpty() ? value : null;
    }

    public String agentModel() {
        String value = aiGetString("agent.model");
        return value != null && !value.trim().isEmpty() ? value : null;
    }

    public AgentCommandMode agentCommandMode() {
        AgentCommandMode mode = AgentCommandMode.from(aiGetString("agent.command-mode"));
        return mode != null ? mode : AgentCommandMode.MANUAL;
    }

    public int agentMaxTokens() { return aiGetInt("agent.max-tokens", 0); }

    public int agentTimeoutSeconds() { return aiGetInt("agent.timeout-seconds", 120); }

    public int agentMaxSteps() {
        return Math.min(Math.max(aiGetInt("agent.max-steps", 15), 1), 100);
    }

    public int agentMaxWaitSeconds() {
        return Math.min(Math.max(aiGetInt("agent.max-wait-seconds", 300), 1), 86_400);
    }

    // ── 存储语言调试 ──

    public String storageType() {
        String value = rawStr("storage.type", "sqlite");
        return value != null && !value.isEmpty() ? value : "sqlite";
    }

    public String language() {
        String value = rawStr("language", "zh_CN");
        return value != null && !value.isEmpty() ? value : "zh_CN";
    }

    public boolean debugEnabled() { return rawBool("debug", false); }

    /** 读取二级字符串映射表（如 command-aliases.map）。 */
    public Map<String, String> commandAliasMap() { return readStringMap("command-aliases.map"); }

    public Map<String, String> commandAliasRename() { return readStringMap("command-aliases.rename"); }

    // ── Agent 扩展 ──

    public String agentSystemPrompt() {
        String own = aiAgentSystemPrompt();
        if (!own.isEmpty()) return own;
        String value = aiGetString("agent.system-prompt", "");
        return value != null ? value : "";
    }

    public List<String> agentTools() {
        List<String> out = new ArrayList<>();
        List<Object> raw = rawAnyList("agent.tools");
        if (raw == null) return out;
        for (Object item : raw) {
            if (item == null) continue;
            String value = item.toString().trim();
            if (!value.isEmpty()) out.add(value);
        }
        return out;
    }

    public String agentSearchProvider() {
        String own = aiGetString("agent.search.provider", "");
        if (own != null && !own.isEmpty()) return own;
        String value = aiGetString("search.provider", "");
        return value != null ? value : "";
    }

    public String agentSearchApiUrl() {
        String own = aiGetString("agent.search.api-url", "");
        if (own != null && !own.isEmpty()) return own;
        String value = aiGetString("search.api-url", "");
        return value != null ? value : "";
    }

    public String agentSearchApiKey() {
        String own = aiGetString("agent.search.api-key", "");
        if (own != null && !own.isEmpty()) return own;
        String value = aiGetString("search.api-key", "");
        return value != null ? value : "";
    }

    // ── 群员聊天 AI ──

    public boolean chatAiEnabled() { return aiGetBoolean("chat-ai.enabled", false); }

    public String chatAiBaseUrl() {
        String value = aiGetString("chat-ai.base-url");
        return value != null && !value.trim().isEmpty() ? value : null;
    }

    public String chatAiApiKey() {
        String value = aiGetString("chat-ai.api-key");
        return value != null && !value.trim().isEmpty() ? value : null;
    }

    public String chatAiModel() {
        String value = aiGetString("chat-ai.model");
        return value != null && !value.trim().isEmpty() ? value : null;
    }

    public String chatAiTrigger() {
        String value = aiGetString("chat-ai.trigger", "ai");
        return value != null && !value.isEmpty() ? value : "ai";
    }

    // ── TTS ──

    public boolean ttsEnabled() { return aiGetBoolean("tts.enabled", false); }

    public String ttsBaseUrl() {
        String value = aiGetString("tts.base-url", "https://api.xiaomimimo.com/v1");
        return value != null && !value.isEmpty() ? value : "https://api.xiaomimimo.com/v1";
    }

    public String ttsApiKey() {
        String value = aiGetString("tts.api-key", "");
        return value != null ? value : "";
    }

    public String ttsPublicBaseUrl() {
        String value = aiGetString("tts.public-base-url", "");
        return value != null ? value : "";
    }

    public String ttsFormat() {
        String value = aiGetString("tts.format", "wav");
        return value != null && !value.isEmpty() ? value : "wav";
    }

    public String ttsPresetModel() {
        String value = aiGetString("tts.preset-model", "");
        return value != null ? value : "";
    }

    public String ttsNaturalModel() {
        String value = aiGetString("tts.natural-model", "");
        return value != null ? value : "";
    }

    public String ttsCloneModel() {
        String value = aiGetString("tts.clone-model", "");
        return value != null ? value : "";
    }

    public String ttsPresetDefaultVoice() {
        String value = aiGetString("tts.preset-default-voice", "mimo_default");
        return value != null && !value.isEmpty() ? value : "mimo_default";
    }

    public String ttsNaturalDefaultVoice() {
        String value = aiGetString("tts.natural-default-voice", "温柔亲切的中文女声");
        return value != null && !value.isEmpty() ? value : "温柔亲切的中文女声";
    }

    public String ttsCloneVoicesDir() {
        String value = aiGetString("tts.clone-voices-dir", "tts-voices");
        return value != null && !value.isEmpty() ? value : "tts-voices";
    }

    public String ttsCloneDefaultVoice() {
        String value = aiGetString("tts.clone-default-voice", "");
        return value != null ? value : "";
    }

    public int ttsMaxPerTurn() { return aiGetInt("tts.max-per-turn", 2); }

    /** 语音上传方式：url=需要 public-base-url；qq-upload=尝试通过 QQ 上传（暂受限） */
    public String getTtsUploadMode() {
        String value = aiGetString("tts.upload-mode", "url");
        return value != null ? value.trim() : "";
    }

    public boolean chatAiThink() { return aiGetBoolean("chat-ai.think", false); }

    public String chatAiThinkLevel() {
        String value = aiGetString("chat-ai.think-level", "");
        return value != null ? value : "";
    }

    public String chatAiThinkParam() {
        String value = aiGetString("chat-ai.think-param", "reasoning_effort");
        return value != null && !value.isEmpty() ? value : "reasoning_effort";
    }

    public String chatAiSystemPrompt() {
        String own = aiChatSystemPrompt();
        if (!own.isEmpty()) return own;
        String value = aiGetString("chat-ai.system-prompt", "");
        return value != null ? value : "";
    }

    public List<String> chatAiTools() {
        List<String> out = new ArrayList<>();
        List<Object> raw = rawAnyList("chat-ai.tools");
        if (raw == null) return out;
        for (Object item : raw) {
            if (item == null) continue;
            String value = item.toString().trim();
            if (!value.isEmpty()) out.add(value);
        }
        return out;
    }

    public int chatAiMaxContext() { return aiGetInt("chat-ai.max-context", 30); }

    public int chatAiCompressTarget() { return aiGetInt("chat-ai.compress.target", 4000); }

    public int chatAiCompressKeep() { return aiGetInt("chat-ai.compress.keep", 20); }

    public String chatAiSearchProvider() {
        String own = aiGetString("chat-ai.search.provider", "");
        if (own != null && !own.isEmpty()) return own;
        String value = aiGetString("search.provider", "");
        return value != null ? value : "";
    }

    public String chatAiSearchApiUrl() {
        String own = aiGetString("chat-ai.search.api-url", "");
        if (own != null && !own.isEmpty()) return own;
        String value = aiGetString("search.api-url", "");
        return value != null ? value : "";
    }

    public String chatAiSearchApiKey() {
        String own = aiGetString("chat-ai.search.api-key", "");
        if (own != null && !own.isEmpty()) return own;
        String value = aiGetString("search.api-key", "");
        return value != null ? value : "";
    }

    // ── 全局搜索 ──

    public String searchProvider() {
        String value = aiGetString("search.provider", "none");
        return value != null && !value.isEmpty() ? value : "none";
    }

    public String searchApiUrl() {
        String value = aiGetString("search.api-url", "");
        return value != null ? value : "";
    }

    public String searchApiKey() {
        String value = aiGetString("search.api-key", "");
        return value != null ? value : "";
    }

    public int searchResultCount() {
        return Math.min(Math.max(aiGetInt("search.result-count", 5), 1), 10);
    }

    public boolean searchFetchPages() { return aiGetBoolean("search.fetch-pages", false); }

    public String searchJsCode() {
        String value = aiGetString("search.js-code", "");
        return value != null ? value : "";
    }

    // ── 网络代理 ──

    public boolean proxyEnabled() { return rawBool("network.proxy.enabled", false); }

    public String proxyType() {
        String value = rawStr("network.proxy.type", "http");
        return value != null && !value.isEmpty() ? value : "http";
    }

    public String proxyHost() {
        String value = rawStr("network.proxy.host", "");
        return value != null ? value : "";
    }

    public int proxyPort() { return rawInt("network.proxy.port", 8080); }

    // ── 入群自动审批 ──

    public boolean joinApproveEnabled() { return rawBool("join-approve.enabled", false); }

    public int joinApproveIntervalSeconds() { return rawInt("join-approve.interval-seconds", 30); }

    public boolean proxyBridgeEnabled() { return rawBool("proxy-bridge.enabled", false); }

    public List<com.alibaba.fastjson.JSONObject> joinApproveStrategies() {
        List<com.alibaba.fastjson.JSONObject> out = new ArrayList<>();
        for (Map<?, ?> map : rawMapList("join-approve.strategies")) {
            com.alibaba.fastjson.JSONObject obj = new com.alibaba.fastjson.JSONObject();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() instanceof String) {
                    obj.put((String) entry.getKey(), entry.getValue());
                }
            }
            String mode = obj.getString("mode");
            if (mode != null && !mode.trim().isEmpty()) out.add(obj);
        }
        return out;
    }

    public boolean isAgentFetchResultHidden() { return aiGetBoolean("agent.hide-fetch-results", true); }

    public boolean agentThink() { return aiGetBoolean("agent.think", false); }

    public String agentThinkVisibility() {
        String value = aiGetString("agent.think-visibility");
        return value != null && !value.trim().isEmpty() ? value : "log";
    }

    public String agentThinkLevel() {
        String value = aiGetString("agent.think-level");
        return value != null ? value : "";
    }

    public String agentThinkParam() {
        String value = aiGetString("agent.think-param");
        return value != null && !value.trim().isEmpty() ? value : "reasoning_effort";
    }

    public boolean agentThinkGuide() { return aiGetBoolean("agent.think-guide", false); }

    public String agentThinkGuidePrompt() {
        String value = aiGetString("agent.think-guide-prompt");
        return value != null ? value : "";
    }

    public int agentCompressTarget() { return aiGetInt("agent.context.compress.target", 4000); }

    public int agentCompressKeep() { return aiGetInt("agent.context.compress.keep", 20); }

    public String agentCompressPrompt() {
        String value = aiGetString("agent.context.compress.prompt");
        return value != null ? value : "";
    }

    public int agentTruncateDrop() { return aiGetInt("agent.context.truncate.drop", 10); }

    public boolean bindingRequireGameVerification() {
        return rawBool("binding.require-game-verification", true);
    }

    /** 一个 QQ 号最多可绑定的角色数；默认 1，与旧版行为一致。 */
    public int maxBindings() {
        return Math.min(Math.max(rawInt("binding.max-bindings", 1), 1), 100);
    }

    public boolean isForceBindEnabled() { return rawBool("binding.force-bind", false); }

    public List<String> forceBindGroups() {
        List<String> out = new ArrayList<>();
        for (String item : rawStrList("binding.force-bind-groups")) {
            String trimmed = item == null ? "" : item.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    public List<String> verifyExemptPlayers() {
        List<String> out = new ArrayList<>();
        for (String item : rawStrList("binding.verify-exempt")) {
            String trimmed = item == null ? "" : item.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    public boolean customInventoryBackgroundEnabled() {
        return rawBool("inventory.render.custom-background.enabled", false);
    }

    public String customInventoryBackgroundFile() {
        return rawStr("inventory.render.custom-background.inventory-file", "inventory.png");
    }

    public String customEnderChestBackgroundFile() {
        return rawStr("inventory.render.custom-background.ender-chest-file", "");
    }

    public String customInventoryBackgroundFit() {
        return rawStr("inventory.render.custom-background.fit", "cover");
    }

    public List<String> commandBlacklist() {
        List<String> out = new ArrayList<>();
        for (String item : rawStrList("command-blacklist")) {
            String trimmed = item == null ? "" : item.trim().toLowerCase();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    private CustomCommandDetail parseCustomCommand(Map<?, ?> values) {
        Object keyObj = values.get("key");
        String key = keyObj != null ? keyObj.toString().trim() : "";
        Object commandObj = values.get("command");
        String command = commandObj != null ? commandObj.toString().trim() : "";
        Object permissionObj = values.get("permission");
        int permission = 0;
        if (permissionObj != null) {
            try { permission = Integer.parseInt(permissionObj.toString().trim()); } catch (NumberFormatException ignored) { }
        }
        Boolean pushMenu = parseBooleanStrict(values.get("pushMenu"));
        if (pushMenu == null) pushMenu = parseBooleanStrict(values.get("push-menu"));
        if (pushMenu == null) pushMenu = Boolean.TRUE;

        if (key.isEmpty() || command.isEmpty()) {
            cfgWarn("忽略缺少 key 或 command 的自定义命令配置: " + values);
            return null;
        }
        return new CustomCommandDetail(key, command, permission, pushMenu);
    }

    private static Boolean parseBooleanStrict(Object value) {
        if (value == null) return null;
        String s = value.toString();
        if ("true".equalsIgnoreCase(s)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(s)) return Boolean.FALSE;
        return null;
    }
}
