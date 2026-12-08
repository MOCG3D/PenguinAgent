package agent.events.commands;

import agent.HuHoBot;
import agent.NicknameManager;
import agent.QClient;
import agent.datapack.BindingInfo;
import agent.state.BindResult;
import agent.state.CommandRepositories;
import agent.state.LockResult;
import agent.state.PendingBindingStore;
import agent.update.UpdateChecker;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 角色绑定、账号锁定、显示名称切换和版本查询命令（Java 手写版）。 */
public class BindingCommands extends CommandSupport {
    private static final Pattern PLAYER_NAME_PATTERN = Pattern.compile("[A-Za-z0-9_]{1,16}");

    public BindingCommands() { }

    @Commands(command = "绑定", describe = "绑定 QQ 号到 Minecraft 玩家")
    public void bind(HuHoBot plugin, GroupMessageEvent event, String params) {
        String userId = userId(event);
        String argument = params.trim();

        // 强制绑定：玩家进服被踢出时拿到的 5 位验证码，直接完成绑定
        if (!argument.isEmpty() && plugin.isForceBindEnabled() && isForceCode(argument)) {
            bindWithForceCode(plugin, event, userId, argument);
            return;
        }

        if (argument.isEmpty()) {
            reply(plugin, event, "用法: /绑定 <游戏ID>\n示例: /绑定 Steve\n" + bindingLimitHint(plugin));
            return;
        }

        String playerName = sanitizePlayerName(argument);
        if (playerName == null) {
            reply(plugin, event, "游戏ID格式不正确：不能为空，也不能包含空格、逗号或冒号");
            return;
        }

        // 绑定以 openid 为准：任意群绑定成功后，所有群都视为已绑定
        int maxBindings = plugin.getMaxBindings();
        BindingInfo existing = CommandRepositories.bindings.getBinding(userId);

        if (existing != null && existing.hasPlayer(playerName)) {
            reply(plugin, event, "你已经绑定过角色：" + QClient.escapeMarkdown(playerName));
            return;
        }
        if (existing != null && existing.getPlayerNames().size() >= maxBindings) {
            reply(plugin, event, "你已绑定 " + existing.getPlayerNames().size() + " 个角色（上限 " + maxBindings
                + "）：" + boundList(existing)
                + "\n如需绑定新角色，请先用 /解除绑定 <游戏ID> 解除一个");
            return;
        }

        // MC 玩家名全局唯一，避免多人顶替同一个角色
        if (CommandRepositories.bindings.findByPlayerName(playerName) != null) {
            reply(plugin, event, "游戏ID「" + playerName + "」已被其他用户绑定");
            return;
        }

        String qqUsername = getSenderUsername(event);

        if (!plugin.getBindingRequireGameVerification()) {
            // 无需游戏内验证，直接绑定
            BindResult result = completeBind(groupId(event), userId, playerName, qqUsername, maxBindings);
            switch (result) {
                case SUCCESS: syncWhitelistAdd(plugin, playerName); break;
                case PLAYER_TAKEN: reply(plugin, event, "绑定失败，该角色已被其他用户绑定"); break;
                case ALREADY_BOUND: reply(plugin, event, "你已经绑定过角色：" + QClient.escapeMarkdown(playerName)); break;
                case LIMIT_REACHED: reply(plugin, event, limitReachedMessage(plugin)); break;
                case INVALID_NAME: reply(plugin, event, "游戏ID格式不正确，请重新输入"); break;
            }
            return;
        }

        // 需要游戏内验证
        String code = PendingBindingStore.create(groupId(event), userId, playerName, qqUsername);
        String safeName = playerName.replace("_", "\\_");
        reply(plugin, event, "请使用角色 " + safeName + " 进入服务器执行 "
            + plugin.getGameCommandPath("qqbind") + " " + code + "\n验证码 5 分钟内有效");
    }

    /** 5 位纯数字且当前确有强制绑定验证码在等待，才走验证码绑定流程。 */
    private boolean isForceCode(String argument) {
        if (argument.length() != 5) return false;
        for (char c : argument.toCharArray()) if (!Character.isDigit(c)) return false;
        return true;
    }

