package agent;

import agent.ai.AgentInteractionListener;
import agent.ai.GroupManagementApi;
import agent.addon.Addon;
import agent.addon.AddonManager;
import agent.datapack.BindingInfo;
import agent.events.C2cMessageHandler;
import agent.events.GroupMessageHandler;
import agent.events.commands.BaseCommand;
import agent.events.commands.CustomCommandRegistry;
import agent.events.commands.RegisteredCommand;
import agent.provider.BotShared;
import agent.state.CommandRepositories;
import agent.state.GroupDirectory;
import agent.tools.Cancelable;
import agent.tools.QqBotConsoleOutputFilter;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import io.github.kloping.qqbot.Starter;
import io.github.kloping.qqbot.api.Intents;
import agent.events.channel.ChannelMessageHandler;
import agent.events.voice.VoiceMessageHandler;
import agent.events.richmedia.RichMediaHandler;
import io.github.kloping.qqbot.api.event.ConnectedEvent;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import io.github.kloping.qqbot.entities.ex.Keyboard;
import io.github.kloping.qqbot.entities.ex.Markdown;
import io.github.kloping.qqbot.entities.ex.msg.MessageChain;
import io.github.kloping.qqbot.entities.qqpd.Channel;
import io.github.kloping.qqbot.http.data.V2MsgData;
import io.github.kloping.qqbot.http.data.V2Result;
import io.github.kloping.qqbot.impl.ListenerHost;
import io.github.kloping.qqbot.utils.LoggerImpl;
import java.util.ArrayList;
import java.util.regex.Pattern;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import kotlin.Pair;

/** QQ 客户端核心（Java 手写版，原 Kotlin object 语义 1:1）。 */
public final class QClient {
    private static final long KEYBOARD_RECALL_DELAY_SECONDS = 30L;
    private static final long GROUP_NAME_RETRY_MILLIS = 30_000L;
    private static final long GROUP_PANELS_SYNC_RETRY_MILLIS = 1_000L;
    private static final int GROUP_PANELS_SYNC_MAX_ATTEMPTS = 120;
    /** 写接口限频 10 QPM，两次同步至少隔 6 秒。 */
    private static final long GROUP_PANELS_SYNC_MIN_INTERVAL_MS = 6_000L;

