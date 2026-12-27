package agent.spigot.manager;

import agent.ai.AgentCommandMode;
import agent.provider.AdminMode;
import agent.provider.ChatFormat;
import agent.provider.CustomCommandDetail;
import agent.provider.Motd;
import agent.provider.PlayerEventFormat;
import agent.provider.WhiteList;
import agent.spigot.HuHoBotSpigot;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;

/** Spigot 配置的初始化、升级和强类型读取入口。 */
public class ConfigManager {
    private static final Set<String> COMMANDS_HIDDEN_FROM_MENU = new LinkedHashSet<>(Arrays.asList(
        "blockMotd", "unblockMotd", "压缩", "压缩token", "压缩保留", "删除信息", "锁定", "解除锁定"));

    private final HuHoBotSpigot plugin;
    private volatile YamlConfiguration active;
    private volatile YamlConfiguration prepared;
    private volatile Map<String, String> savedValues = new LinkedHashMap<>();
    private volatile Set<String> changedOnActivation = new LinkedHashSet<>();
    private volatile YamlConfiguration aiConfig = new YamlConfiguration();
    private volatile String defaultTextCache;
    /** config.yml 中属于 AI 的顶级段：升级时整体迁入 ai.yml 并从主配置删除。 */
    private static final List<String> AI_SECTIONS = Arrays.asList("agent", "chat-ai", "tts", "search", "audit");

    public ConfigManager(HuHoBotSpigot plugin) {
        this.plugin = plugin;
    }

    public File getConfigFile() {
        return new File(plugin.getDataFolder(), "config.yml");
    }