    /** 强制绑定下的验证码绑定：验证码已由玩家进服时签发，核对验证码与角色占用后直接落库。 */
    private void bindWithForceCode(HuHoBot plugin, GroupMessageEvent event, String userId, String code) {
        // 防爆破：连续输错验证码会临时锁定
        if (PendingBindingStore.isBlocked(userId)) {
            long left = PendingBindingStore.lockRemainingSeconds(userId);
            reply(plugin, event, "验证码错误次数过多，请 " + (left / 60 + 1) + " 分钟后再试");
            return;
        }
        // 先看上限再消费验证码：达到上限时验证码保留
        int maxBindings = plugin.getMaxBindings();
        BindingInfo bound = CommandRepositories.bindings.getBinding(userId);
        if (bound != null && bound.getPlayerNames().size() >= maxBindings) {
            reply(plugin, event, "你已绑定 " + bound.getPlayerNames().size() + " 个角色（上限 " + maxBindings
                + "）：" + boundList(bound)
                + "\n请先用 /解除绑定 <游戏ID> 解除一个，再重新进入服务器获取新的验证码");
            return;
        }

        PendingBindingStore.PendingBinding pending = PendingBindingStore.consumeForceCode(code);
        if (pending == null) {
            PendingBindingStore.recordFailure(userId);
            reply(plugin, event, "验证码无效或已过期，请重新进入服务器获取新的验证码");
            return;
        }
        PendingBindingStore.clearFailures(userId);

        String playerName = pending.playerName;
        String qqUsername = getSenderUsername(event);

        BindResult result = completeBind(groupId(event), userId, playerName, qqUsername, maxBindings);
        switch (result) {
            case SUCCESS: {
                String safeName = QClient.escapeMarkdown(playerName);
                reply(plugin, event, "绑定成功：" + safeName + "\n请重新进入服务器即可正常游玩");
                plugin.log_info("强制绑定：" + userId + " 绑定角色 " + playerName + " 成功");
                break;
            }
            case PLAYER_TAKEN:
                reply(plugin, event, "该验证码已被使用，游戏ID「" + playerName + "」已绑定其他用户");
                break;
            case ALREADY_BOUND:
                reply(plugin, event, "你已绑定过角色：" + QClient.escapeMarkdown(playerName) + "，请重新进入服务器");
                break;
            case LIMIT_REACHED: reply(plugin, event, limitReachedMessage(plugin)); break;
            case INVALID_NAME: reply(plugin, event, "游戏ID格式不正确，请联系管理员处理"); break;
        }
    }

    @Commands(command = "解除绑定", describe = "解除 QQ 绑定")
    public void unbind(HuHoBot plugin, GroupMessageEvent event, String params) {
        String userId = userId(event);
        BindingInfo existing = CommandRepositories.bindings.getBinding(userId);
        if (existing == null) {
            reply(plugin, event, "你还没有绑定任何角色");
            return;
        }

        String requested = params.trim();
        String target;
        if (requested.isEmpty()) {
            if (existing.getPlayerNames().size() > 1) {
                reply(plugin, event, "你绑定了多个角色，请指定要解除的角色：/解除绑定 <游戏ID>\n当前绑定："
                    + boundList(existing));
                return;
            }
            target = existing.getPlayerName();
        } else {
            target = null;
            for (String name : existing.getPlayerNames()) {
                if (name.equalsIgnoreCase(requested)) { target = name; break; }
            }
            if (target == null) {
                reply(plugin, event, "你未绑定角色「" + requested + "」\n当前绑定：" + boundList(existing));
                return;
            }
        }

        if (target.trim().isEmpty()) {
            reply(plugin, event, "你还没有绑定任何角色");
            return;
        }

        // 解绑会连带移出白名单，先发确认键盘，30 秒内未确认视为取消
        UnbindConfirmation.request(plugin, groupId(event), userId, target);
    }

