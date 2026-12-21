package agent.events.commands;

import agent.HuHoBot;
import agent.InteractionOutcome;
import agent.NicknameManager;
import agent.QClient;
import agent.provider.BotShared;
import agent.state.CommandRepositories;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import io.github.kloping.qqbot.entities.ex.Keyboard;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import kotlin.Unit;
import kotlin.jvm.functions.Function1;

/**
 * /解除绑定 的二次确认（原 KT object 语义 1:1）。
 * 30 秒内点「确定」才真正解绑；无论哪种结果都撤回确认消息。
 */
public final class UnbindConfirmation {
    /** 按钮动作前缀，与 Agent 审批回调区分开。 */
    private static final String ACTION_PREFIX = "huhobot:unbind:";
    /** 确认有效期；与键盘消息的自动撤回时间一致。 */
    private static final long TIMEOUT_SECONDS = 30L;

    private static final class PendingUnbind {
        final String groupOpenId;
        final String userOpenId;
        final String playerName;
        final String messageId;

        PendingUnbind(String groupOpenId, String userOpenId, String playerName, String messageId) {
            this.groupOpenId = groupOpenId;
            this.userOpenId = userOpenId;
            this.playerName = playerName;
            this.messageId = messageId;
        }
    }

    private static final Map<String, PendingUnbind> PENDING = new ConcurrentHashMap<>();
    private static final ScheduledExecutorService SCHEDULER =
        Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "Penguin-Unbind-Confirm");
            thread.setDaemon(true);
            return thread;
        });

    private UnbindConfirmation() { }

    public static String getActionPrefix() { return ACTION_PREFIX; }

    private static void logInfo(String message) {
        try { BotShared.getPlugin().log_info("解绑确认: " + message); } catch (Exception ignored) { }
    }

    private static void logDebug(String message) {
        try { BotShared.getPlugin().log_debug("解绑确认: " + message); } catch (Exception ignored) { }
    }

    /** 发起确认；同一用户重复发起时覆盖旧的待确认项。 */
    public static void request(HuHoBot plugin, String groupOpenId, String userOpenId, String playerName) {
        String confirmId = UUID.randomUUID().toString();
        Keyboard keyboard = buildKeyboard(confirmId);
        String messageId = QClient.sendMarkdownToGroup(groupOpenId,
            "确认解除绑定？\n绑定角色：" + QClient.escapeMarkdown(playerName)
                + "\n解除后会同步移出白名单，30 秒内未选择视为取消。",
            keyboard);
        Iterator<Map.Entry<String, PendingUnbind>> it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            PendingUnbind value = it.next().getValue();
            if (value.groupOpenId.equals(groupOpenId) && value.userOpenId.equals(userOpenId)) it.remove();
        }
        PENDING.put(confirmId, new PendingUnbind(groupOpenId, userOpenId, playerName, messageId));
        logInfo("已发送确认键盘 confirmId=" + confirmId + ", 角色=" + playerName);
        SCHEDULER.schedule(() -> {
            PendingUnbind expired = PENDING.remove(confirmId);
            if (expired == null) return;
            QClient.recallMessage(expired.groupOpenId, expired.messageId != null ? expired.messageId : "");
            QClient.sendTextToGroup(expired.groupOpenId, "选择超时，已取消解绑");
        }, TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * 处理按钮点击。respond 在判断出结果后立刻调用，早于撤回消息等耗时操作。
     * 被他人点击时回非零，避免点击者客户端弹出误导性的「操作成功」。
     *
     * @return 是否接管了这次互动（不属于本流程时返回 null）
     */
    public static InteractionOutcome onInteraction(String groupOpenId, String userOpenId,
                                                   String buttonData, Function1<Integer, Unit> respond) {
        if (buttonData == null || !buttonData.startsWith(ACTION_PREFIX)) return null;
        // buttonData 形如 huhobot:unbind:<confirmId>:yes|:no
        String payload = buttonData.substring(ACTION_PREFIX.length());
        boolean confirmed = payload.endsWith(":yes");
        String confirmId = payload;
        if (confirmId.endsWith(":yes")) confirmId = confirmId.substring(0, confirmId.length() - 4);
        if (confirmId.endsWith(":no")) confirmId = confirmId.substring(0, confirmId.length() - 3);
        if (confirmId.trim().isEmpty()) {
            respond.invoke(InteractionOutcome.SILENT.code);
            return InteractionOutcome.SILENT;
        }
        // 先取不删：身份不符时不能把待确认项消费掉
        PendingUnbind request = PENDING.get(confirmId);
        if (request == null) {
            logDebug("解绑确认 " + confirmId + " 不存在或已过期");
            respond.invoke(InteractionOutcome.SILENT.code);
            return InteractionOutcome.SILENT;
        }
        boolean sameGroup = request.groupOpenId.equals(groupOpenId);
        boolean sameUser = userOpenId != null && !userOpenId.trim().isEmpty()
            && request.userOpenId.equals(userOpenId);
        if (!sameGroup || !sameUser) {
            logInfo("解绑确认被他人点击：发起者=" + request.userOpenId + "，点击者=" + userOpenId);
            respond.invoke(InteractionOutcome.SILENT.code);
            String mention = sameGroup && userOpenId != null && !userOpenId.trim().isEmpty()
                ? "<qqbot-at-user id=\"" + userOpenId + "\" /> " : "";
            QClient.sendTextToGroup(request.groupOpenId, mention + "这不是你的绑定信息，请让发起者本人操作");
            return InteractionOutcome.SILENT;
        }
        // 校验通过后再原子消费，避免同一张卡片被连点两次
        if (!PENDING.remove(confirmId, request)) {
            respond.invoke(InteractionOutcome.SILENT.code);
            return InteractionOutcome.SILENT;
        }
        respond.invoke(InteractionOutcome.HANDLED.code);
        QClient.recallMessage(request.groupOpenId, request.messageId != null ? request.messageId : "");
        if (!confirmed) {
            QClient.sendTextToGroup(request.groupOpenId, "已取消解绑");
            return InteractionOutcome.HANDLED;
        }
        // 二次校验：期间可能已经自行解绑或换绑
        agent.datapack.BindingInfo current = CommandRepositories.bindings.getBinding(request.userOpenId);
        if (current == null) {
            QClient.sendTextToGroup(request.groupOpenId, "你已经没有任何绑定，无需解绑");
            return InteractionOutcome.HANDLED;
        }
        if (!current.hasPlayer(request.playerName)) {
            QClient.sendTextToGroup(request.groupOpenId, "绑定关系已变更，请重新执行 /解除绑定");
            return InteractionOutcome.HANDLED;
        }
        // 多账号时只移除确认卡片上的这一个角色，其余角色保留
        if (!CommandRepositories.bindings.removePlayer(request.userOpenId, request.playerName)) {
            QClient.sendTextToGroup(request.groupOpenId, "绑定关系已变更，请重新执行 /解除绑定");
            return InteractionOutcome.HANDLED;
        }
        QClient.sendTextToGroup(request.groupOpenId,
            "已解除角色绑定：" + QClient.escapeMarkdown(request.playerName));
        HuHoBot plugin;
        try {
            plugin = BotShared.getPlugin();
        } catch (Exception e) {
            plugin = null;
        }
        if (plugin == null) return InteractionOutcome.HANDLED;
        // 强制绑定下必须立刻断开在线会话
        if (plugin.isForceBindEnabled()) {
            plugin.kickUnboundPlayer(request.playerName);
            return InteractionOutcome.HANDLED;
        }
        // 白名单同步：与用户自行解绑保持一致
        agent.provider.WhiteList whitelist = plugin.getWhiteList();
        if (whitelist != null && whitelist.getDelCommand() != null && !whitelist.getDelCommand().trim().isEmpty()) {
            String command = whitelist.getDelCommand().replace("{name}", request.playerName);
            final HuHoBot pluginRef = plugin;
            plugin.sendCommand(command).whenComplete((ignored, error) -> {
                if (error != null) pluginRef.log_error("解绑后移除白名单失败: " + error.getMessage());
            });
        }
        return InteractionOutcome.HANDLED;
    }

    /** 确认键盘：按钮权限用 2（所有人可操作），身份边界由 onInteraction 严格校验保证。 */
    private static Keyboard buildKeyboard(String confirmId) {
        Keyboard.KeyboardBuilder builder = Keyboard.KeyboardBuilder.create();
        Keyboard.RowBuilder row = builder.addRow();
        row.addButton()
            .setLabel("确定")
            .setVisitedLabel("已确定")
            .setStyle(1)
            .setActionType(1)
            .setActionData(ACTION_PREFIX + confirmId + ":yes")
            .setPermissionType(2)
            .setUnSupportTips("请升级QQ客户端后再操作")
            .build();
        row.addButton()
            .setLabel("取消")
            .setVisitedLabel("已取消")
            .setStyle(0)
            .setActionType(1)
            .setActionData(ACTION_PREFIX + confirmId + ":no")
            .setPermissionType(2)
            .setUnSupportTips("请升级QQ客户端后再操作")
            .build();
        // 必须把这一行提交回 builder，否则 content.rows 为空数组，QQ 不会渲染按钮
        row.build();
        return builder.build();
    }

    /**
     * 从命令参数里解析目标标识候选，按优先级从高到低排列（原 KT 顶层函数）。
     * 支持 @某人、<@openid>、裸 openid、QQ 昵称与 MC 玩家名。
     */
    public static List<String> resolveTargetCandidates(String params) {
        String raw = params == null ? "" : params.trim();
        List<String> out = new ArrayList<>();
        if (raw.isEmpty()) return out;
        // <@openid> 或 @openid：直接就是标识，无需再猜
        Matcher m = Pattern.compile("<@([0-9A-Fa-f]{20,})>").matcher(raw);
        if (m.find()) return singletonList(m.group(1));
        m = Pattern.compile("@([0-9A-Fa-f]{20,})").matcher(raw);
        if (m.find()) return singletonList(m.group(1));
        String full = raw.startsWith("@") ? raw.substring(1) : raw;
        full = full.trim();
        if (full.isEmpty()) return out;
        out.add(full);
        String[] words = full.split("\\s+");
        String firstWord = words.length > 0 ? words[0] : "";
        if (!firstWord.isEmpty() && !firstWord.equals(full)) out.add(firstWord);
        // @昵称 → openid 放在最后兜底
        String openId = NicknameManager.getOpenId(full);
        if (openId != null && !out.contains(openId)) out.add(openId);
        return out;
    }

    private static List<String> singletonList(String value) {
        List<String> out = new ArrayList<>();
        out.add(value);
        return out;
    }
}