    private String defaultText() {
        String cached = defaultTextCache;
        if (cached != null) return cached;
        try (java.io.BufferedReader reader = new java.io.BufferedReader(
                new java.io.InputStreamReader(plugin.getResource("config.yml"), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line).append('\n');
            cached = sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("JAR 内缺少 config.yml 默认配置");
        }
        defaultTextCache = cached;
        return cached;
    }

    public YamlConfiguration currentConfig() { return active; }

    public void initialize() {
        plugin.saveDefaultConfig();
        if (!prepareReloadFile()) {
            // 旧版本插件可能把裸 JSON 追加到 config.yml 尾部（上游已知缺陷），导致 YAML 解析失败。
            // 尝试移除已知污染标记（从 "# ── 分支迁移自动写入" 开始到文件末尾），然后重新解析。
            boolean cleaned = cleanLegacyMigrationAppendage();
            if (cleaned && prepareReloadFile()) {
                plugin.log_warning("config.yml 已自动修复旧版本污染（移除裸 JSON 追加），已使用清理后的配置继续启动。");
            } else {
                // 仍然无法解析：回退到默认配置，不 abort 插件启动，让服务器能正常运行。
                plugin.log_warning("config.yml 无法安全解析，已保留原文件；插件将使用内置默认配置继续运行。请手动检查 data/backups 中的备份。");
                activateReload(); // prepared == null 时的安全兜底，使用内置默认配置
                reloadAiConfig();
                return;
            }
        }
        activateReload();
        reloadAiConfig();
    }

    /** 移除旧版本分支迁移留下的裸 JSON 追加污染。返回是否实际移除了内容。 */
    private boolean cleanLegacyMigrationAppendage() {
        File configFile = getConfigFile();
        if (!configFile.isFile()) return false;
        String text = readUtf8(configFile);
        int idx = text.indexOf("# ── 分支迁移自动写入");
        if (idx < 0) return false;
        String cleaned = text.substring(0, idx).trim() + "\n";
        try {
            File parent = configFile.getParentFile();
            if (parent != null) parent.mkdirs();
            File bak = new File(parent, "data/backups/config-corrupted-" + System.currentTimeMillis() + ".yml");
            if (bak.getParentFile() != null) bak.getParentFile().mkdirs();
            java.nio.file.Files.write(bak.toPath(), text.getBytes(StandardCharsets.UTF_8));
            java.nio.file.Files.write(configFile.toPath(), cleaned.getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    // ── 独立 AI 配置（ai.yml）：密钥池 / 降级模型 / 备用 API / 黑白名单 ──

    public File getAiConfigFile() {
        return new File(plugin.getDataFolder(), "ai.yml");
    }

    public void reloadAiConfig() {
        try {
            if (!getAiConfigFile().isFile()) plugin.saveResource("ai.yml", false);
            YamlConfiguration loaded = new YamlConfiguration();
            loaded.load(getAiConfigFile());
            aiConfig = loaded;
            migrateLegacyAiConfig();
        } catch (Exception error) {
            aiConfig = new YamlConfiguration();
            plugin.getLogger().severe("ai.yml 解析失败，AI 增强配置（密钥池/降级/黑白名单）暂不生效："
                + error.getMessage());
        }
    }

    /**
     * 一次性迁移：把 config.yml 里的 agent/chat-ai/tts/search/audit 段搬到 ai.yml
     * （只搬 ai.yml 尚未设置的键，保留用户在 ai.yml 已填的密钥），随后从主配置删除这些段。
     */
    private void migrateLegacyAiConfig() {
        List<String> moved = new ArrayList<>();
        for (String section : AI_SECTIONS) {
            org.bukkit.configuration.ConfigurationSection legacy =
                plugin.getConfig().getConfigurationSection(section);
            if (legacy == null) continue;
            for (String key : legacy.getKeys(true)) {
                if (legacy.isConfigurationSection(key)) continue;
                String path = section + "." + key;
                if (aiConfig.contains(path)) continue; // ai.yml 已配置的键不覆盖
                aiConfig.set(path, legacy.get(key));
                moved.add(path);
            }
        }
        if (moved.isEmpty()) return;
        // 写 ai.yml（原子 + 备份）
        File aiBackup = new File(getAiConfigFile().getParentFile(), "data/backups");
        aiBackup.mkdirs();
        File aiTmp = new File(getAiConfigFile().getParentFile(), "ai.yml.tmp");
        try {
            Files.write(aiTmp.toPath(), aiConfig.saveToString().getBytes(StandardCharsets.UTF_8));
            Files.move(aiTmp.toPath(), getAiConfigFile().toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception error) {
            plugin.getLogger().severe("ai.yml 迁移写入失败：" + error.getMessage());
            return;
        }
        try {
            YamlConfiguration reloaded = new YamlConfiguration();
            reloaded.load(getAiConfigFile());
            aiConfig = reloaded;
        } catch (Exception ignored) { }
        // 从 config.yml 删除 AI 段（按行切顶级段，保留其余注释与键）
        String[] lines = readUtf8(getConfigFile()).split("\n", -1);
        List<String> keep = new ArrayList<>();
        String skipping = null;
        for (String line : lines) {
            java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile("^([A-Za-z0-9_-]+):").matcher(line);
            if (matcher.find()) {
                String current = matcher.group(1);
                skipping = AI_SECTIONS.contains(current) ? current : null;
            }
            if (skipping == null) keep.add(line);
        }
        String cleaned = String.join("\n", keep);
        File cfgBackup = new File(getConfigFile().getParentFile(), "data/backups");
        cfgBackup.mkdirs();
        try {
            File bak = Files.createTempFile(cfgBackup.toPath(), "config-", ".yml").toFile();
            Files.write(bak.toPath(), readUtf8(getConfigFile()).getBytes(StandardCharsets.UTF_8));
            File tmp = new File(getConfigFile().getParentFile(), "config.yml.tmp");
            Files.write(tmp.toPath(), cleaned.getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), getConfigFile().toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception error) {
            plugin.getLogger().severe("config.yml AI 段清理失败：" + error.getMessage());
            return;
        }
        if (prepareReloadFile()) activateReload();
        plugin.getLogger().info("AI 配置迁移完成：" + moved.size()
            + " 项已从 config.yml 移入 ai.yml（原值备份在 data/backups）");
    }

    private static String readUtf8(File file) {
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    // ── AI 配置统一读取：ai.yml 优先，config.yml 兼容回退 ──
    private String aiGetString(String path, String def) {
        return aiConfig.contains(path)
            ? (aiConfig.getString(path, def) != null ? aiConfig.getString(path, def) : def)
            : (plugin.getConfig().getString(path, def) != null ? plugin.getConfig().getString(path, def) : def);
    }

    private boolean aiGetBoolean(String path, boolean def) {
        return aiConfig.contains(path) ? aiConfig.getBoolean(path, def)
            : plugin.getConfig().getBoolean(path, def);
    }

    private int aiGetInt(String path, int def) {
        return aiConfig.contains(path) ? aiConfig.getInt(path, def)
            : plugin.getConfig().getInt(path, def);
    }

    private List<String> aiGetStringList(String path) {
        return aiConfig.contains(path) ? aiConfig.getStringList(path)
            : plugin.getConfig().getStringList(path);
    }

    private List<Map<?, ?>> aiGetMapList(String path) {
        return aiConfig.contains(path) ? aiConfig.getMapList(path)
            : plugin.getConfig().getMapList(path);
    }

    private org.bukkit.configuration.ConfigurationSection aiGetSection(String path) {
        return aiConfig.contains(path) ? aiConfig.getConfigurationSection(path)
            : plugin.getConfig().getConfigurationSection(path);
    }

    private List<String> aiList(String path) {
        List<String> out = new ArrayList<>();
        for (String item : aiConfig.getStringList(path)) {
            String trimmed = item != null ? item.trim() : "";
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    private String aiString(String path) {
        String value = aiConfig.getString(path, "");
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
    public boolean aiAgentMemoryGraphEnabled() { return aiConfig.getBoolean("agent.memory-graph.enabled", false); }
    public String aiAgentMemoryBank() {
        String value = aiString("agent.memory-graph.bank");
        return value.isEmpty() ? "default" : value;
    }
    public int aiAgentMemoryGraphInject() { return aiConfig.getInt("agent.memory-graph.inject", 0); }

    public int bridgePort() { return plugin.getConfig().getInt("bridge.port", 0); }
    public String bridgeToken() {
        String value = plugin.getConfig().getString("bridge.token", "");
        return value != null ? value.trim() : "";
    }
    public boolean bridgeAllowCommands() { return plugin.getConfig().getBoolean("bridge.allow-commands", false); }

    public String aiParam(String path) {
        String value = aiGetString(path, "");
        return !value.trim().isEmpty() && !"null".equals(value) ? value : null;
    }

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
    public String aiChatBackupBaseUrl() {
        String v = aiString("chat-ai.backup-api.base-url");
        return v.isEmpty() ? null : v;
    }
    public List<String> aiChatBackupKeys() { return aiList("chat-ai.backup-api.keys"); }
    public String aiChatBackupModel() {
        String v = aiString("chat-ai.backup-api.model");
        return v.isEmpty() ? null : v;
    }
    public List<String> aiChatWhitelist() { return aiList("chat-ai.whitelist"); }
    public List<String> aiChatBlacklist() { return aiList("chat-ai.blacklist"); }
    public int aiChatMaxContext() { return aiConfig.getInt("chat-ai.max-context", 0); }
    public String aiChatSystemPrompt() { return aiString("chat-ai.system-prompt"); }
    public String aiAgentSystemPrompt() { return aiString("agent.system-prompt"); }

    public boolean prepareReloadFile() {
        try {
            if (!getConfigFile().isFile()) plugin.saveDefaultConfig();
            ConfigUpgrade.apply(getConfigFile(), defaultText());
            YamlConfiguration loaded = new YamlConfiguration();
            loaded.loadFromString(readUtf8(getConfigFile()));
            YamlConfiguration defaults = new YamlConfiguration();
            defaults.loadFromString(defaultText());
            loaded.setDefaults(defaults);
            prepared = loaded;
            return true;
        } catch (Exception error) {
            prepared = null;
            plugin.getLogger().severe("配置文件无效或无法安全升级；原文件未被覆盖，继续使用当前已加载配置："
                + error.getMessage());
            return false;
        }
    }

    public void activateReload() {
        YamlConfiguration next = prepared;
        if (next == null) {
            // 安全兜底：config.yml 无法解析且清理失败时，使用内置默认配置继续运行，
            // 不 abort 插件启动，让服务器能正常进入下一步。
            plugin.log_warning("config.yml 仍无法解析，已切换到内置默认配置运行；请手动检查 data/backups/config-corrupted-*.yml");
            next = new YamlConfiguration();
            try {
                next.loadFromString(defaultText());
            } catch (Exception error) {
                plugin.getLogger().severe("内置默认配置也无法解析，插件功能将受限：" + error.getMessage());
                return;
            }
        }
        prepared = null;
        Map<String, String> nextValues = encodeValues(next);
        Map<String, String> previousValues = savedValues;
        Set<String> changed = new LinkedHashSet<>();
        if (active == null) {
            changed.addAll(nextValues.keySet());
        } else {
            Set<String> all = new LinkedHashSet<>(previousValues.keySet());
            all.addAll(nextValues.keySet());
            for (String key : all) {
                if (!java.util.Objects.equals(previousValues.get(key), nextValues.get(key))) changed.add(key);
            }
        }
        changedOnActivation = changed;
        savedValues = nextValues;
        active = next;
    }

    /** Paths changed by the most recent activation; used to avoid rebuilding unrelated subsystems. */
    public Set<String> changedOnLastActivation() { return changedOnActivation; }

    public void updateFile(Map<String, Object> changes) throws Exception {
        ConfigUpgrade.update(getConfigFile(), defaultText(), changes);
    }

    public Map<String, Object> pendingChanges() {
        YamlConfiguration current = active;
        Map<String, Object> out = new LinkedHashMap<>();
        if (current == null) return out;
        for (Map.Entry<String, Object> entry : current.getValues(true).entrySet()) {
            if (entry.getValue() instanceof org.bukkit.configuration.ConfigurationSection) continue;
            String encoded = com.alibaba.fastjson.JSON.toJSONString(entry.getValue());
            String saved = savedValues.get(entry.getKey());
            if (!java.util.Objects.equals(encoded, saved)) out.put(entry.getKey(), entry.getValue());
        }
        return out;
    }

    private static Map<String, String> encodeValues(YamlConfiguration config) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : config.getValues(true).entrySet()) {
            if (entry.getValue() instanceof org.bukkit.configuration.ConfigurationSection) continue;
            out.put(entry.getKey(), com.alibaba.fastjson.JSON.toJSONString(entry.getValue()));
        }
        return out;
    }

    public void reload() {
        if (prepareReloadFile()) activateReload();
        reloadAiConfig();
    }

    public String botAppId() {
        String v = plugin.getConfig().getString("bot.app-id");
        return v != null ? v : "";
    }
    public String botSecret() {
        String v = plugin.getConfig().getString("bot.secret");
        return v != null ? v : "";
    }
    public String botName() {
        String v = plugin.getConfig().getString("bot.name", "HuHoBot");
        return v != null ? v : "HuHoBot";
    }
    /** 返回服主配置的原始名称；图片渲染器解析颜色，游戏提示在发送前转成 § 码。 */
    public String serverName() {
        String v = plugin.getConfig().getString("serverName");
        return v != null && !v.trim().isEmpty() ? v : botName();
    }
    public List<String> groupOpenIds() { return plugin.getConfig().getStringList("bot.groups"); }

    /** 群连续多次发送失败（已解散/机器人被移出）后自动移出 bot.groups，并保留配置备份。 */
    public boolean removeGroupOpenId(String openId) throws Exception {
        List<String> current = plugin.getConfig().getStringList("bot.groups");
        List<String> next = new ArrayList<>();
        for (String group : current) {
            if (!group.equals(openId)) next.add(group);
        }
        if (next.size() == current.size()) return false;
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("bot.groups", next);
        updateFile(changes);
        reload();
        return true;
    }

    public boolean suppressQqBotConsoleOutput() {
        return plugin.getConfig().getBoolean("bot.suppress-console-output", true);
    }

    public String commandSender() {
        String v = plugin.getConfig().getString("command-sender", "Hybrid");
        return v != null ? v : "Hybrid";
    }

    public ChatFormat chatFormat() {
        String fromGame = plugin.getConfig().getString("chat-format.from-game", "[游戏] {name}: {message}");
        String fromGroup = plugin.getConfig().getString("chat-format.from-group", "[QQ] {name}: {message}");
        String startWith = plugin.getConfig().getString("chat-format.start-with", "");
        return new ChatFormat(
            fromGame != null ? fromGame : "[游戏] {name}: {message}",
            fromGroup != null ? fromGroup : "[QQ] {name}: {message}",
            plugin.getConfig().getBoolean("chat-format.post-chat", true),
            startWith != null ? startWith : "",
            plugin.getConfig().getBoolean("chat-format.strip-colour-codes", true));
    }

    public PlayerEventFormat playerEventFormat() {
        String joinFormat = plugin.getConfig().getString("player-events.join.format", "[游戏] {name} 加入了服务器");
        String quitFormat = plugin.getConfig().getString("player-events.quit.format", "[游戏] {name} 离开了服务器");
        String deathFormat = plugin.getConfig().getString("player-events.death.format", "[游戏] {message}");
        return new PlayerEventFormat(
            plugin.getConfig().getBoolean("player-events.join.enabled", true),
            joinFormat != null ? joinFormat : "[游戏] {name} 加入了服务器",
            plugin.getConfig().getBoolean("player-events.quit.enabled", true),
            quitFormat != null ? quitFormat : "[游戏] {name} 离开了服务器",
            plugin.getConfig().getBoolean("player-events.always-forward", false),
            plugin.getConfig().getBoolean("player-events.death.enabled", true),
            deathFormat != null ? deathFormat : "[游戏] {message}",
            false,
            plugin.getConfig().getInt("player-events.broadcast.aggregate-window-seconds", 5),
            plugin.getConfig().getInt("player-events.broadcast.aggregate-max-lines", 10));
    }

    public boolean serverNotifyEnabled() { return plugin.getConfig().getBoolean("server-notify.enabled", true); }
    public boolean serverNotifyShutdownEnabled() {
        return serverNotifyEnabled() && plugin.getConfig().getBoolean("server-notify.shutdown.enabled", true);
    }
    public String serverNotifyShutdownMessage() {
        String v = plugin.getConfig().getString("server-notify.shutdown.message", "服务器已正常关闭");
        return v != null ? v : "服务器已正常关闭";
    }
    public boolean serverNotifyRestartEnabled() {
        return serverNotifyEnabled() && plugin.getConfig().getBoolean("server-notify.restart.enabled", true);
    }
    public String serverNotifyRestartMessage() {
        String v = plugin.getConfig().getString("server-notify.restart.message", "服务器已重启完成");
        return v != null ? v : "服务器已重启完成";
    }
    public boolean serverNotifyCrashEnabled() {
        return serverNotifyEnabled() && plugin.getConfig().getBoolean("server-notify.crash.enabled", true);
    }
    public String serverNotifyCrashMessage() {
        String v = plugin.getConfig().getString("server-notify.crash.message",
            "服务器意外关闭（崩溃或被强制结束），请管理员检查控制台");
        return v != null ? v : "服务器意外关闭（崩溃或被强制结束），请管理员检查控制台";
    }
    /** 上次正常关闭后多少秒内重新启动算作一次重启。 */
    public long serverNotifyRestartWindow() {
        long v = plugin.getConfig().getLong("server-notify.restart-window", 180L);
        return Math.min(Math.max(v, 0L), 3600L);
    }

    // ---------------------------------------------------------------- 在线列表渲染

    public boolean onlineListEnabled() { return plugin.getConfig().getBoolean("online-list.enabled", true); }
    public int onlineListPageSize() {
        int v = plugin.getConfig().getInt("online-list.page-size", 27);
        return Math.min(Math.max(v, 1), 300);
    }
    /** 图片顶部标题，可直接配置 MiniMessage、§ 或 & 颜色码。 */
    public String onlineListTitle() {
        String v = plugin.getConfig().getString("online-list.title");
        return v != null && !v.trim().isEmpty() ? v : "<gradient:#62d6df:#ad9cff>在线列表</gradient>";
    }
    /** 玩家卡名字布局：single=单行 <称号><名><后缀>；two-line=两行 <名>/<称号><后缀>。 */
    public boolean getChatAiGroupManagementEnabled() {
        return aiGetBoolean("chat-ai.group-management.enabled", false);
    }
    public boolean getChatAiAutoAuditEnabled() {
        return aiGetBoolean("chat-ai.auto-audit.enabled", false);
    }
    public boolean getChatAiAutoDigestEnabled() {
        return aiGetBoolean("chat-ai.auto-digest.enabled", false);
    }
    public boolean getChatAiGroupManagementEnabled() {
        return aiGetBoolean("chat-ai.group-management.enabled", false);
    }
    public String onlineListNameLayout() {
        String v = plugin.getConfig().getString("online-list.name-layout", "single");
        return "two-line".equalsIgnoreCase(v) ? "two-line" : "single";
    }
    public String onlineListAdminPermission() {
        String v = plugin.getConfig().getString("online-list.admin-permission", "");
        return v != null ? v : "";
    }
    public boolean onlineListSkinEnabled() { return plugin.getConfig().getBoolean("online-list.skin.enabled", true); }
    /** null = auto (runtime classes decide); explicit values are for hybrid forks. */
    public ServerMode serverModeOverride() {
        String v = plugin.getConfig().getString("compatibility.server-mode", "auto");
        return ServerMode.parse(v != null ? v : "auto");
    }
    /** In offline mode the server cannot own real textures, so sites would only return lookalikes. */
    public boolean offlineDefaultSkins() {
        return plugin.getConfig().getBoolean("online-list.skin.offline-default-skins", true);
    }

    public boolean chatLogEnabled() { return plugin.getConfig().getBoolean("chat-log.enabled", true); }
    public int chatLogKeep() {
        int v = plugin.getConfig().getInt("chat-log.keep", 300);
        return Math.min(Math.max(v, 30), 5000);
    }
    public int chatLogPageSize() {
        int v = plugin.getConfig().getInt("chat-log.page-size", 30);
        return Math.min(Math.max(v, 5), 100);
    }
    public int chatLogMaxLength() {
        int v = plugin.getConfig().getInt("chat-log.max-length", 80);
        return Math.min(Math.max(v, 20), 300);
    }
    public long chatLogCooldownSeconds() {
        long v = plugin.getConfig().getLong("chat-log.cooldown-seconds", 3);
        return Math.min(Math.max(v, 0), 60);
    }

    public int onlineListSkinTimeoutMs() {
        org.bukkit.configuration.ConfigurationSection c = plugin.getConfig();
        int legacyConnect = c.getInt("online-list.skin.connect-timeout-ms", 0);
        int legacyRead = c.getInt("online-list.skin.read-timeout-ms", 0);
        int configured;
        if (c.contains("online-list.skin.timeout-ms", true)) {
            configured = c.getInt("online-list.skin.timeout-ms", 5000);
        } else if (legacyConnect > 0 || legacyRead > 0) {
            configured = Math.max(legacyConnect, legacyRead);
        } else {
            configured = 5000;
        }
        return Math.min(Math.max(configured, 500), 15000);
    }

    public int onlineListSkinCacheSize() {
        return Math.max(plugin.getConfig().getInt("online-list.skin.cache-size", 200), 8);
    }
    public int onlineListSkinDownloadThreads() {
        int v = plugin.getConfig().getInt("online-list.skin.download-threads", 4);
        return Math.min(Math.max(v, 1), 12);
    }
    public long onlineListCooldownSeconds() {
        return Math.max(plugin.getConfig().getLong("online-list.cooldown-seconds", 3L), 0L);
    }

    public int onlineListRenderColumns() {
        org.bukkit.configuration.ConfigurationSection c = plugin.getConfig();
        String path;
        if (c.contains("online-list.columns", true)) path = "online-list.columns";
        else if (c.contains("online-list.render.columns", true)) path = "online-list.render.columns";
        else path = "online-list.columns";
        int v = c.getInt(path, 3);
        return Math.min(Math.max(v, 1), 3);
    }

    /** 仅显示主动配置的连接地址，不自动探测，不回退到 MOTD 查询地址。 */
    public String onlineListAddress() {
        org.bukkit.configuration.ConfigurationSection c = plugin.getConfig();
        String path;
        if (c.contains("online-list.address", true)) path = "online-list.address";
        else if (c.contains("online-list.display.address", true)) path = "online-list.display.address";
        else path = "online-list.address";
        String v = c.getString(path, "");
        return v != null ? v.trim() : "";
    }

    /** 是否显示 LuckPerms 前缀（称号）。 */
    public String onlineListBrand() {
        String v = plugin.getConfig().getString("online-list.display.core-name", "");
        return v != null ? v : "";
    }
    public String onlineListPrefixTemplate() {
        String v = plugin.getConfig().getString("online-list.display.prefix-format", "");
        return v != null ? v : "";
    }
    public String onlineListSuffixTemplate() {
        String v = plugin.getConfig().getString("online-list.display.suffix-format", "");
        return v != null ? v : "";
    }
    public boolean onlineListShowPrefix() {
        return plugin.getConfig().getBoolean("online-list.display.prefix", true);
    }
    /** 是否显示 LuckPerms 后缀。 */
    public boolean onlineListShowSuffix() {
        return plugin.getConfig().getBoolean("online-list.display.suffix", true);
    }
    /** 这些 LuckPerms 组的成员在列表中按管理员高亮。 */
    public List<String> onlineListAdminGroups() {
        List<String> out = new ArrayList<>();
        for (String group : plugin.getConfig().getStringList("online-list.display.admin-groups")) {
            String trimmed = group != null ? group.trim() : "";
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    /**
     * 在线列表图片的自定义信息行（支持 §/hex/MiniMessage）。
     * 同时兼容写在 online-list.display.custom-lines 的旧/错位配置（并给出提示）。
     */
    public List<String> onlineListCustomLines() {
        org.bukkit.configuration.ConfigurationSection c = plugin.getConfig();
        String path;
        if (c.contains("online-list.custom-lines", true)) path = "online-list.custom-lines";
        else if (c.contains("online-list.display.custom-lines", true)) path = "online-list.display.custom-lines";
        else if (c.contains("online-list.render.custom-lines", true)) path = "online-list.render.custom-lines";
        else path = "online-list.custom-lines";
        List<String> out = new ArrayList<>();
        for (String line : c.getStringList(path)) {
            if (!agent.text.McTextParser.plainText(line).trim().isEmpty() && !out.contains(line)) out.add(line);
        }
        return out.size() > 6 ? out.subList(0, 6) : out;
    }

    public List<Map<String, String>> onlineListSkinSources() {
        List<Map<String, String>> rows = new ArrayList<>();
        for (Map<?, ?> row : plugin.getConfig().getMapList("online-list.skin.sources")) {
            Map<String, String> converted = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : row.entrySet()) {
                converted.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
            }
            rows.add(converted);
        }
        // Keep the old single-URL setting working without deleting it from the YAML.
        String legacy = plugin.getConfig().getString("online-list.skin.avatar-api");
        legacy = legacy != null ? legacy.trim() : "";
        if (legacy.isEmpty() || "https://mc-heads.net/avatar/{name}/64".equals(legacy)) {
            return rows.isEmpty() ? agent.spigot.onlinelist.SkinSources.defaults() : rows;
        }
        for (Map<String, String> row : rows) {
            if (legacy.equals(row.get("url"))) return rows;
        }
        Map<String, String> legacyRow = new LinkedHashMap<>();
        legacyRow.put("type", "avatar");
        legacyRow.put("url", legacy);
        List<Map<String, String>> out = new ArrayList<>();
        out.add(legacyRow);
        out.addAll(rows);
        return out;
    }

    /** 单张图片最多渲染的玩家数；超出部分用 Markdown 文字列表补全。 */
    public int onlineListMaxRenderPlayers() {
        int v = plugin.getConfig().getInt("online-list.max-render-players", 27);
        return Math.min(Math.max(v, 1), 200);
    }
    public String onlineListRenderFontFamily() {
        String v = plugin.getConfig().getString("online-list.render.font-family", "");
        return v != null ? v : "";
    }
    public String onlineListRenderFooterText() {
        org.bukkit.configuration.ConfigurationSection c = plugin.getConfig();
        String path;
        if (c.contains("online-list.footer-text", true)) path = "online-list.footer-text";
        else if (c.contains("online-list.render.footer-text", true)) path = "online-list.render.footer-text";
        else path = "online-list.footer-text";
        String v = c.getString(path, "Powered by HuHoBot");
        return v != null ? v : "Powered by HuHoBot";
    }
    public int onlineListImageMaxBytes() {
        return plugin.getConfig().getInt("online-list.image-max-bytes", 20 * 1024 * 1024);
    }

    public Map<String, String> markdownFiles() {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("queryOnline", "online.md");
        org.bukkit.configuration.ConfigurationSection section =
            plugin.getConfig().getConfigurationSection("markdown");
        if (section != null) {
            for (Map.Entry<String, Object> entry : section.getValues(false).entrySet()) {
                if (entry.getValue() != null) out.put(entry.getKey(), entry.getValue().toString());
            }
        }
        return out;
    }

    public WhiteList whiteList() {
        String add = plugin.getConfig().getString("whitelist.add-command", "whitelist add {name}");
        String del = plugin.getConfig().getString("whitelist.del-command", "whitelist remove {name}");
        return new WhiteList(add != null ? add : "whitelist add {name}",
            del != null ? del : "whitelist remove {name}");
    }

    public Motd motd() {
        String serverIp = plugin.getConfig().getString("motd.server-ip", "127.0.0.1");
        String api = plugin.getConfig().getString("motd.api");
        String text = plugin.getConfig().getString("motd.text", "");
        return new Motd(
            serverIp != null ? serverIp : "127.0.0.1",
            plugin.getConfig().getInt("motd.server-port", plugin.getServer().getPort()),
            api != null && !api.trim().isEmpty() ? api
                : "https://motd.minebbs.com/api/status?ip={ip}&stype=auto",
            text != null ? text : "",
            plugin.getConfig().getBoolean("motd.post-img", true),
            plugin.getConfig().getBoolean("motd.use-markdown", true));
    }

    public String motdText() {
        String v = plugin.getConfig().getString("motd.text", "");
        return v != null ? v : "";
    }

    public boolean memberCheckEnabled() { return plugin.getConfig().getBoolean("binding.member-check.enabled", false); }
    public int memberCheckIntervalMinutes() { return plugin.getConfig().getInt("binding.member-check.interval-minutes", 30); }
    public boolean memberCheckNotifyGroup() { return plugin.getConfig().getBoolean("binding.member-check.notify-group", true); }

    public List<String> blacklistOpenIds() {
        List<String> out = new ArrayList<>();
        for (String id : plugin.getConfig().getStringList("moderation.blacklist")) {
            String trimmed = id != null ? id.trim() : "";
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }
    public boolean blacklistBlockMessages() { return plugin.getConfig().getBoolean("moderation.block-messages", true); }
    public boolean performanceNotifyEnabled() {
        return plugin.getConfig().getBoolean("server-notify.performance.enabled", true);
    }
    public double performanceTpsThreshold() {
        return plugin.getConfig().getDouble("server-notify.performance.tps-threshold", 15.0);
    }
    public double performanceMemoryThreshold() {
        return plugin.getConfig().getDouble("server-notify.performance.memory-threshold", 0.9);
    }

    /** 发送策略：auto=被动优先(默认)，active=总是主动。 */
    public String sendPolicy() {
        String v = plugin.getConfig().getString("message.send-policy", "auto");
        String trimmed = v != null ? v.trim().toLowerCase(Locale.ROOT) : "auto";
        return "active".equals(trimmed) ? "active" : "auto";
    }

    public int groupPassiveReplyLimit(String groupOpenId) {
        return plugin.getConfig().getStringList("message.passive-reply.enhanced-groups").contains(groupOpenId)
            ? 50 : 5;
    }

    public String motdServerIp() {
        String v = plugin.getConfig().getString("motd.server-ip", "127.0.0.1");
        return v != null ? v : "127.0.0.1";
    }
    public int motdServerPort() { return plugin.getConfig().getInt("motd.server-port", plugin.getServer().getPort()); }
    public List<String> filterRegexList() { return plugin.getConfig().getStringList("filter-regex"); }

    public AdminMode adminMode() {
        AdminMode mode = AdminMode.from(plugin.getConfig().getString("admin.mode"));
        return mode != null ? mode : AdminMode.BOTH;
    }
    public List<String> adminOpenIds() { return plugin.getConfig().getStringList("admin.openids"); }
    public boolean fullForwardingByDefault() { return plugin.getConfig().getBoolean("features.full-amount", false); }
    /** 通配默认开关：commands.'*'.enable（缺省 true）。 */
    public boolean commandWildcardEnabled() { return plugin.getConfig().getBoolean("commands.'*'.enable", true); }
    /** 背包图片材质包：data/inventory-textures/ 下的 zip/目录文件名；空 = 合并全部。 */
    public String texturePack() {
        String v = plugin.getConfig().getString("inventory.render.texture-pack", "");
        return v != null ? v.trim() : "";
    }

    /** 读取命令的群白/黑名单（自动兼容单值写法）。 */
    public List<String> commandGroupList(String path) {
        if (plugin.getConfig().isList(path)) return plugin.getConfig().getStringList(path);
        String single = plugin.getConfig().getString(path, "");
        single = single != null ? single.trim() : "";
        return single.isEmpty() ? new ArrayList<>() : java.util.Collections.singletonList(single);
    }

    public Map<String, Boolean> commandSwitches() {
        org.bukkit.configuration.ConfigurationSection commandSection =
            plugin.getConfig().getConfigurationSection("commands");
        Map<String, Boolean> out = new LinkedHashMap<>();
        if (commandSection == null) return out;
        for (String commandName : commandSection.getKeys(false)) {
            out.put(commandName, plugin.getConfig().getBoolean("commands." + commandName + ".enable",
                plugin.getConfig().getBoolean("commands." + commandName, true)));
        }
        return out;
    }

    public Map<String, Boolean> commandMenuSwitches() {
        org.bukkit.configuration.ConfigurationSection commandSection =
            plugin.getConfig().getConfigurationSection("commands");
        Map<String, Boolean> out = new LinkedHashMap<>();
        if (commandSection == null) return out;
        for (String commandName : commandSection.getKeys(false)) {
            String path = "commands." + commandName;
            boolean def = !COMMANDS_HIDDEN_FROM_MENU.contains(commandName);
            org.bukkit.configuration.ConfigurationSection settings =
                plugin.getConfig().getConfigurationSection(path);
            if (settings == null) {
                // 简单布尔值格式：commands.xxx: true/false
                boolean enabled = plugin.getConfig().getBoolean(path, true);
                out.put(commandName, enabled && def);
            } else {
                // 复杂格式：commands.xxx.pushMenu: true
                Object pushMenu = settings.get("pushMenu");
                if (pushMenu instanceof Boolean) out.put(commandName, (Boolean) pushMenu);
                else if (pushMenu instanceof Number) out.put(commandName, ((Number) pushMenu).intValue() != 0);
                else if (pushMenu instanceof String) {
                    Boolean parsed = parseBooleanSafe((String) pushMenu);
                    out.put(commandName, parsed != null ? parsed : def);
                } else out.put(commandName, def);
            }
        }
        return out;
    }

    private static Boolean parseBooleanSafe(String value) {
        if ("true".equalsIgnoreCase(value)) return true;
        if ("false".equalsIgnoreCase(value)) return false;
        return null;
    }

    public Map<String, Integer> commandMenuPriorities() {
        org.bukkit.configuration.ConfigurationSection section =
            plugin.getConfig().getConfigurationSection("commands");
        Map<String, Integer> out = new LinkedHashMap<>();
        if (section == null) return out;
        for (String commandName : section.getKeys(false)) {
            int v = plugin.getConfig().getInt("commands." + commandName + ".priority",
                "agent".equals(commandName) ? 0 : 100);
            out.put(commandName, Math.min(Math.max(v, 0), 999));
        }
        return out;
    }

    public boolean showAdminCommandsInMenu() {
        return plugin.getConfig().getBoolean("command-panel.show-admin-commands", true);
    }
    public boolean isUpdateCheckEnabled() { return plugin.getConfig().getBoolean("update-check.enabled", true); }
    public String updateCheckUrls() {
        String v = plugin.getConfig().getString("update-check.url", "");
        return v != null ? v : "";
    }
    public boolean isPlaceholderApiEnabled() { return plugin.getConfig().getBoolean("placeholder-api.enabled", true); }
    public boolean isAutoAddGroupsEnabled() { return plugin.getConfig().getBoolean("bot.auto-add-groups", true); }

    public String auditBaseUrl() {
        String v = aiGetString("audit.base-url", "");
        return !v.trim().isEmpty() ? v : null;
    }
    public String auditApiKey() {
        String v = aiGetString("audit.api-key", "");
        return !v.trim().isEmpty() ? v : null;
    }
    public String auditModel() {
        String v = aiGetString("audit.model", "");
        return !v.trim().isEmpty() ? v : null;
    }

    public boolean moderationAiReviewEnabled() {
        return plugin.getConfig().getBoolean("moderation.sensitive-words.ai-review", false);
    }
    public boolean moderationAutoRecallEnabled() {
        return plugin.getConfig().getBoolean("moderation.sensitive-words.auto-recall", false);
    }
    public boolean moderationAllowNone() {
        return plugin.getConfig().getBoolean("moderation.sensitive-words.allow-none", false);
    }
    public boolean moderationNotifyUser() {
        return plugin.getConfig().getBoolean("moderation.sensitive-words.notify-user", false);
    }
    public boolean agentMemoryEnabled() { return aiGetBoolean("agent.memory.enabled", true); }
    public int agentMemoryMaxItems() { return aiGetInt("agent.memory.max-items", 200); }
    public boolean bindingCardEnabled() { return plugin.getConfig().getBoolean("binding.card.enabled", true); }
    public boolean dailyReportEnabled() { return plugin.getConfig().getBoolean("daily-report.enabled", false); }
    public String dailyReportTime() {
        String v = plugin.getConfig().getString("daily-report.time", "08:00");
        String trimmed = v != null ? v.trim() : "";
        return trimmed.isEmpty() ? "08:00" : trimmed;
    }

    public Map<String, String> agentExtraHeaders() {
        org.bukkit.configuration.ConfigurationSection section = aiGetSection("agent.headers");
        Map<String, String> out = new LinkedHashMap<>();
        if (section == null) return out;
        for (String key : section.getKeys(false)) {
            String value = section.getString(key);
            if (value != null && !value.trim().isEmpty()) out.put(key, value);
        }
        return out;
    }

    public List<CustomCommandDetail> customCommands() {
        List<CustomCommandDetail> out = new ArrayList<>();
        for (Map<?, ?> values : plugin.getConfig().getMapList("custom-commands")) {
            CustomCommandDetail detail = parseCustomCommand(values);
            if (detail != null) out.add(detail);
        }
        return out;
    }

    public boolean agentEnabled() { return aiGetBoolean("agent.enabled", false); }
    /** QQ 模拟网关开关（bot.mock-gateway，测试专用，默认关）。 */
    public boolean qqMockGateway() { return plugin.getConfig().getBoolean("bot.mock-gateway", false); }

    public boolean isAgentProEnabled() { return aiGetBoolean("agent-pro.enabled", false); }
    public String agentBaseUrl() {
        String v = aiGetString("agent.base-url", "");
        return !v.trim().isEmpty() ? v : null;
    }
    public String agentApiKey() {
        String v = aiGetString("agent.api-key", "");
        return !v.trim().isEmpty() ? v : null;
    }
    public String agentModel() {
        String v = aiGetString("agent.model", "");
        return !v.trim().isEmpty() ? v : null;
    }
    /** AI 接口协议路径：chat（默认）/ responses / claude / gemini。 */
    public String agentWireApi() {
        String v = aiGetString("agent.wire-api", "");
        return !v.trim().isEmpty() ? v : "chat";
    }
    public AgentCommandMode agentCommandMode() {
        AgentCommandMode mode = AgentCommandMode.from(aiGetString("agent.command-mode", ""));
        return mode != null ? mode : AgentCommandMode.MANUAL;
    }
    public int agentMaxTokens() { return aiGetInt("agent.max-tokens", 0); }

    /** Bot 维度主动消息每分钟上限（官方：认证 60/分钟，未认证 30/分钟）。 */
    public int botActivePerMinute() { return plugin.getConfig().getInt("bot.active-per-minute", 60); }
    public int agentTimeoutSeconds() { return aiGetInt("agent.timeout-seconds", 120); }
    public int agentMaxSteps() {
        int v = aiGetInt("agent.max-steps", 15);
        return Math.min(Math.max(v, 1), 100);
    }
    public int agentMaxWaitSeconds() {
        int v = aiGetInt("agent.max-wait-seconds", 300);
        return Math.min(Math.max(v, 1), 86_400);
    }

    // ── 存储语言调试 ──
    public String storageType() {
        String v = plugin.getConfig().getString("storage.type", "sqlite");
        return v != null ? v : "sqlite";
    }
    public String language() {
        String v = plugin.getConfig().getString("language", "zh_CN");
        return v != null ? v : "zh_CN";
    }
    public boolean debugEnabled() { return plugin.getConfig().getBoolean("debug", false); }

    /** 读取二级字符串映射表（如 command-aliases.map）。 */
    private Map<String, String> readStringMap(String path) {
        org.bukkit.configuration.ConfigurationSection section =
            plugin.getConfig().getConfigurationSection(path);
        Map<String, String> out = new LinkedHashMap<>();
        if (section == null) return out;
        for (String key : section.getKeys(false)) {
            String value = section.getString(key);
            if (value != null && !value.trim().isEmpty()) out.put(key.trim(), value);
        }
        return out;
    }

    public Map<String, String> commandAliasMap() { return readStringMap("command-aliases.map"); }
    public Map<String, String> commandAliasRename() { return readStringMap("command-aliases.rename"); }

    // ── Agent 扩展 ──
    public String agentSystemPrompt() {
        String fromAi = aiAgentSystemPrompt();
        return !fromAi.isEmpty() ? fromAi : aiGetString("agent.system-prompt", "");
    }

    public List<String> agentTools() {
        List<String> out = new ArrayList<>();
        List<?> raw = plugin.getConfig().getList("agent.tools");
        if (raw == null) return out;
        for (Object item : raw) {
            if (item == null) continue;
            String trimmed = item.toString().trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    public String agentSearchProvider() {
        String v = aiGetString("agent.search.provider", "");
        return !v.trim().isEmpty() ? v : aiGetString("search.provider", "");
    }
    public String agentSearchApiUrl() {
        String v = aiGetString("agent.search.api-url", "");
        return !v.trim().isEmpty() ? v : aiGetString("search.api-url", "");
    }
    public String agentSearchApiKey() {
        String v = aiGetString("agent.search.api-key", "");
        return !v.trim().isEmpty() ? v : aiGetString("search.api-key", "");
    }

    // ── 群员聊天 AI ──
    public boolean chatAiEnabled() { return aiGetBoolean("chat-ai.enabled", false); }
    public String chatAiBaseUrl() {
        String v = aiGetString("chat-ai.base-url", "");
        return !v.trim().isEmpty() ? v : null;
    }
    public String chatAiApiKey() {
        String v = aiGetString("chat-ai.api-key", "");
        return !v.trim().isEmpty() ? v : null;
    }
    public String chatAiModel() {
        String v = aiGetString("chat-ai.model", "");
        return !v.trim().isEmpty() ? v : null;
    }
    public String chatAiTrigger() {
        String v = aiGetString("chat-ai.trigger", "ai");
        return v != null ? v : "ai";
    }

    // ── TTS ──
    public boolean ttsEnabled() { return aiGetBoolean("tts.enabled", false); }
    public String ttsBaseUrl() {
        String v = aiGetString("tts.base-url", "https://api.xiaomimimo.com/v1");
        return v != null ? v : "https://api.xiaomimimo.com/v1";
    }
    public String ttsApiKey() { String v = aiGetString("tts.api-key", ""); return v != null ? v : ""; }
    public String ttsPublicBaseUrl() { String v = aiGetString("tts.public-base-url", ""); return v != null ? v : ""; }
    public String ttsFormat() { String v = aiGetString("tts.format", "wav"); return v != null ? v : "wav"; }
    public String ttsPresetModel() { String v = aiGetString("tts.preset-model", ""); return v != null ? v : ""; }
    public String ttsNaturalModel() { String v = aiGetString("tts.natural-model", ""); return v != null ? v : ""; }
    public String ttsCloneModel() { String v = aiGetString("tts.clone-model", ""); return v != null ? v : ""; }
    public String ttsPresetDefaultVoice() {
        String v = aiGetString("tts.preset-default-voice", "mimo_default");
        return v != null ? v : "mimo_default";
    }
    public String ttsNaturalDefaultVoice() {
        String v = aiGetString("tts.natural-default-voice", "温柔亲切的中文女声");
        return v != null ? v : "温柔亲切的中文女声";
    }
    public String ttsCloneVoicesDir() {
        String v = aiGetString("tts.clone-voices-dir", "tts-voices");
        return v != null ? v : "tts-voices";
    }
    public String ttsCloneDefaultVoice() { String v = aiGetString("tts.clone-default-voice", ""); return v != null ? v : ""; }
    public int ttsMaxPerTurn() { return aiGetInt("tts.max-per-turn", 2); }

    /** 语音上传方式：url=需要 public-base-url；qq-upload=尝试通过 QQ 上传（暂受限） */
    public String getTtsUploadMode() {
        String v = aiGetString("tts.upload-mode", "url");
        return v != null ? v.trim() : "";
    }

    public boolean chatAiThink() { return aiGetBoolean("chat-ai.think", false); }
    public String chatAiThinkLevel() { String v = aiGetString("chat-ai.think-level", ""); return v != null ? v : ""; }
    public String chatAiThinkParam() {
        String v = aiGetString("chat-ai.think-param", "reasoning_effort");
        return v != null ? v : "reasoning_effort";
    }
    public String chatAiSystemPrompt() {
        String fromAi = aiChatSystemPrompt();
        return !fromAi.isEmpty() ? fromAi : aiGetString("chat-ai.system-prompt", "");
    }

    public List<String> chatAiTools() {
        List<String> out = new ArrayList<>();
        List<?> raw = plugin.getConfig().getList("chat-ai.tools");
        if (raw == null) return out;
        for (Object item : raw) {
            if (item == null) continue;
            String trimmed = item.toString().trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    public int chatAiMaxContext() { return aiGetInt("chat-ai.max-context", 30); }
    public int chatAiCompressTarget() { return aiGetInt("chat-ai.compress.target", 4000); }
    public int chatAiCompressKeep() { return aiGetInt("chat-ai.compress.keep", 20); }
    public String chatAiSearchProvider() {
        String v = aiGetString("chat-ai.search.provider", "");
        return !v.trim().isEmpty() ? v : aiGetString("search.provider", "");
    }
    public String chatAiSearchApiUrl() {
        String v = aiGetString("chat-ai.search.api-url", "");
        return !v.trim().isEmpty() ? v : aiGetString("search.api-url", "");
    }
    public String chatAiSearchApiKey() {
        String v = aiGetString("chat-ai.search.api-key", "");
        return !v.trim().isEmpty() ? v : aiGetString("search.api-key", "");
    }

    // ── 全局搜索 ──
    public String searchProvider() {
        String v = aiGetString("search.provider", "none");
        return v != null ? v : "none";
    }
    public String searchApiUrl() { String v = aiGetString("search.api-url", ""); return v != null ? v : ""; }
    public String searchApiKey() { String v = aiGetString("search.api-key", ""); return v != null ? v : ""; }
    public int searchResultCount() {
        int v = aiGetInt("search.result-count", 5);
        return Math.min(Math.max(v, 1), 10);
    }
    public boolean searchFetchPages() { return aiGetBoolean("search.fetch-pages", false); }
    public String searchJsCode() { String v = aiGetString("search.js-code", ""); return v != null ? v : ""; }

    // ── 网络代理 ──
    public boolean proxyEnabled() { return plugin.getConfig().getBoolean("network.proxy.enabled", false); }
    public String proxyType() {
        String v = plugin.getConfig().getString("network.proxy.type", "http");
        return v != null ? v : "http";
    }
    public String proxyHost() {
        String v = plugin.getConfig().getString("network.proxy.host", "");
        return v != null ? v : "";
    }
    public int proxyPort() { return plugin.getConfig().getInt("network.proxy.port", 8080); }

    // ── 入群自动审批 ──
    public boolean joinApproveEnabled() { return plugin.getConfig().getBoolean("join-approve.enabled", false); }
    public int joinApproveIntervalSeconds() { return plugin.getConfig().getInt("join-approve.interval-seconds", 30); }
    public boolean proxyBridgeEnabled() { return plugin.getConfig().getBoolean("proxy-bridge.enabled", false); }

    public List<com.alibaba.fastjson.JSONObject> joinApproveStrategies() {
        List<com.alibaba.fastjson.JSONObject> out = new ArrayList<>();
        for (Map<?, ?> map : plugin.getConfig().getMapList("join-approve.strategies")) {
            com.alibaba.fastjson.JSONObject obj = new com.alibaba.fastjson.JSONObject();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() instanceof String) obj.put((String) entry.getKey(), entry.getValue());
            }
            String mode = obj.getString("mode");
            if (mode != null && !mode.trim().isEmpty()) out.add(obj);
        }
        return out;
    }

    public boolean isAgentFetchResultHidden() { return aiGetBoolean("agent.hide-fetch-results", true); }
    public boolean agentThink() { return aiGetBoolean("agent.think", false); }
    public String agentThinkVisibility() {
        String v = aiGetString("agent.think-visibility", "");
        return !v.trim().isEmpty() ? v : "log";
    }
    public String agentThinkLevel() {
        String v = aiGetString("agent.think-level", "");
        return v != null ? v : "";
    }
    public String agentThinkParam() {
        String v = aiGetString("agent.think-param", "");
        return !v.trim().isEmpty() ? v : "reasoning_effort";
    }
    public boolean agentThinkGuide() { return aiGetBoolean("agent.think-guide", false); }
    public String agentThinkGuidePrompt() {
        String v = aiGetString("agent.think-guide-prompt", "");
        return v != null ? v : "";
    }
    public int agentCompressTarget() { return aiGetInt("agent.context.compress.target", 4000); }
    public int agentCompressKeep() { return aiGetInt("agent.context.compress.keep", 20); }
    public String agentCompressPrompt() {
        String v = aiGetString("agent.context.compress.prompt", "");
        return v != null ? v : "";
    }
    public int agentTruncateDrop() { return aiGetInt("agent.context.truncate.drop", 10); }
    public boolean bindingRequireGameVerification() {
        return plugin.getConfig().getBoolean("binding.require-game-verification", true);
    }
    /** 一个 QQ 号最多可绑定的角色数；默认 1，与旧版行为一致。 */
    public int maxBindings() {
        int v = plugin.getConfig().getInt("binding.max-bindings", 1);
        return Math.min(Math.max(v, 1), 100);
    }
    public boolean isForceBindEnabled() { return plugin.getConfig().getBoolean("binding.force-bind", false); }
    public List<String> forceBindGroups() {
        List<String> out = new ArrayList<>();
        for (String group : plugin.getConfig().getStringList("binding.force-bind-groups")) {
            String trimmed = group != null ? group.trim() : "";
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }
    public List<String> verifyExemptPlayers() {
        List<String> out = new ArrayList<>();
        for (String name : plugin.getConfig().getStringList("binding.verify-exempt")) {
            String trimmed = name != null ? name.trim() : "";
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }
    public boolean customInventoryBackgroundEnabled() {
        return plugin.getConfig().getBoolean("inventory.render.custom-background.enabled", false);
    }
    public String customInventoryBackgroundFile() {
        String v = plugin.getConfig().getString("inventory.render.custom-background.inventory-file", "inventory.png");
        return v != null ? v : "inventory.png";
    }
    public String customEnderChestBackgroundFile() {
        String v = plugin.getConfig().getString("inventory.render.custom-background.ender-chest-file", "");
        return v != null ? v : "";
    }
    public String customInventoryBackgroundFit() {
        String v = plugin.getConfig().getString("inventory.render.custom-background.fit", "cover");
        return v != null ? v : "cover";
    }
    public List<String> commandBlacklist() {
        List<String> out = new ArrayList<>();
        for (String entry : plugin.getConfig().getStringList("command-blacklist")) {
            String trimmed = entry != null ? entry.trim().toLowerCase(Locale.ROOT) : "";
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    private CustomCommandDetail parseCustomCommand(Map<?, ?> values) {
        Object keyRaw = values.get("key");
        Object commandRaw = values.get("command");
        String key = keyRaw != null ? keyRaw.toString().trim() : "";
        String command = commandRaw != null ? commandRaw.toString().trim() : "";
        Object permissionRaw = values.get("permission");
        int permission = 0;
        try {
            if (permissionRaw != null) permission = Integer.parseInt(permissionRaw.toString().trim());
        } catch (NumberFormatException ignored) { }
        Object pushMenuRaw = values.get("pushMenu");
        Object pushMenuAlt = values.get("push-menu");
        Boolean pushMenu = parseBooleanSafe(pushMenuRaw != null ? pushMenuRaw.toString().trim() : "");
        if (pushMenu == null) pushMenu = parseBooleanSafe(pushMenuAlt != null ? pushMenuAlt.toString().trim() : "");
        if (pushMenu == null) pushMenu = true;

        if (key.isEmpty() || command.isEmpty()) {
            plugin.getLogger().warning("忽略缺少 key 或 command 的自定义命令配置: " + values);
            return null;
        }
        return new CustomCommandDetail(key, command, permission, pushMenu);
    }
}