    /** 管理员强制解绑：撤销冒名顶替的绑定。 */
    @Commands(command = "强制解绑", describe = "管理员强制解除某人的绑定", onlyAdmin = true)
    public void forceUnbind(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;

        agent.state.BindingRepository bindings = CommandRepositories.bindings;
        List<String> candidates = UnbindConfirmation.resolveTargetCandidates(params);
        if (candidates.isEmpty()) {
            reply(plugin, event, "用法: /强制解绑 <MC玩家名 | @某人 | openid | QQ昵称>");
            return;
        }

        Map.Entry<String, BindingInfo> entry = null;
        for (String candidate : candidates) {
            Map.Entry<String, BindingInfo> found = bindings.find(candidate);
            if (found != null) { entry = found; break; }
        }
        if (entry == null) {
            reply(plugin, event, "未找到「" + params.trim() + "」的绑定记录");
            return;
        }

        String openId = entry.getKey();
        BindingInfo info = entry.getValue();
        String specific = null;
        for (String name : info.getPlayerNames()) {
            boolean matched = false;
            for (String candidate : candidates) {
                if (candidate.equalsIgnoreCase(name)) { matched = true; break; }
            }
            if (matched) { specific = name; break; }
        }
        List<String> removedNames = new ArrayList<>();
        if (specific != null) {
            if (!bindings.removePlayer(openId, specific)) {
                reply(plugin, event, "解绑失败：绑定关系已变更，请重试");
                return;
            }
            removedNames.add(specific);
        } else {
            removedNames.addAll(info.getPlayerNames());
            bindings.removeBinding(openId);
        }

        String qqName = info.getQqUsername() == null || info.getQqUsername().trim().isEmpty()
            ? "未知昵称" : info.getQqUsername();
        StringBuilder safeNames = new StringBuilder();
        for (int i = 0; i < removedNames.size(); i++) {
            if (i > 0) safeNames.append("、");
            safeNames.append(QClient.escapeMarkdown(removedNames.get(i)));
        }
        reply(plugin, event, "已强制解除绑定：" + safeNames + "\nQQ：" + qqName + "\nopenid：" + openId);
        StringBuilder removedJoined = new StringBuilder();
        for (int i = 0; i < removedNames.size(); i++) {
            if (i > 0) removedJoined.append("、");
            removedJoined.append(removedNames.get(i));
        }
        plugin.log_info("管理员 " + userId(event) + " 强制解除了 " + removedJoined + "（openid=" + openId + "）");

        // 强制绑定下同步断开在线会话
        for (String playerName : removedNames) {
            if (plugin.isForceBindEnabled()) {
                plugin.kickUnboundPlayer(playerName);
            } else {
                syncWhitelistRemove(plugin, playerName);
            }
        }
    }

    @Commands(command = "锁定", describe = "锁定自己的游戏账号，禁止其进入服务器")
    public void lockAccount(HuHoBot plugin, GroupMessageEvent event, String params) {
        changeLock(plugin, event, params, true);
    }

    @Commands(command = "解除锁定", describe = "解除自己游戏账号的锁定")
    public void unlockAccount(HuHoBot plugin, GroupMessageEvent event, String params) {
        changeLock(plugin, event, params, false);
    }

    private void changeLock(HuHoBot plugin, GroupMessageEvent event, String params, boolean locked) {
        String userId = userId(event);
        BindingInfo binding = CommandRepositories.bindings.getBinding(userId);
        if (binding == null) {
            reply(plugin, event, "你还没有绑定角色，请先使用 /绑定 <游戏ID>");
            return;
        }

        String command = locked ? "锁定" : "解除锁定";
        String requested = params.trim();
        String target;
        if (requested.isEmpty()) {
            if (binding.getPlayerNames().size() > 1) {
                reply(plugin, event, "你绑定了多个角色，请指定要" + command + "的角色：/" + command
                    + " <游戏ID>\n当前绑定：" + boundList(binding));
                return;
            }
            target = binding.getPlayerName();
        } else {
            target = null;
            for (String name : binding.getPlayerNames()) {
                if (name.equalsIgnoreCase(requested)) { target = name; break; }
            }
            if (target == null) {
                reply(plugin, event, "你未绑定角色「" + requested + "」\n当前绑定：" + boundList(binding));
                return;
            }
        }

        if (target.trim().isEmpty()) {
            reply(plugin, event, "你还没有绑定角色，请先使用 /绑定 <游戏ID>");
            return;
        }

        LockResult result = CommandRepositories.bindings.setLocked(userId, target, locked);
        switch (result) {
            case UPDATED: {
                String safeName = QClient.escapeMarkdown(target);
                if (locked) {
                    reply(plugin, event, "已锁定角色：" + safeName
                        + "\n该账号现在无法进入服务器；如需恢复，请在 QQ 群执行 /解除锁定 " + safeName);
                } else {
                    reply(plugin, event, "已解除锁定：" + safeName + "\n该账号现在可以正常进入服务器");
                }
                plugin.log_info(userId + " " + command + " 角色 " + target);
                // 锁定后立即踢出在线会话，否则锁定要等下次进服才生效
                if (locked) plugin.kickLockedPlayer(target);
                break;
            }
            case NOT_FOUND:
                reply(plugin, event, "绑定关系已变更，请重新执行 /" + command);
                break;
            case UNCHANGED:
                reply(plugin, event, "角色「" + QClient.escapeMarkdown(target) + "」已经"
                    + (locked ? "被锁定" : "处于未锁定状态"));
                break;
        }
    }