    private static final Map<String, Long> GROUP_NAME_ATTEMPTS = new ConcurrentHashMap<>();
    private static final ScheduledExecutorService RECALL_SCHEDULER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Penguin-Keyboard-Recall");
        t.setDaemon(true);
        return t;
    });
    private static final Map<String, ScheduledFuture<?>> PENDING_RECALLS = new ConcurrentHashMap<>();
    private static final Map<String, Integer> GROUP_SEND_FAILURES = new ConcurrentHashMap<>();
    private static final agent.messaging.PassiveReplyLedger PASSIVE_REPLIES = new agent.messaging.PassiveReplyLedger();

    private static Starter starter = null;
    private static GroupMessageHandler groupMessageHandler = null;
    private static ChannelMessageHandler channelMessageHandler = null;
    private static VoiceMessageHandler voiceMessageHandler = null;
    private static RichMediaHandler richMediaHandler = null;

    /** 富媒体处理器获取器（供事件层复用同一实例）。 */
    public static RichMediaHandler richMedia() {
        return richMediaHandler;
    }

    /** 频道处理器获取器。 */
    public static ChannelMessageHandler channelHandler() {
        return channelMessageHandler;
    }

    /** WebSocket 网关是否已完成鉴权（收到 READY 帧）。 */
    private static volatile boolean connectedReady = false;
    private static volatile boolean groupPanelsSyncPending = false;
    private static volatile Cancelable groupPanelsSyncRetry = null;
    /** 面板同步串行化：同一时刻只跑一次，期间的请求收敛成一次补跑。 */
    private static final AtomicBoolean GROUP_PANELS_SYNC_RUNNING = new AtomicBoolean(false);
    private static final AtomicBoolean GROUP_PANELS_SYNC_QUEUED = new AtomicBoolean(false);
    private static volatile Cancelable groupPanelsSyncThrottled = null;
    private static volatile long lastGroupPanelsSyncAt = 0L;

    private QClient() { }

    /** 获取 QQ Bot Starter 实例（供 Agent 群管理 API 使用）。 */
    public static Starter getStarter() {
        return starter;
    }

    /** QQ 是否已完成鉴权：contextManager 只在鉴权成功后才会被赋值。 */
    private static boolean isQqAuthenticated() {
        try {
            return starter.APPLICATION.INSTANCE.getContextManager() != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** QQ 是否已启动并完成鉴权，可用于判断现在发送消息是否会成功。 */
    public static boolean isReady() {
        return starter != null && isQqAuthenticated() && connectedReady;
    }

    /** 鉴权未完成时按秒重试面板同步，超过上限就放弃并告警。 */
    private static synchronized void scheduleGroupPanelsSyncRetry() {
        if (groupPanelsSyncRetry != null) return;
        final int[] attempts = {0};
        // submitTimer 的单位是 tick（20 tick = 1 秒）
        long retryTicks = GROUP_PANELS_SYNC_RETRY_MILLIS / 50L;
        groupPanelsSyncRetry = BotShared.getPlugin().submitTimer(retryTicks, retryTicks, () -> {
            if (!groupPanelsSyncPending) return;
            attempts[0]++;
            if (isQqAuthenticated()) {
                syncGroupPanels();
            } else if (attempts[0] >= GROUP_PANELS_SYNC_MAX_ATTEMPTS) {
                groupPanelsSyncPending = false;
                Cancelable r = groupPanelsSyncRetry;
                if (r != null) r.cancel();
                groupPanelsSyncRetry = null;
                BotShared.getPlugin().log_warning("面板同步: 等待 QQ 鉴权超时，已放弃本次同步");
            }
        });
    }

    /** 注册指令处理器，收到群消息后会自动分发。 */
    public static void registerCommand(BaseCommand command) {
        if (groupMessageHandler == null) throw new IllegalStateException("QQ client has not been launched");
        groupMessageHandler.registerCommand(command);
    }

    /** 注册指令处理器并关联扩展元数据。 */
    public static void registerCommand(Addon addon, BaseCommand command) {
        if (groupMessageHandler == null) throw new IllegalStateException("QQ client has not been launched");
        groupMessageHandler.registerCommand(command, addon.getName());
        // 将该扩展的命令信息注册到 AddonManager
        List<RegisteredCommand> addonCommands = new ArrayList<>();
        for (RegisteredCommand it : command.registeredCommands()) {
            addonCommands.add(new RegisteredCommand(it.getCommand(), it.getDescribe(), it.getOnlyAdmin(), addon.getName()));
        }
        AddonManager.register(addon, addonCommands);
    }

    /** QQ HTTP panel synchronization must never execute in the server tick thread. */
    public static void syncGroupPanels() {
        agent.HuHoBot plugin = BotShared.getPluginOrNull();
        if (plugin == null) return;
        try {
            plugin.submitAsync(QClient::syncGroupPanelsAsyncWorker);
        } catch (Throwable t) {
            plugin.log_warning("无法提交 QQ 指令面板后台同步：" + t.getMessage());
        }
    }

    private static void syncGroupPanelsAsyncWorker() {
        if (!GROUP_PANELS_SYNC_RUNNING.compareAndSet(false, true)) {
            GROUP_PANELS_SYNC_QUEUED.set(true);
            return;
        }
        try {
            long now = System.currentTimeMillis();
            long elapsed = now - lastGroupPanelsSyncAt;
            if (lastGroupPanelsSyncAt > 0L && elapsed < GROUP_PANELS_SYNC_MIN_INTERVAL_MS) {
                // 太频繁，排到最小间隔之后补跑
                GROUP_PANELS_SYNC_QUEUED.set(true);
                scheduleGroupPanelsSyncThrottle(GROUP_PANELS_SYNC_MIN_INTERVAL_MS - elapsed);
                return;
            }
            syncGroupPanelsOnce();
            lastGroupPanelsSyncAt = System.currentTimeMillis();
        } finally {
            GROUP_PANELS_SYNC_RUNNING.set(false);
        }
        if (GROUP_PANELS_SYNC_QUEUED.compareAndSet(true, false)) {
            scheduleGroupPanelsSyncThrottle(GROUP_PANELS_SYNC_MIN_INTERVAL_MS);
        }
    }

    /** 节流后的补跑；同时只会有一个待跑定时器。 */
    private static synchronized void scheduleGroupPanelsSyncThrottle(long delayMs) {
        if (groupPanelsSyncThrottled != null) return;
        groupPanelsSyncThrottled = BotShared.getPlugin().submitLater(Math.max(delayMs, 0L), () -> {
            groupPanelsSyncThrottled = null;
            syncGroupPanels();
        });
    }

    private static void syncGroupPanelsOnce() {
        if (starter == null || groupMessageHandler == null) {
            groupPanelsSyncPending = true;
            return;
        }
        // contextManager 只在 QQ 鉴权成功后才被赋值，提前访问必然 NPE。
        if (!isQqAuthenticated()) {
            groupPanelsSyncPending = true;
            scheduleGroupPanelsSyncRetry();
            return;
        }
        groupPanelsSyncPending = false;
        Cancelable r = groupPanelsSyncRetry;
        if (r != null) r.cancel();
        groupPanelsSyncRetry = null;
        agent.HuHoBot plugin = BotShared.getPlugin();
        MenuManager.syncGroupPanels(
            starter,
            plugin.getGroupOpenIdList(),
            groupMessageHandler.registeredCommands(),
            panelCustomCommands()
        );
    }

    /** 删掉并重建某个群的 QQ 指令面板（WebUI「重新同步本群面板」）。 */
    public static MenuManager.RebuildResult rebuildGroupPanel(String groupOpenId) {
        if (starter == null || groupMessageHandler == null || !isQqAuthenticated()) {
            return new MenuManager.RebuildResult(false, "QQ 机器人还没连上，连上后再试");
        }
        agent.HuHoBot plugin = BotShared.getPlugin();
        MenuManager.RebuildResult result = MenuManager.rebuildGroupPanel(
            starter,
            groupOpenId,
            plugin.getGroupOpenIdList(),
            groupMessageHandler.registeredCommands(),
            panelCustomCommands()
        );
        // 删掉旧面板后新建失败时，交给常规同步兜底补建，避免群里一直没有面板。
        if (!result.isOk()) syncGroupPanels();
        return result;
    }

    private static List<RegisteredCommand> panelCustomCommands() {
        List<RegisteredCommand> out = new ArrayList<>();
        for (agent.provider.CustomCommandDetail it : CustomCommandRegistry.snapshot()) {
            if (!it.getPushMenu()) continue;
            out.add(new RegisteredCommand(it.getKey(), "自定义命令", it.getPermission() > 0, null));
        }
        return out;
    }

    /** Optional SDK hook: absent in older qqpd-bot-java builds, so resolve it reflectively. */
    /**
     * access_token 定时预刷新：官方默认 7200 秒生命周期，临期前 60 秒内获取会得到新 token
     * 且旧 token 在这 60 秒内仍有效。SDK 的 Start0.getHeaders() 只在过期后才刷新（无余量），
     * 这里提前主动续期（每 6900 秒，留 300 秒余量），避免过期后集中失败重试造成链路抖动。
     */
    private static void startTokenRefresher(agent.HuHoBot plugin) {
        if (TOKEN_REFRESHER != null) {
            TOKEN_REFRESHER.cancel(false);
        }
        // 模拟网关下没有真实鉴权端点，跳过
        if (plugin != null && plugin.isQqMockGateway()) return;
        TOKEN_REFRESHER = TOKEN_REFRESHER_SCHED.scheduleWithFixedDelay(() -> {
            try {
                io.github.kloping.qqbot.Start0 start0 = starter.APPLICATION.INSTANCE
                    .getContextManager().getContextEntity(io.github.kloping.qqbot.Start0.class);
                if (start0 != null) {
                    start0.updateToken();
                    if (plugin != null) plugin.log_info("access_token 已按官方策略提前续期（每 115 分钟）");
                }
            } catch (Throwable t) {
                if (plugin != null) plugin.log_warning("access_token 预刷新失败（SDK 将在过期后自动重取）: " + t.getMessage());
            }
        }, 6900, 6900, java.util.concurrent.TimeUnit.SECONDS);
    }

    private static final java.util.concurrent.ScheduledExecutorService TOKEN_REFRESHER_SCHED =
        java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "HuHoBot-TokenRefresher");
            t.setDaemon(true);
            return t;
        });
    private static java.util.concurrent.ScheduledFuture<?> TOKEN_REFRESHER;

    private static void installSequenceAllocator(
            java.util.function.Function<GroupMessageEvent, Integer> allocator) {
        try {
            Class<?> type = Class.forName("io.github.kloping.qqbot.impl.message.v2.BaseGroupMessageEvent");
            java.lang.reflect.Method method = type.getMethod("setSequenceAllocator", java.util.function.BiFunction.class);
            java.util.function.BiFunction<GroupMessageEvent, Object, Object> fn = allocator == null ? null
                : (event, fallback) -> {
                    try {
                        Integer v = allocator.apply(event);
                        return v != null ? v : fallback;
                    } catch (Throwable t) {
                        return fallback;
                    }
                };
            // allocator.apply(event) 内部自行处理 fallback
            method.invoke(null, fn);
        } catch (Throwable ignored) { }
    }

    public static synchronized void launchClient(String appid, String secret, String logFilePattern) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        installSequenceAllocator(event -> {
            String group = event.getGroupOpenId() != null ? event.getGroupOpenId() : event.getGroupId();
            Pair<String, Integer> slot = PASSIVE_REPLIES.take(group,
                effectiveGroupPassiveLimit(group), event.getRawMessage().getId());
            if (slot != null) return slot.getSecond();
            throw new IllegalStateException("该群消息的被动回复窗口已过期或额度耗尽，请重新发送查询；不要重用 msg_seq");
        });
        boolean suppressConsoleOutput = plugin.shouldSuppressQqBotConsoleOutput();
        if (suppressConsoleOutput) QqBotConsoleOutputFilter.install();
        else QqBotConsoleOutputFilter.uninstall();

        // 新建 Starter 前释放旧 Starter 自己拥有的执行器，避免每次 reload 遗留三套线程池。
        if (starter != null) {
            try {
                starter.shutdown();
            } catch (Exception ignored) { }
        }
        try {
            groupMessageHandler = new GroupMessageHandler(plugin);
            connectedReady = false;
            starter = new Starter(appid, secret);
            if (plugin.isQqMockGateway()) {
                // 测试专用：连本地模拟网关（tests/qq-mock）。
                starter.getConfig().setWslink("ws://127.0.0.1:9001");
            }
            starter.getConfig().setCode(Intents.PUBLIC_INTENTS.and(Intents.GROUP_INTENTS));
            LoggerImpl.INSTANCE.setLogLevel(1);
            if (logFilePattern != null) LoggerImpl.INSTANCE.setOutFile(logFilePattern);
            starter.run();
            startTokenRefresher(plugin);
            agent.messaging.OutboundThrottle.setBotPerMinute(plugin.getBotActivePerMinute());
            if (plugin.isQqMockGateway()) {
                // SDK HTTP 客户端用 @HttpClient("{...Starter.net}") 值占位符：每次请求按路径
                // 从 contextManager 取 base，所以这里要同时更新实例字段与框架注册的实体。
                try {
                    java.lang.reflect.Field netField = starter.getClass().getField("net");
                    netField.set(starter, "https://127.0.0.1:8443/");
                } catch (Throwable ignored) { }
                try {
                    starter.APPLICATION.INSTANCE.getContextManager()
                        .append("https://127.0.0.1:8443/", "io.github.kloping.qqbot.Starter.net");
                } catch (Throwable t) {
                    plugin.log_warning("QQ 模拟网关 HTTP 实体更新失败：" + t.getMessage());
                }
                plugin.log_warning("QQ 模拟网关已启用：WS=ws://127.0.0.1:9001，HTTP=https://127.0.0.1:8443");
            }
            starter.registerListenerHost(groupMessageHandler);
            starter.registerListenerHost(new C2cMessageHandler(plugin));
            starter.registerListenerHost(new AgentInteractionListener());
            // 辅助处理器（非 ListenerHost）：由 Group/C2c 事件入口在解析富媒体/语音时调用
            voiceMessageHandler = new VoiceMessageHandler(plugin);
            richMediaHandler = new RichMediaHandler(plugin);
            starter.registerListenerHost(new ListenerHost() {
                @ListenerHost.EventReceiver
                public void onConnected(ConnectedEvent event) {
                    connectedReady = true;
                }
            });
            syncGroupPanels();
            // 加载本地昵称缓存
            NicknameManager.load();
            GroupDirectory.load();
            for (String openId : GroupDirectory.knownOpenIds()) {
                if (plugin.getGroupOpenIdList().contains(openId) && GroupDirectory.isStale(openId)) {
                    List<String> one = new ArrayList<>();
                    one.add(openId);
                    refreshGroupNames(one);
                }
            }
        } catch (Exception error) {
            if (suppressConsoleOutput) QqBotConsoleOutputFilter.uninstall();
            throw error;
        }
    }

    /** 将游戏聊天按配置格式发送到 bot.groups 中的 QQ 群。 */
    public static void broadcastGameMessage(String playerName, String message) {
        if (starter == null) return;
        agent.HuHoBot plugin = BotShared.getPlugin();
        agent.provider.ChatFormat format = plugin.getChatFormat();
        if (!format.getPostChat()) return;
        if (!message.startsWith(format.getStartWith())) return;

        String messageWithoutPrefix = message.startsWith(format.getStartWith())
            ? message.substring(format.getStartWith().length()) : message;
        agent.events.commands.SensitiveFilter.SensitiveAuditResult moderation = plugin.audit(messageWithoutPrefix);
        if (moderation.isBlocked()) {
            plugin.log_warning("已拦截玩家 " + playerName + " 的游戏→QQ违规消息（命中="
                + moderation.getMatchedWords().size() + " 条" + (moderation.getAiBlocked() ? "，AI复核" : "") + "）");
            plugin.sendPlayerWarning(playerName, "你的消息包含违规内容，未转发到 QQ 群。");
            return;
        }
        String filtered = moderation.getSanitized();

        // QQ markdown cannot render colour; strip it instead of leaking raw § codes.
        String plain = format.getStripColourCodes() ? agent.tools.McColours.strip(filtered) : filtered;

        // 检测 @昵称并转换为 QQ @格式 <qqbot-at-user id="openid" />（官方新格式，旧 <@id> 即将弃用）
        String processed = resolveAtMentions(plain);

        // 绑定：查找发送者是否绑定到某个 QQ 用户
        BindingLookupResult binding = findBindingByPlayerName(playerName);
        String qqSenderName = binding != null
            ? ("QQ".equals(binding.info.getQqDisplayNameMode()) ? binding.qqName : escapeMarkdown(playerName))
            : escapeMarkdown(playerName);

        String safeProcessed = processed.replace("_", "\\_");
        String content = plugin.applyPlaceholders(playerName,
            plugin.formatGameMessage(qqSenderName, safeProcessed));
        Markdown markdown = new Markdown().setContent(content);
        V2MsgData payload = new V2MsgData().setMsg_type(2).setMarkdown(markdown);
        new Thread(() -> {
            for (String groupId : plugin.getGroupOpenIdList()) {
                // 每群独立串行 lane，互不阻塞；拿到被动槽位即时转发（保聊天实时性），否则按主动节流
                agent.messaging.OutboundThrottle.submitAuto(groupId,
                    () -> {
                        attachPassive(payload, groupId, null);
                        return payload.getMsg_id() != null;
                    },
                    () -> {
                        try {
                            starter.getBot().groupBaseV2.send(groupId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
                        } catch (Exception e) {
                            plugin.log_error("向QQ群 " + groupId + " 转发游戏聊天失败: " + e.getMessage());
                        }
                    },
                    () -> plugin.log_warning("群 " + groupId + " 今日主动额度已达 1000 条上限，游戏聊天转发降级不发送"));
            }
        }).start();
    }

    /** 根据 Minecraft 玩家名查找绑定信息（绑定全局共享，无需逐群搜索）。 */
    private static BindingLookupResult findBindingByPlayerName(String playerName) {
        Map.Entry<String, BindingInfo> entry = CommandRepositories.getBindings().findByPlayerName(playerName);
        if (entry == null) return null;
        String qqName = entry.getValue().getQqUsername().isEmpty()
            ? (NicknameManager.getNickname(entry.getKey()) != null
                ? NicknameManager.getNickname(entry.getKey())
                : firstNicknameFor(entry.getKey()))
            : entry.getValue().getQqUsername();
        return new BindingLookupResult(entry.getValue(), qqName);
    }

    private static String firstNicknameFor(String openId) {
        for (Pair<String, String> p : NicknameManager.all()) {
            if (p.getSecond().equals(openId)) return p.getFirst();
        }
        return "QQ用户";
    }

    private static final class BindingLookupResult {
        final BindingInfo info;
        final String qqName;

        BindingLookupResult(BindingInfo info, String qqName) {
            this.info = info;
            this.qqName = qqName;
        }
    }

    /** 将消息中的 @昵称 转换为 QQ 官方新格式 &lt;qqbot-at-user id="openid" /&gt;（群场景用 member_openid）。 */
    private static String resolveAtMentions(String text) {
        String result = text;
        List<Pair<String, String>> allMembers = NicknameManager.all();
        if (!allMembers.isEmpty()) {
            List<Pair<String, String>> sorted = new ArrayList<>(allMembers);
            sorted.sort((a, b) -> Integer.compare(b.getFirst().length(), a.getFirst().length()));
            for (Pair<String, String> p : sorted) {
                String nickname = java.util.regex.Matcher.quoteReplacement(p.getFirst());
                Pattern pattern = Pattern.compile("@" + nickname + "(?=\\s|[，。！？、；：,.!?;:]|$)");
                result = pattern.matcher(result).replaceAll("<qqbot-at-user id=\"" + p.getSecond() + "\" />");
            }
        }
        // 匹配绑定的 MC 玩家名：@PlayerName 或 PlayerName → <@openid>（绑定全局共享）
        for (Map.Entry<String, BindingInfo> e : CommandRepositories.getBindings().allBindings().entrySet()) {
            for (String mcName : e.getValue().getPlayerNames()) {
                Pattern pattern = Pattern.compile("(?<![<a-zA-Z0-9])@?"
                    + java.util.regex.Matcher.quoteReplacement(mcName) + "(?![>a-zA-Z0-9])");
                result = pattern.matcher(result).replaceAll("<qqbot-at-user id=\"" + e.getKey() + "\" />");
            }
        }
        // 处理直接输入的 @openid：尝试转为昵称，找不到就去掉
        java.util.regex.Matcher m = Pattern.compile("@([0-9A-Fa-f]{20,})(?=\\s|$)").matcher(result);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String nick = NicknameManager.getNickname(m.group(1));
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(nick != null ? "@" + nick : ""));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** 按配置向所有 QQ 群发送玩家进服通知。 */
    public static void broadcastPlayerJoin(String playerName) {
        if (starter == null) return;
        agent.HuHoBot plugin = BotShared.getPlugin();
        if (!plugin.getPlayerEventFormat().getJoinEnabled()) return;
        agent.provider.PlayerEventFormat fmt = plugin.getPlayerEventFormat();
        agent.messaging.BroadcastAggregator.enqueue(plugin, "join",
            plugin.formatPlayerJoinMessage(escapeMarkdown(playerName)),
            fmt.getBroadcastAggregateWindowSeconds(), fmt.getBroadcastAggregateMaxLines());
    }

    /** 按配置向所有 QQ 群发送玩家退服通知。 */
    public static void broadcastPlayerQuit(String playerName) {
        if (starter == null) return;
        agent.HuHoBot plugin = BotShared.getPlugin();
        if (!plugin.getPlayerEventFormat().getQuitEnabled()) return;
        agent.provider.PlayerEventFormat fmt = plugin.getPlayerEventFormat();
        agent.messaging.BroadcastAggregator.enqueue(plugin, "quit",
            plugin.formatPlayerQuitMessage(escapeMarkdown(playerName)),
            fmt.getBroadcastAggregateWindowSeconds(), fmt.getBroadcastAggregateMaxLines());
    }

    /** 按配置向所有 QQ 群发送玩家死亡播报。 */
    public static void broadcastPlayerDeath(String playerName, String deathMessage,
                                            String killerName, String pluginDeathMessage) {
        if (starter == null) return;
        agent.HuHoBot plugin = BotShared.getPlugin();
        agent.provider.PlayerEventFormat format = plugin.getPlayerEventFormat();
        if (!format.getDeathEnabled()) return;
        String chosen = format.getUsePluginMessage() && pluginDeathMessage != null && !pluginDeathMessage.trim().isEmpty()
            ? agent.tools.McColours.strip(pluginDeathMessage) : deathMessage;
        String text = plugin.formatPlayerDeathMessage(
            escapeMarkdown(playerName),
            chosen != null ? escapeMarkdown(chosen) : null,
            killerName != null ? escapeMarkdown(killerName) : null
        );
        agent.messaging.BroadcastAggregator.enqueue(plugin, "death", text,
            format.getBroadcastAggregateWindowSeconds(), format.getBroadcastAggregateMaxLines());
    }

    public static void noteInbound(String groupOpenId, String msgId) {
        PASSIVE_REPLIES.note(groupOpenId, msgId);
    }

    private static Pair<String, Integer> takePassiveSlot(String groupOpenId, String messageId) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        if ("active".equals(plugin.getSendPolicy())) return null;
        return PASSIVE_REPLIES.take(groupOpenId, effectiveGroupPassiveLimit(groupOpenId), messageId);
    }

    /** 单聊被动槽位：官方单聊限额 4 次/60 分钟（群聊是 5 次，勿混用）。 */
    private static Pair<String, Integer> takeC2cPassiveSlot(String userOpenId) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        if ("active".equals(plugin.getSendPolicy())) return null;
        return PASSIVE_REPLIES.take(userOpenId, Math.max(1, plugin.getC2cPassiveReplyLimit()), null);
    }

    /**
     * 群被动有效限额：官方规则——每条群消息 60 分钟内可回复 5 次，
     * 机器人账号是该群群主或管理员时提升为 50 次。
     * 机器人身份通过 GroupBaseV2.getBotState 查询并缓存（10 分钟 TTL，查询失败用配置默认值）。
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, BotGroupState> BOT_GROUP_STATES =
        new java.util.concurrent.ConcurrentHashMap<>();
    private static final long BOT_STATE_TTL_MS = 10 * 60_000L;

    private static final class BotGroupState {
        final String memberRole;
        final Boolean allowProactiveMsg;
        final long fetchedAt;
        BotGroupState(String memberRole, Boolean allowProactiveMsg, long fetchedAt) {
            this.memberRole = memberRole;
            this.allowProactiveMsg = allowProactiveMsg;
            this.fetchedAt = fetchedAt;
        }
        boolean isAdminLike() {
            if (memberRole == null) return false;
            String r = memberRole.trim().toLowerCase(java.util.Locale.ROOT);
            return r.equals("owner") || r.equals("admin") || r.equals("administrator");
        }
    }

    private static BotGroupState fetchBotGroupState(String groupOpenId) {
        try {
            Object stateObj = starter.getBot().groupBaseV2.getBotState(groupOpenId);
            io.github.kloping.qqbot.entities.qqpd.v2.data.GroupBotState state =
                (io.github.kloping.qqbot.entities.qqpd.v2.data.GroupBotState) stateObj;
            if (state == null) return null;
            return new BotGroupState(state.getMemberRole(), state.getAllowProactiveMsg(), System.currentTimeMillis());
        } catch (Throwable t) {
            agent.HuHoBot plugin = BotShared.getPluginOrNull();
            if (plugin != null) plugin.log_warning("查询机器人群状态失败（按默认被动限额处理）: " + t.getMessage());
            return null;
        }
    }

    private static int effectiveGroupPassiveLimit(String groupOpenId) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        int base = Math.max(1, plugin.getGroupPassiveReplyLimit(groupOpenId));
        if (starter == null) return base;
        BotGroupState cached = BOT_GROUP_STATES.get(groupOpenId);
        long now = System.currentTimeMillis();
        if (cached == null || now - cached.fetchedAt > BOT_STATE_TTL_MS) {
            BotGroupState fetched = fetchBotGroupState(groupOpenId);
            if (fetched != null) {
                BOT_GROUP_STATES.put(groupOpenId, fetched);
                cached = fetched;
            }
        }
        if (cached != null && cached.isAdminLike()) {
            // 官方：机器人管理员身份时群被动可回复 50 次
            return Math.max(base, 50);
        }
        return base;
    }

    /**
     * 该群是否允许主动消息（群主在机器人设置页开启「允许发送主动消息」）。
     * 状态未知（未查询到）时返回 true，保持既有行为；明确 false 时主动消息一律失败，可直接跳过。
     */
    public static boolean isGroupProactiveAllowed(String groupOpenId) {
        if (starter == null) return true;
        BotGroupState cached = BOT_GROUP_STATES.get(groupOpenId);
        long now = System.currentTimeMillis();
        if (cached == null || now - cached.fetchedAt > BOT_STATE_TTL_MS) {
            BotGroupState fetched = fetchBotGroupState(groupOpenId);
            if (fetched != null) {
                BOT_GROUP_STATES.put(groupOpenId, fetched);
                cached = fetched;
            }
        }
        return cached == null || cached.allowProactiveMsg == null || cached.allowProactiveMsg;
    }

    /** Every QClient transport uses the same sequence ledger, including Agent cards. */
    private static void attachPassive(V2MsgData payload, String groupOpenId, String messageId) {
        payload.setMsg_id(null).setMsg_seq(null);
        Pair<String, Integer> slot = takePassiveSlot(groupOpenId, messageId);
        if (slot != null) payload.setMsg_id(slot.getFirst()).setMsg_seq(slot.getSecond());
    }

    public static void sendTextToGroup(String groupOpenId, String content) {
        if (starter == null) return;
        if (content.trim().isEmpty()) return;
        agent.HuHoBot plugin = BotShared.getPlugin();
        Markdown markdown = new Markdown().setContent(content);
        V2MsgData payload = new V2MsgData().setMsg_type(2).setMarkdown(markdown);
        // 被动优先：节省每天 1000 条主动消息额度；超时/超量自动转主动
        Pair<String, Integer> passive = !"active".equals(plugin.getSendPolicy())
            ? takePassiveSlot(groupOpenId, null) : null;
        if (passive != null) {
            payload.setMsg_id(passive.getFirst()).setMsg_seq(passive.getSecond());
        }
        // 官方频控：同群串行 + 主动消息随机延迟/冷却 + 每日 1000 条/群 + Bot 级分钟窗口
        agent.messaging.OutboundThrottle.submit(groupOpenId, passive != null, () -> {
            boolean delivered = false;
            try {
                try {
                    starter.getBot().groupBaseV2.send(groupOpenId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
                    delivered = true;
                } catch (Exception first) {
                    // 发送失败自动重试一次（网络抖动/瞬时限频常见，第二次通常能成功）
                    Thread.sleep(500);
                    starter.getBot().groupBaseV2.send(groupOpenId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
                }
            } catch (Exception e) {
                if (passive != null) {
                    // 被动通道失败（窗口过期/seq 冲突）→ 回退一次主动发送（走节流，占用主动额度）
                    boolean queued = agent.messaging.OutboundThrottle.submit(groupOpenId, false, () -> {
                        try {
                            V2MsgData activePayload = new V2MsgData().setMsg_type(2).setMarkdown(markdown);
                            starter.getBot().groupBaseV2.send(groupOpenId, JSON.toJSONString(activePayload), Channel.SEND_MESSAGE_HEADERS);
                        } catch (Throwable t) {
                            plugin.log_error("向QQ群 " + groupOpenId + " 发送消息失败: " + t.getMessage());
                        }
                    });
                    if (queued) {
                        delivered = true;
                        plugin.log_warning("被动回复失败已回退主动发送: " + e.getMessage());
                    } else {
                        plugin.log_warning("被动回复失败且主动额度已耗尽，本条降级放弃: " + e.getMessage());
                    }
                } else {
                    plugin.log_error("向QQ群 " + groupOpenId + " 发送消息失败: " + e.getMessage());
                }
                if (delivered) {
                    GROUP_SEND_FAILURES.remove(groupOpenId);
                } else {
                    // 连续多次投递失败视为群不可达（已解散/机器人被移出），自动移出 bot.groups
                    Integer prev = GROUP_SEND_FAILURES.get(groupOpenId);
                    int fails = prev == null ? 1 : prev + 1;
                    GROUP_SEND_FAILURES.put(groupOpenId, fails);
                    if (fails >= 5) {
                        GROUP_SEND_FAILURES.remove(groupOpenId);
                        if (plugin.removeGroupOpenId(groupOpenId)) {
                            plugin.log_error("群 " + groupOpenId + " 连续 " + fails
                                + " 次发送失败，已自动从 bot.groups 移除；如需恢复请重新添加该群");
                        }
                    }
                }
            }
        });
    }

    /**
     * 发送单聊（C2C）文本消息。
     *
     * 单聊频控：60 分钟最多 4 条被动回复、每月每用户 4 条主动消息，
     * 因此同样走被动优先策略（takePassiveSlot），失败回退一次主动发送。
     */
    public static void sendTextToC2c(String userOpenId, String content) {
        sendTextToC2c(userOpenId, content, null);
    }

    /**
     * 单聊发送，可携带官方 suggest_prompt 自动建议（20261218 新增）：
     * 最多 3 条、每条最多 20 个汉字，超出部分静默丢弃。
     */
    public static void sendTextToC2c(String userOpenId, String content, java.util.List<String> suggestions) {
        if (starter == null) return;
        if (userOpenId == null || userOpenId.trim().isEmpty()) return;
        if (content == null || content.trim().isEmpty()) return;
        agent.HuHoBot plugin = BotShared.getPlugin();
        Markdown markdown = new Markdown().setContent(content);
        java.util.List<String> clean = sanitizeSuggestions(suggestions);
        V2MsgData payload;
        if (clean != null) {
            agent.messaging.C2cMsgData withSuggestions = new agent.messaging.C2cMsgData();
            withSuggestions.setSuggest_prompt(clean);
            payload = withSuggestions.setMsg_type(2).setMarkdown(markdown);
        } else {
            payload = new V2MsgData().setMsg_type(2).setMarkdown(markdown);
        }
        // 被动优先：官方单聊被动 60 分钟内每条消息最多回复 4 次（区别于群聊 5 次），
        // 超量自动回退主动发送（官方：单关系 20/qpm、每日 1000 条/用户，用户可关闭「允许主动发送」）
        Pair<String, Integer> passive = !"active".equals(plugin.getSendPolicy())
            ? takeC2cPassiveSlot(userOpenId) : null;
        if (passive != null) {
            payload.setMsg_id(passive.getFirst()).setMsg_seq(passive.getSecond());
        }
        // 官方频控：单用户串行 + 主动随机延迟/冷却 3s + 每日 1000 条/用户 + Bot 级分钟窗口
        agent.messaging.OutboundThrottle.submit(userOpenId, passive != null, () -> {
            boolean delivered = false;
            try {
                try {
                    starter.getBot().userBaseV2.send(userOpenId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
                    delivered = true;
                } catch (Exception first) {
                    // 发送失败自动重试一次（网络抖动/瞬时限频常见）
                    Thread.sleep(500);
                    starter.getBot().userBaseV2.send(userOpenId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
                    delivered = true;
                }
            } catch (Exception e) {
                if (passive != null) {
                    // 被动通道失败（窗口过期/seq 冲突）→ 回退一次主动发送（走节流，占用主动额度）
                    boolean queued = agent.messaging.OutboundThrottle.submit(userOpenId, false, () -> {
                        try {
                            V2MsgData activePayload = new V2MsgData().setMsg_type(2).setMarkdown(markdown);
                            starter.getBot().userBaseV2.send(userOpenId, JSON.toJSONString(activePayload), Channel.SEND_MESSAGE_HEADERS);
                        } catch (Throwable t) {
                            plugin.log_error("向QQ用户 " + userOpenId + " 发送单聊消息失败: " + t.getMessage());
                        }
                    });
                    if (queued) {
                        delivered = true;
                        plugin.log_warning("单聊被动回复失败已回退主动发送: " + e.getMessage());
                    } else {
                        plugin.log_warning("单聊被动回复失败且主动额度已耗尽，本条降级放弃: " + e.getMessage());
                    }
                } else {
                    plugin.log_error("向QQ用户 " + userOpenId + " 发送单聊消息失败: " + e.getMessage());
                }
            }
        });
    }

    /**
     * 互动召回消息（官方能力）：用户主动与机器人对话后，未来 30 天内可下发，
     * 周期分别为当天/1-3天/3-7天/7-30天，每周期各一条，以 is_wakeup 声明使用该能力。
     * 属主动消息：走节流与每日额度；用户关闭「允许主动发送」时会发送失败（硬性阻断）。
     */
    public static void sendC2cWakeup(String userOpenId, String content) {
        if (starter == null) return;
        if (userOpenId == null || userOpenId.trim().isEmpty()) return;
        if (content == null || content.trim().isEmpty()) return;
        agent.HuHoBot plugin = BotShared.getPlugin();
        Markdown markdown = new Markdown().setContent(content);
        agent.messaging.C2cMsgData payload = new agent.messaging.C2cMsgData();
        payload.setIs_wakeup(true);
        payload.setMsg_type(2).setMarkdown(markdown);
        String payloadJson = JSON.toJSONString(payload);
        boolean queued = agent.messaging.OutboundThrottle.submit(userOpenId.trim(), false, () -> {
            try {
                starter.getBot().userBaseV2.send(userOpenId.trim(), payloadJson, Channel.SEND_MESSAGE_HEADERS);
            } catch (Exception e) {
                plugin.log_warning("互动召回消息发送失败（可能未到周期/用户关闭主动消息/30天窗口外）: " + e.getMessage());
            }
        }, () -> plugin.log_warning("用户 " + userOpenId + " 今日主动额度已耗尽，互动召回降级不发送"));
        if (!queued) {
            plugin.log_warning("互动召回未发送：每日主动额度已耗尽");
        }
    }

    /** 官方 suggest_prompt 约束：单条消息最多 3 条建议，每条最多 20 个汉字。 */
    private static java.util.List<String> sanitizeSuggestions(java.util.List<String> suggestions) {
        if (suggestions == null || suggestions.isEmpty()) return null;
        java.util.List<String> out = new ArrayList<>();
        for (String raw : suggestions) {
            if (raw == null) continue;
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.length() > 20) trimmed = trimmed.substring(0, 20);
            if (!out.contains(trimmed)) out.add(trimmed);
            if (out.size() >= 3) break;
        }
        return out.isEmpty() ? null : out;
    }

    public static void sendTextToGroups(String content, String action) {
        if (starter == null) return;
        if (content.trim().isEmpty()) return;
        agent.HuHoBot plugin = BotShared.getPlugin();
        Markdown markdown = new Markdown().setContent(content);
        V2MsgData payload = new V2MsgData().setMsg_type(2).setMarkdown(markdown);
        new Thread(() -> {
            for (String groupId : plugin.getGroupOpenIdList()) {
                // 每群独立串行 lane，互不阻塞；拿到被动槽位按被动节奏，否则按主动节流+每日额度
                agent.messaging.OutboundThrottle.submitAuto(groupId,
                    () -> {
                        attachPassive(payload, groupId, null);
                        return payload.getMsg_id() != null;
                    },
                    () -> {
                        try {
                            try {
                                starter.getBot().groupBaseV2.send(groupId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
                            } catch (Exception first) {
                                Thread.sleep(500);
                                starter.getBot().groupBaseV2.send(groupId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
                            }
                        } catch (Exception e) {
                            plugin.log_error("向QQ群 " + groupId + " " + action + "失败（已重试1次）: " + e.getMessage());
                        }
                    },
                    () -> plugin.log_warning("群 " + groupId + " 今日主动额度已达 1000 条上限，" + action + "降级不发送"));
            }
        }).start();
    }

    /** 向 bot.groups 中配置的所有 QQ 群发送自定义 Markdown。 */
    public static void sendMarkdown(String markdownContent) {
        sendMarkdown(markdownContent, null);
    }

    /** 向 bot.groups 中配置的所有 QQ 群发送自定义 Markdown。 */
    public static void sendMarkdown(String markdownContent, Keyboard keyboard) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        if (starter == null) {
            plugin.log_warning("QQ 机器人未启动，无法发送 Markdown");
            return;
        }
        Markdown markdown = new Markdown().setContent(markdownContent);
        // 官方要求：传了 markdown 后 content 必须为空，否则服务端按纯文本处理并丢弃 keyboard
        V2MsgData payload = new V2MsgData().setMsg_type(2).setMarkdown(markdown);
        if (keyboard != null) {
            markdown.setKeyboard(keyboard);
            payload.setKeyboard(keyboard);
        }
        for (String groupId : plugin.getGroupOpenIdList()) {
            try {
                attachPassive(payload, groupId, null);
                V2Result result = starter.getBot().groupBaseV2.send(groupId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
                scheduleKeyboardRecall(groupId, keyboard, result);
            } catch (Exception e) {
                plugin.log_error("向QQ群 " + groupId + " 发送 Markdown 失败: " + e.getMessage());
            }
        }
    }

    /** 向指定 QQ 群发送自定义 Markdown，返回消息 ID。 */
    public static String sendMarkdownToGroup(String groupOpenId, String markdownContent) {
        return sendMarkdownToGroup(groupOpenId, markdownContent, null);
    }

    /** 向指定 QQ 群发送自定义 Markdown，返回消息 ID。 */
    public static String sendMarkdownToGroup(String groupOpenId, String markdownContent, Keyboard keyboard) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        if (starter == null) {
            plugin.log_warning("QQ 机器人未启动，无法发送 Markdown");
            return null;
        }
        if (markdownContent.trim().isEmpty()) return null;

        Markdown markdown = new Markdown().setContent(markdownContent);
        V2MsgData payload = new V2MsgData().setMsg_type(2).setMarkdown(markdown);
        if (keyboard != null) {
            markdown.setKeyboard(keyboard);
            payload.setKeyboard(keyboard);
        }
        try {
            attachPassive(payload, groupOpenId, null);
            V2Result result = starter.getBot().groupBaseV2.send(groupOpenId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
            scheduleKeyboardRecall(groupOpenId, keyboard, result);
            return result != null ? result.getId() : null;
        } catch (Exception error) {
            plugin.log_error("向QQ群 " + groupOpenId + " 发送 Markdown 失败: " + error.getMessage());
            return null;
        }
    }

    /**
     * 富媒体二进制直传（官方 v2「直接上传二进制数据」通道，≤5MB）。
     * file_data 以 base64 放入 JSON（实测有效；multipart 表单会被 40093006 拒绝）。
     * 两步法：先 srv_send_msg=false 拿 file_info，再 msg_type=7 被动发送（不占主动额度）。
     *
     * @param fileType 1=图片 2=视频 3=语音
     * @return 发送成功 true
     */
    public static boolean sendGroupMediaBinary(String groupOpenId, int fileType, String fileName, byte[] data) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        if (starter == null || !connectedReady) {
            plugin.log_warning("QQ 机器人未就绪，二进制直传失败");
            return false;
        }
        if (data == null || data.length == 0) return false;
        if (data.length > 5 * 1024 * 1024) {
            plugin.log_warning("二进制直传超 5MB（" + data.length + "B），官方要求改用分片/URL 上传");
            return false;
        }
        try {
            JSONObject upload = new JSONObject();
            upload.put("file_type", fileType);
            upload.put("file_name", fileName);
            upload.put("file_data", java.util.Base64.getEncoder().encodeToString(data));
            upload.put("srv_send_msg", false);
            V2Result uploaded = starter.getBot().groupBaseV2.sendFile(groupOpenId, JSON.toJSONString(upload), Channel.SEND_MESSAGE_HEADERS);
            String fileInfo = uploaded != null ? uploaded.getFile_info() : null;
            if (fileInfo == null || fileInfo.trim().isEmpty()) {
                plugin.log_warning("二进制直传未返回 file_info（file_type=" + fileType + "）");
                return false;
            }
            V2MsgData payload = new V2MsgData().setMsg_type(7)
                .setMedia(new V2MsgData.Media(fileInfo));
            Pair<String, Integer> passive = !"active".equals(plugin.getSendPolicy())
                ? takePassiveSlot(groupOpenId, null) : null;
            if (passive != null) {
                payload.setMsg_id(passive.getFirst()).setMsg_seq(passive.getSecond());
            }
            starter.getBot().groupBaseV2.send(groupOpenId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
            plugin.log_info("二进制直传成功: " + fileName + " (" + data.length + "B, file_type=" + fileType + ")");
            return true;
        } catch (Exception error) {
            plugin.log_error("二进制直传失败(" + fileName + "): " + error.getMessage());
            return false;
        }
    }

    /**
     * TTS 语音发送：QQ 富媒体 file_type=3（语音），url 需公网可拉取。
     * 注意：官方要求语音为 silk 格式；wav/mp3 在部分平台环境可用，若被拒请配置 silk 转码。
     */
    public static boolean sendGroupVoice(String groupOpenId, String url) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        if (starter == null || !connectedReady) {
            plugin.log_warning("QQ 机器人未就绪，语音发送失败");
            return false;
        }
        if (url.trim().isEmpty()) return false;
        // 官方规则：srv_send_msg=true 会直接发送并占用主动消息额度（群聊单关系 20/qpm、每日 1000 条/群）。
        // 两步法：先上传（srv_send_msg=false）拿 file_info，再以 msg_type=7 带 msg_id 被动发送——不占主动额度。
        try {
            JSONObject upload = new JSONObject();
            upload.put("file_type", 3);
            upload.put("url", url);
            upload.put("srv_send_msg", false);
            V2Result uploaded = starter.getBot().groupBaseV2.sendFile(groupOpenId, JSON.toJSONString(upload), Channel.SEND_MESSAGE_HEADERS);
            String fileInfo = uploaded != null ? uploaded.getFile_info() : null;
            if (fileInfo != null && !fileInfo.trim().isEmpty()) {
                V2MsgData payload = new V2MsgData().setMsg_type(7)
                    .setMedia(new V2MsgData.Media(fileInfo));
                Pair<String, Integer> passive = !"active".equals(plugin.getSendPolicy())
                    ? takePassiveSlot(groupOpenId, null) : null;
                if (passive != null) {
                    payload.setMsg_id(passive.getFirst()).setMsg_seq(passive.getSecond());
                }
                starter.getBot().groupBaseV2.send(groupOpenId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
                return true;
            }
            plugin.log_warning("语音上传未返回 file_info，回退一步法直接发送");
        } catch (Exception error) {
            plugin.log_warning("语音两步法失败，回退一步法: " + error.getMessage());
        }
        // 回退：一步法（srv_send_msg=true，占用主动消息额度）
        try {
            JSONObject body = new JSONObject();
            body.put("file_type", 3);
            body.put("url", url);
            body.put("srv_send_msg", true);
            starter.getBot().groupBaseV2.sendFile(groupOpenId, JSON.toJSONString(body), Channel.SEND_MESSAGE_HEADERS);
            return true;
        } catch (Exception error) {
            plugin.log_error("发送语音到QQ群 " + groupOpenId + " 失败: " + error.getMessage()
                + "；请确认 tts.public-base-url 公网可达，且音频为 QQ 支持的语音格式");
            return false;
        }
    }

    /**
     * 发送 V2 消息并在 msg_seq 去重（40054005）时自动 seq+1 重试（最多 3 次）。
     * 场景：同一消息的多条被动回复（语音+文本等）在并发下 seq 分配与 QQ 侧计数错位。
     */
    private static boolean sendWithSeqRetry(String groupId, V2MsgData payload) {
        int maxAttempts = 3;
        for (int attempt = 0; attempt < maxAttempts; attempt++) {
            try {
                starter.getBot().groupBaseV2.send(groupId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
                return true;
            } catch (Exception error) {
                String msg = error.getMessage() == null ? "" : error.getMessage();
                Integer seq = payload.getMsg_seq();
                if (msg.contains("40054005") && seq != null && attempt < maxAttempts - 1) {
                    payload.setMsg_seq(seq + 1);
                    BotShared.getPlugin().log_info("msg_seq=" + seq + " 被去重，尝试 seq=" + (seq + 1));
                    continue;
                }
                throw error;
            }
        }
        return false;
    }

    /** 回复指定群消息并发送普通文本。 */
    public static boolean replyText(GroupMessageEvent event, String text) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        if (starter == null) {
            plugin.log_warning("QQ 机器人未启动，无法回复文本");
            return false;
        }
        if (text.trim().isEmpty()) return false;
        String groupId = event.getGroupOpenId() != null ? event.getGroupOpenId() : event.getGroupId();
        String messageId = event.getRawMessage().getId() == null ? "" : event.getRawMessage().getId();
        V2MsgData payload = looksLikeMarkdown(text)
            ? new V2MsgData().setMsg_type(2).setMarkdown(new Markdown().setContent(text))
            : new V2MsgData().setContent(text);
        attachPassive(payload, groupId, messageId);
        try {
            return sendWithSeqRetry(groupId, payload);
        } catch (Exception error) {
            // markdown 可能被风控（未过审内容含链接等），回退纯文本重发
            if (payload.getMsg_type() != null && payload.getMsg_type() == 2) {
                try {
                    V2MsgData plain = new V2MsgData().setContent(text);
                    attachPassive(plain, groupId, messageId);
                    return sendWithSeqRetry(groupId, plain);
                } catch (Exception e2) {
                    plugin.log_error("回复文本失败(markdown+纯文本回退): " + e2.getMessage());
                    return false;
                }
            }
            plugin.log_error("回复文本失败: " + error.getMessage());
            return false;
        }
    }

    /** 使用消息快照字段回复普通文本。 */
    public static boolean replyText(String groupOpenId, String messageId, int messageSequence, String text) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        if (starter == null) {
            plugin.log_warning("QQ 机器人未启动，无法回复文本");
            return false;
        }
        if (text.trim().isEmpty()) return false;
        V2MsgData payload = looksLikeMarkdown(text)
            ? new V2MsgData().setMsg_type(2).setMarkdown(new Markdown().setContent(text))
            : new V2MsgData().setContent(text);
        attachPassive(payload, groupOpenId, messageId);
        try {
            return sendWithSeqRetry(groupOpenId, payload);
        } catch (Exception error) {
            if (payload.getMsg_type() != null && payload.getMsg_type() == 2) {
                try {
                    V2MsgData plain = new V2MsgData().setContent(text);
                    attachPassive(plain, groupOpenId, messageId);
                    return sendWithSeqRetry(groupOpenId, plain);
                } catch (Exception e2) {
                    plugin.log_error("回复文本失败(markdown+纯文本回退): " + e2.getMessage());
                    return false;
                }
            }
            plugin.log_error("回复文本失败: " + error.getMessage());
            return false;
        }
    }

    /** 是否像 Markdown：含标题/列表/表格/代码块/粗体等典型语法才走 md 通道，避免普通句子误用。 */
    private static boolean looksLikeMarkdown(String text) {
        if (text == null) return false;
        return text.contains("\n#") || text.startsWith("#") || text.contains("\n- ")
            || text.contains("\n* ") || text.contains("\n1. ") || text.contains("**")
            || text.contains("```") || text.contains("|") && text.contains("\n|")
            || text.contains("## ");
    }

    /** 使用消息快照字段回复 Markdown。 */
    public static boolean replyMarkdown(String groupOpenId, String messageId, int messageSequence,
                                        String markdownContent, Keyboard keyboard) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        if (starter == null) {
            plugin.log_warning("QQ 机器人未启动，无法回复 Markdown");
            return false;
        }
        if (markdownContent.trim().isEmpty()) return false;
        Markdown markdown = new Markdown().setContent(markdownContent);
        if (keyboard != null) markdown.setKeyboard(keyboard);
        // 官方要求：传了 markdown 后 content 必须为空，否则服务端按纯文本处理并丢弃 keyboard
        V2MsgData payload = new V2MsgData().setMsg_type(2).setMarkdown(markdown);
        attachPassive(payload, groupOpenId, messageId);
        if (keyboard != null) payload.setKeyboard(keyboard);
        try {
            V2Result result = starter.getBot().groupBaseV2.send(groupOpenId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
            scheduleKeyboardRecall(groupOpenId, keyboard, result);
            return true;
        } catch (Exception error) {
            plugin.log_error("回复 Markdown 失败: " + error.getMessage());
            return false;
        }
    }

    /** 回复指定群消息并发送自定义 Markdown（带键盘时 30 秒自动撤回）。 */
    public static boolean replyMarkdown(GroupMessageEvent event, String markdownContent, Keyboard keyboard) {
        return replyMarkdown(event, markdownContent, keyboard, true);
    }

    /** 回复帮助等需要长期保留的键盘消息：不安排自动撤回。 */
    public static boolean replyMarkdownPersistent(GroupMessageEvent event, String markdownContent, Keyboard keyboard) {
        return replyMarkdown(event, markdownContent, keyboard, false);
    }

    private static boolean replyMarkdown(GroupMessageEvent event, String markdownContent,
                                         Keyboard keyboard, boolean autoRecall) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        if (starter == null) {
            plugin.log_warning("QQ 机器人未启动，无法回复 Markdown");
            return false;
        }
        if (markdownContent.trim().isEmpty()) return false;
        Markdown markdown = new Markdown().setContent(markdownContent);
        if (keyboard != null) markdown.setKeyboard(keyboard);
        V2MsgData payload = new V2MsgData().setMsg_type(2).setMarkdown(markdown);
        attachPassive(payload, event.getGroupOpenId() != null ? event.getGroupOpenId() : event.getGroupId(),
            event.getRawMessage().getId());
        if (keyboard != null) payload.setKeyboard(keyboard);
        try {
            String groupId = event.getGroupOpenId() != null ? event.getGroupOpenId() : event.getGroupId();
            V2Result result = starter.getBot().groupBaseV2.send(groupId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
            if (autoRecall) scheduleKeyboardRecall(groupId, keyboard, result);
            return true;
        } catch (Exception error) {
            plugin.log_error("回复 Markdown 失败: " + error.getMessage());
            return false;
        }
    }

    /** 键盘消息发送后统一安排 30 秒自动撤回。 */
    private static void scheduleKeyboardRecall(String groupOpenId, Keyboard keyboard, V2Result result) {
        if (keyboard == null) return;
        if (result == null || result.getId() == null || result.getId().trim().isEmpty()) return;
        String messageId = result.getId();
        ScheduledFuture<?> future = RECALL_SCHEDULER.schedule(() -> {
            PENDING_RECALLS.remove(messageId);
            recallMessageNow(groupOpenId, messageId);
        }, KEYBOARD_RECALL_DELAY_SECONDS, TimeUnit.SECONDS);
        ScheduledFuture<?> prev = PENDING_RECALLS.put(messageId, future);
        if (prev != null) prev.cancel(false);
    }

    /**
     * 单聊消息撤回（官方 DELETE /v2/users/{openid}/messages/{message_id}）。
     * 与群撤回不同：单聊撤回机器人自己发出的消息不需要管理员身份。
     */
    public static void recallC2cMessage(String userOpenId, String messageId) {
        if (userOpenId == null || userOpenId.trim().isEmpty()) return;
        if (messageId == null || messageId.trim().isEmpty()) return;
        if (starter == null) return;
        new Thread(() -> {
            agent.HuHoBot plugin = BotShared.getPlugin();
            try {
                Starter current = getStarter();
                if (current == null) return;
                String error = agent.ai.GroupManagementApi.recallC2cMessage(current, userOpenId, messageId);
                if (error != null) plugin.log_warning("撤回单聊消息失败：" + error);
            } catch (Throwable t) {
                plugin.log_warning("撤回单聊消息异常：" + t.getMessage());
            }
        }).start();
    }

    /**
     * 单聊主动消息授权状态（C2C_MSG_RECEIVE=开启 / C2C_MSG_REJECT=关闭）。
     * 官方规则：用户在资料卡关闭主动消息后，主动消息一律发送失败——
     * 记录状态避免向已拒绝用户浪费主动消息额度。
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, Boolean> C2C_PUSH_OPT_IN =
        new java.util.concurrent.ConcurrentHashMap<>();

    public static void noteC2cPushOptIn(String userOpenId, boolean optedIn) {
        if (userOpenId == null || userOpenId.trim().isEmpty()) return;
        C2C_PUSH_OPT_IN.put(userOpenId, optedIn);
    }

    /** 该用户是否已明确开启主动消息推送；未知返回 true（保持既有行为）。 */
    public static boolean isC2cPushOptedIn(String userOpenId) {
        Boolean v = C2C_PUSH_OPT_IN.get(userOpenId);
        return v == null || v;
    }

    /** 立即撤回消息，并取消已安排的自动撤回。 */
    public static void recallMessage(String groupOpenId, String messageId) {
        if (messageId.trim().isEmpty()) return;
        ScheduledFuture<?> f = PENDING_RECALLS.remove(messageId);
        if (f != null) f.cancel(false);
        if (starter == null) return;
        new Thread(() -> recallMessageNow(groupOpenId, messageId)).start();
    }

    private static void recallMessageNow(String groupOpenId, String messageId) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        try {
            Starter current = getStarter();
            if (current == null) {
                plugin.log_warning("QQ SDK 未就绪，无法撤回已缓存的入站消息");
                return;
            }
            String error = GroupManagementApi.recallMessage(current, groupOpenId, messageId);
            if (error != null) {
                // 官方错误码分类：40064004=超2分钟不可撤回；40064xxx 其余=操作频繁/权限关闭/已撤回
                if (error.contains("40064004")) {
                    plugin.log_warning("撤回失败：消息发送已超过 2 分钟，不可撤回（40064004），不再重试");
                } else if (error.contains("40064")) {
                    plugin.log_warning("撤回失败：" + error + "（操作频繁/无权限/已被撤回，均不可重试）");
                } else {
                    plugin.log_warning("撤回QQ群消息失败：" + error + "（机器人需为群管理员，消息不能超过2分钟）");
                }
            }
        } catch (Exception error) {
            plugin.log_warning("撤回QQ群消息异常：" + error.getMessage());
        }
    }

    /** Called by moderation after the inbound event supplied the ID; the operator never has to copy it. */
    public static void autoRecallInbound(String groupOpenId, String messageId, String reason) {
        if (groupOpenId.trim().isEmpty() || messageId.trim().isEmpty()) return;
        agent.HuHoBot shared = BotShared.getPluginOrNull();
        if (shared == null || !shared.isModerationAutoRecallEnabled()) return;
        new Thread(() -> {
            try {
                Starter starter0 = getStarter();
                if (starter0 == null) return;
                String error = GroupManagementApi.recallMessage(starter0, groupOpenId, messageId);
                agent.HuHoBot p = BotShared.getPluginOrNull();
                if (p == null) return;
                if (error != null) p.log_warning("自动撤回失败（" + reason + "）：" + error);
                else p.log_info("已自动撤回群消息（原因：" + reason + "）");
            } catch (Throwable t) {
                agent.HuHoBot p = BotShared.getPluginOrNull();
                if (p != null) p.log_warning("自动撤回异常（" + reason + "）：" + t.getMessage());
            }
        }).start();
    }

    /** Reply with a real @ of the event sender; the inbound msg_id is taken from the event itself. */
    public static boolean replyModerationWarning(GroupMessageEvent event, String text) {
        if (starter == null) return false;
        agent.HuHoBot plugin = BotShared.getPlugin();
        String groupId = event.getGroupOpenId() != null ? event.getGroupOpenId() : event.getGroupId();
        String member = event.getSender() != null && event.getSender().getOpenid() != null
            ? event.getSender().getOpenid()
            : (event.getSender() != null ? event.getSender().getId() : null);
        if (member == null) return false;
        V2MsgData payload = new V2MsgData().setContent("<qqbot-at-user id=\"" + member + "\" /> " + text);
        attachPassive(payload, groupId, event.getRawMessage().getId());
        try {
            starter.getBot().groupBaseV2.send(groupId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
            return true;
        } catch (Exception error) {
            plugin.log_warning("发送违禁词提醒失败：" + error.getMessage());
            return false;
        }
    }

    /** 回复指定群消息，同时发送文本和网络图片。 */
    public static boolean replyWithImg(GroupMessageEvent event, String text, String imgUrl) {
        agent.HuHoBot plugin = BotShared.getPlugin();
        if (starter == null) {
            plugin.log_warning("QQ 机器人未启动，无法回复图片消息");
            return false;
        }
        if (imgUrl.trim().isEmpty()) {
            plugin.log_warning("图片 URL 为空，无法回复图片消息");
            return false;
        }
        MessageChain message = new MessageChain();
        if (text != null && !text.trim().isEmpty()) message.text(text);
        message.image(imgUrl);
        try {
            event.sendMessage(message);
            return true;
        } catch (Exception error) {
            plugin.log_error("回复图片消息失败: " + error.getMessage());
            return false;
        }
    }

    /** /at 命令专用：以 markdown 格式发送 @消息到 QQ 群，跳过 startWith 前缀检查。 */
    public static void sendAtToGroups(String playerName, String message) {
        if (starter == null) return;
        agent.HuHoBot plugin = BotShared.getPlugin();
        agent.provider.ChatFormat format = plugin.getChatFormat();
        if (!format.getPostChat()) return;
        agent.events.commands.SensitiveFilter.SensitiveAuditResult moderation = plugin.audit(message);
        if (moderation.isBlocked()) {
            plugin.log_warning("已拦截玩家 " + playerName + " 的 /at 违规消息（命中="
                + moderation.getMatchedWords().size() + " 条）");
            plugin.sendPlayerWarning(playerName, "你的消息包含违规内容，未发送到 QQ 群。");
            return;
        }
        String filtered = moderation.getSanitized();
        // markdown 下需转义玩家名中的 _ 等特殊字符，避免被识别为斜体
        String safeName = escapeMarkdown(playerName);
        String content = plugin.applyPlaceholders(playerName, plugin.formatGameMessage(safeName, filtered));
        Markdown markdown = new Markdown().setContent(content);
        V2MsgData payload = new V2MsgData().setMsg_type(2).setMarkdown(markdown);
        for (String groupId : plugin.getGroupOpenIdList()) {
            try {
                starter.getBot().groupBaseV2.send(groupId, JSON.toJSONString(payload), Channel.SEND_MESSAGE_HEADERS);
            } catch (Exception e) {
                plugin.log_error("向QQ群 " + groupId + " 转发@消息失败: " + e.getMessage());
            }
        }
    }

    /** 刷新已配置群的群名称缓存（供 WebUI 展示）。 */
    public static boolean refreshGroupNames(List<String> groupOpenIds) {
        if (starter == null) {
            BotShared.getPlugin().log_warning("群名刷新失败：QQ 机器人尚未启动");
            return false;
        }
        Starter current = starter;
        agent.HuHoBot plugin = BotShared.getPlugin();
        long now = System.currentTimeMillis();
        boolean[] any = {false};
        for (String openId : groupOpenIds) {
            if (!GroupDirectory.isStale(openId)) {
                if (GroupDirectory.nameOf(openId) != null) any[0] = true;
                continue;
            }
            // 失败后短时间内不重复请求，避免刷屏和打爆接口
            Long lastAttempt = GROUP_NAME_ATTEMPTS.get(openId);
            if (lastAttempt != null && now - lastAttempt < GROUP_NAME_RETRY_MILLIS) continue;
            GROUP_NAME_ATTEMPTS.put(openId, now);
            JSONObject response = null;
            try {
                response = GroupManagementApi.getGroupInfo(current, openId);
            } catch (Exception error) {
                plugin.log_warning("群名刷新失败 group=" + openId + " 错误="
                    + error.getClass().getSimpleName() + ": " + error.getMessage());
            }
            String name = response != null ? response.getString("group_name") : null;
            if (response == null) {
                plugin.log_warning("群名刷新失败 group=" + openId + " 响应为空");
            } else if (name == null || name.trim().isEmpty()) {
                String preview = response.toJSONString();
                if (preview.length() > 300) preview = preview.substring(0, 300);
                plugin.log_warning("群名刷新失败 group=" + openId + " 响应=" + preview);
            } else {
                GroupDirectory.put(openId, name);
                any[0] = true;
                plugin.log_info("群名已更新 group=" + openId + " name=" + name);
            }
        }
        if (any[0]) GroupDirectory.save();
        return any[0];
    }

    /** 转义 Markdown 特殊字符，防止玩家名被渲染为格式符号。 */
    public static String escapeMarkdown(String text) {
        return text.replace("\\", "\\\\")
            .replace("_", "\\_").replace("*", "\\*").replace("~", "\\~")
            .replace("`", "\\`").replace(">", "\\>").replace("#", "\\#")
            .replace("+", "\\+").replace("-", "\\-").replace(".", "\\.")
            .replace("!", "\\!").replace("|", "\\|").replace("[", "\\[")
            .replace("]", "\\]").replace("(", "\\(").replace(")", "\\)")
            .replace("{", "\\{").replace("}", "\\}");
    }

    public static synchronized void shutdown() {
        try {
            if (starter != null) starter.shutdown();
        } finally {
            installSequenceAllocator(null);
            PASSIVE_REPLIES.clear();
            QqBotConsoleOutputFilter.uninstall();
        }
    }
}