    @Commands(command = "添加免验证", describe = "把玩家加入免验证名单，无需 QQ 绑定即可进入", onlyAdmin = true)
    public void addVerifyExempt(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;

        String playerName = params.trim();
        if (playerName.isEmpty()) {
            reply(plugin, event, "用法: /添加免验证 <MC玩家名>");
            return;
        }
        if (!PLAYER_NAME_PATTERN.matcher(playerName).matches()) {
            reply(plugin, event, "玩家名格式不正确（只允许字母、数字与下划线）");
            return;
        }
        if (plugin.isVerifyExempt(playerName)) {
            reply(plugin, event, "「" + playerName + "」已在免验证名单中");
            return;
        }
        boolean updated = plugin.addVerifyExemptPlayer(playerName);
        if (!updated) {
            reply(plugin, event, "写入免验证名单失败，请查看控制台日志");
            return;
        }
        String safeName = QClient.escapeMarkdown(playerName);
        reply(plugin, event, "已添加免验证：" + safeName + "\n该玩家无需 QQ 绑定即可进入服务器");
        plugin.log_info("管理员 " + userId(event) + " 添加免验证玩家 " + playerName);
    }

    @Commands(command = "取消免验证", describe = "从免验证名单中移除玩家", onlyAdmin = true)
    public void removeVerifyExempt(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;

        String playerName = params.trim();
        if (playerName.isEmpty()) {
            reply(plugin, event, "用法: /取消免验证 <MC玩家名>");
            return;
        }
        if (!plugin.isVerifyExempt(playerName)) {
            reply(plugin, event, "「" + playerName + "」不在免验证名单中");
            return;
        }
        boolean updated = plugin.removeVerifyExemptPlayer(playerName);
        if (!updated) {
            reply(plugin, event, "写入免验证名单失败，请查看控制台日志");
            return;
        }
        String safeName = QClient.escapeMarkdown(playerName);
        reply(plugin, event, "已取消免验证：" + safeName + "\n若开启了强制绑定，该玩家下次进服需要完成 QQ 绑定");
        plugin.log_info("管理员 " + userId(event) + " 取消免验证玩家 " + playerName);
    }

    @Commands(command = "MC显示名称", describe = "切换 QQ→游戏 显示名称")
    public void setMcDisplayName(HuHoBot plugin, GroupMessageEvent event, String params) {
        String userId = userId(event);
        BindingInfo binding = CommandRepositories.bindings.getBinding(userId);
        if (binding == null) {
            reply(plugin, event, "你还没有绑定角色，请先使用 /绑定 <游戏ID>");
            return;
        }
        String mode = params.trim().toUpperCase();
        if (!"MC".equals(mode) && !"QQ".equals(mode)) {
            reply(plugin, event, "用法: /MC显示名称 MC 或 /MC显示名称 QQ\n当前设置: " + binding.getMcDisplayNameMode());
            return;
        }
        CommandRepositories.bindings.updateSettings(userId, null, mode);
        String modeDesc = "MC".equals(mode) ? "游戏ID" : "QQ昵称";
        reply(plugin, event, "QQ→游戏 方向的发送者名称已切换为：" + modeDesc);
    }

    @Commands(command = "QQ显示名称", describe = "切换游戏→QQ 显示名称")
    public void setQqDisplayName(HuHoBot plugin, GroupMessageEvent event, String params) {
        String userId = userId(event);
        BindingInfo binding = CommandRepositories.bindings.getBinding(userId);
        if (binding == null) {
            reply(plugin, event, "你还没有绑定角色，请先使用 /绑定 <游戏ID>");
            return;
        }
        String mode = params.trim().toUpperCase();
        if (!"MC".equals(mode) && !"QQ".equals(mode)) {
            reply(plugin, event, "用法: /QQ显示名称 MC 或 /QQ显示名称 QQ\n当前设置: " + binding.getQqDisplayNameMode());
            return;
        }
        CommandRepositories.bindings.updateSettings(userId, mode, null);
        String modeDesc = "MC".equals(mode) ? "游戏ID" : "QQ昵称";
        reply(plugin, event, "游戏→QQ 方向的发送者名称已切换为：" + modeDesc);
    }

    @Commands(command = "版本", describe = "查看版本信息")
    public void version(HuHoBot plugin, GroupMessageEvent event, String params) {
        String current = plugin.getPluginVersion();
        if (!plugin.isUpdateCheckEnabled()) {
            reply(plugin, event, versionText(current, "最新版本：未启用更新检查"));
            return;
        }
        UpdateChecker.UpdateState cached = UpdateChecker.cachedState(plugin);
        if (cached != null) {
            reply(plugin, event, versionText(current, latestLine(cached)));
            return;
        }
        final HuHoBot pl = plugin;
        final String currentRef = current;
        plugin.submitAsync(() -> {
            UpdateChecker.UpdateState state = UpdateChecker.check(pl, true);
            reply(pl, event, versionText(currentRef, latestLine(state)));
        });
    }

    private String latestLine(UpdateChecker.UpdateState state) {
        if (!state.checked) return "最新版本：暂时无法检查";
        if (state.outdated) return "最新版本：" + state.latest + "（检测到更新，请前往官网下载）";
        return "最新版本：" + state.latest + "（已是最新）";
    }

    private String versionText(String current, String latestLine) {
        return "您正在使用 HuHoBot-Penguin " + current + " 版本\n"
            + latestLine + "\n"
            + "官网：" + UpdateChecker.SITE_URL + "\n"
            + "GitHub：" + UpdateChecker.PROJECT + "\n"
            + "文档：" + UpdateChecker.DOCS + "\n"
            + "开发者：Shabby-666（" + QClient.escapeMarkdown("_Chinese_Player_") + "）";
    }

    /** 白名单同步：绑定时自动添加白名单。 */
    private void syncWhitelistAdd(HuHoBot plugin, String playerName) {
        // 强制绑定本身就是准入控制，与白名单叠加会把未绑定玩家挡在白名单阶段
        if (plugin.isForceBindEnabled()) return;
        agent.provider.WhiteList whitelist = plugin.getWhiteList();
        if (whitelist == null || whitelist.getAddCommand() == null || whitelist.getAddCommand().trim().isEmpty()) return;
        String command = plugin.applyPlaceholders(playerName, whitelist.getAddCommand().replace("{name}", playerName));
        final HuHoBot pl = plugin;
        plugin.sendCommand(command).whenComplete((ignored, error) -> {
            if (error != null) pl.log_error("绑定后添加白名单失败: " + error.getMessage());
        });
    }

    /** 白名单同步：解除绑定时自动移除白名单。 */
    private void syncWhitelistRemove(HuHoBot plugin, String playerName) {
        if (plugin.isForceBindEnabled()) return;
        agent.provider.WhiteList whitelist = plugin.getWhiteList();
        if (whitelist == null || whitelist.getDelCommand() == null || whitelist.getDelCommand().trim().isEmpty()) return;
        String command = plugin.applyPlaceholders(playerName, whitelist.getDelCommand().replace("{name}", playerName));
        final HuHoBot pl = plugin;
        plugin.sendCommand(command).whenComplete((ignored, error) -> {
            if (error != null) pl.log_error("解绑后移除白名单失败: " + error.getMessage());
        });
    }

    /** 角色名不能为空，也不能包含会破坏存档格式的字符。 */
    private String sanitizePlayerName(String raw) {
        String name = raw.trim();
        if (name.isEmpty() || name.length() > 32) return null;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == ',' || c == ':' || c < ' ' || c == '') return null;
        }
        return name;
    }

    private String boundList(BindingInfo info) {
        StringBuilder out = new StringBuilder();
        List<String> names = info.getPlayerNames();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) out.append("、");
            out.append(QClient.escapeMarkdown(names.get(i)));
        }
        return out.toString();
    }

    private String bindingLimitHint(HuHoBot plugin) {
        return "一个 QQ 号最多可绑定 " + plugin.getMaxBindings() + " 个角色";
    }

    private String limitReachedMessage(HuHoBot plugin) {
        return "你已达到绑定上限（" + plugin.getMaxBindings() + " 个角色），请先用 /解除绑定 <游戏ID> 解除一个";
    }

    /**
     * 完成绑定验证后由游戏端 /qqbind 调用：保存绑定并通知 QQ 群。
     * 冲突检查按 MC 玩家名全局进行。
     */
    public static BindResult completeBind(String groupId, String openId, String playerName,
                                          String qqUsername, int maxBindings) {
        BindResult result = CommandRepositories.bindings.addBinding(openId, playerName, qqUsername, maxBindings);
        if (result != BindResult.SUCCESS) return result;

        // 绑定成功同时记下 QQ 昵称，映射有变化就落盘
        if (NicknameManager.put(qqUsername, openId)) NicknameManager.save();
        String safeName = QClient.escapeMarkdown(playerName);
        QClient.sendTextToGroup(groupId, "<@" + openId + "> 成功绑定游戏账号：" + safeName);
        return BindResult.SUCCESS;
    }

    private static String getSenderUsername(GroupMessageEvent event) {
        try {
            if (event.getSender() != null && event.getSender().getUsername() != null) {
                return event.getSender().getUsername();
            }
        } catch (Throwable ignored) { }
        return "未知用户";
    }
}
