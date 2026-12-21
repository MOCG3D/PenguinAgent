package agent.events.commands;

import agent.HuHoBot;
import agent.datapack.AdministratorAccessMode;
import agent.state.CommandRepositories;
import com.alibaba.fastjson.JSONArray;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;

/** 需要群管理员权限的命令（Java 手写版）。 */
public class AdministrationCommands extends CommandSupport {

    public AdministrationCommands() { }

    @Commands(command = "查管理", describe = "查询管理员状态", onlyAdmin = true)
    public void queryAdmin(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        if (params.trim().isEmpty()) {
            sendMessage(event, "请指定要查询的管理员OpenId");
            return;
        }
        boolean isAdmin = CommandRepositories.administrators.contains(groupId(event), params.trim());
        reply(plugin, event, isAdmin ? "此人是管理员" : "此人不是管理员");
    }

    @Commands(command = "加管理", describe = "添加管理员", onlyAdmin = true)
    public void addAdmin(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        if (params.trim().isEmpty()) {
            sendMessage(event, "请指定要添加的管理员OpenId");
            return;
        }
        String target = params.trim();
        CommandRepositories.administrators.add(groupId(event), target);
        reply(plugin, event, "已为本群添加管理员:" + target);
    }

    @Commands(command = "删管理", describe = "删除管理员", onlyAdmin = true)
    public void removeAdmin(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        if (params.trim().isEmpty()) {
            sendMessage(event, "请指定要删除的管理员OpenId");
            return;
        }
        String target = params.trim();
        CommandRepositories.administrators.remove(groupId(event), target);
        reply(plugin, event, "已为本群删除管理员:" + target);
    }

    @Commands(command = "管理方式", describe = "设置管理员判定方式", onlyAdmin = true)
    public void adminMode(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        if (params.trim().isEmpty()) {
            reply(plugin, event, "当前管理员判定方式：" + modeName(effectiveMode(plugin, event))
                + "\n可选方式：QQ / 手动 / 双重");
            return;
        }
        AdministratorAccessMode mode;
        String value = params.trim();
        switch (value) {
            case "QQ": mode = AdministratorAccessMode.QQ; break;
            case "手动": mode = AdministratorAccessMode.MANUAL; break;
            case "双重": mode = AdministratorAccessMode.BOTH; break;
            default: mode = null;
        }
        if (mode == null) {
            sendMessage(event, "无效的判定方式。可选：QQ / 手动 / 双重");
            return;
        }
        CommandRepositories.groupSettings.setAdministratorMode(groupId(event), mode);
        reply(plugin, event, "已将本群管理员判定方式设置为：" + modeName(mode));
    }

    @Commands(command = "添加白名单", describe = "添加玩家白名单", onlyAdmin = true)
    public void addWhitelist(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        if (params.trim().isEmpty()) {
            sendMessage(event, "参数不正确");
            return;
        }
        String command = plugin.applyPlaceholders(params,
            plugin.getWhiteList().getAddCommand().replace("{name}", params));
        executeGameCommand(plugin, event, command, true);
    }

    @Commands(command = "删除白名单", describe = "删除玩家白名单", onlyAdmin = true)
    public void removeWhitelist(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        if (params.trim().isEmpty()) {
            sendMessage(event, "参数不正确");
            return;
        }
        String command = plugin.applyPlaceholders(params,
            plugin.getWhiteList().getDelCommand().replace("{name}", params));
        executeGameCommand(plugin, event, command, true);
    }

    @Commands(command = "查白名单", describe = "查看白名单列表", onlyAdmin = true)
    public void queryWhitelist(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        String trimmed = params.trim();
        String suffix = trimmed.isEmpty() ? "" : " " + trimmed;
        executeGameCommand(plugin, event, "whitelist list" + suffix, true);
    }

    @Commands(command = "执行命令", describe = "执行服务器命令", onlyAdmin = true)
    public void runServerCommand(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        if (params.trim().isEmpty()) {
            sendMessage(event, "参数不正确");
            return;
        }
        executeGameCommand(plugin, event, params, true);
    }

    @Commands(command = "管理员执行", describe = "管理员执行自定义命令", onlyAdmin = true)
    public void runAdminCustomCommand(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        if (params.trim().isEmpty()) {
            sendMessage(event, "参数不正确");
            return;
        }
        executeCustomCommand(plugin, event, params, true);
    }

    @Commands(command = "全量", describe = "切换全量聊天转发", onlyAdmin = true)
    public void fullAmount(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        String groupId = groupId(event);
        Boolean enabled;
        String value = params.trim().toLowerCase();
        switch (value) {
            case "开": case "on": case "true": enabled = Boolean.TRUE; break;
            case "关": case "off": case "false": enabled = Boolean.FALSE; break;
            default: enabled = null;
        }
        if (enabled == null) {
            enabled = CommandRepositories.groupSettings.fullForwarding(groupId, plugin.getFullAmount());
        }
        if (!params.trim().isEmpty()) {
            CommandRepositories.groupSettings.setFullForwarding(groupId, enabled);
        }
        reply(plugin, event, "本群全量转发：" + (enabled ? "已开启" : "已关闭"));
    }

    @Commands(command = "blockMotd", describe = "屏蔽本群 MOTD 查询", onlyAdmin = true)
    public void blockMotd(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        CommandRepositories.groupSettings.setMotdBlocked(groupId(event), true);
        reply(plugin, event, "本群已设置为：屏蔽 MOTD 查询");
    }

    @Commands(command = "unblockMotd", describe = "解除本群 MOTD 屏蔽", onlyAdmin = true)
    public void unblockMotd(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        CommandRepositories.groupSettings.setMotdBlocked(groupId(event), false);
        reply(plugin, event, "本群已设置为：解除屏蔽 MOTD 查询");
    }

    private static String modeName(AdministratorAccessMode mode) {
        switch (mode) {
            case QQ: return "QQ群主/管理员判定";
            case MANUAL: return "手动添加管理员判定";
            case BOTH: return "QQ或手动管理员判定";
            default: return mode.name();
        }
    }

    private AdministratorAccessMode effectiveMode(HuHoBot plugin, GroupMessageEvent event) {
        AdministratorAccessMode defaultMode = AdministratorAccessMode.fromConfig(plugin.getAdminMode());
        return CommandRepositories.groupSettings.administratorMode(groupId(event), defaultMode);
    }

    @Commands(command = "踢人", describe = "移除群成员（需群管理权限）", onlyAdmin = true)
    public void kickMember(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        String target = targetOpenId(event, params);
        if (target == null || target.trim().isEmpty()) {
            reply(plugin, event, "用法：/踢人 @某人（群里 @机器人 后直接发也可以）");
            return;
        }
        io.github.kloping.qqbot.Starter starter = agent.QClient.getStarter();
        if (starter == null) {
            reply(plugin, event, "QQ 机器人尚未就绪，稍后再试");
            return;
        }
        String error = agent.ai.GroupManagementApi.removeMember(starter, groupId(event), target, true);
        if (error == null) {
            reply(plugin, event, "已移除该成员，并拒绝其后续加群申请");
        } else {
            reply(plugin, event, "踢出失败：" + error
                + "\n（请确认机器人已被授予「移除群成员」白名单权限，且你/机器人有群管理权限）");
        }
    }

    @Commands(command = "撤回", describe = "撤回群消息（需消息ID）", onlyAdmin = true)
    public void recallMessage(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!requireAdmin(plugin, event)) return;
        String messageId = params.trim();
        if (messageId.isEmpty()) {
            reply(plugin, event, "用法：撤回 <消息ID>（消息 ID 可在机器人日志或消息事件中查到）");
            return;
        }
        io.github.kloping.qqbot.Starter starter = agent.QClient.getStarter();
        if (starter == null) {
            reply(plugin, event, "QQ 机器人尚未就绪，稍后再试");
            return;
        }
        // 撤回"他人消息"需机器人管理员权限项 recall_others_message 已获群主授权；先校验避免撞无权限错误
        if (!agent.ai.GroupManagementApi.hasAdminPermission(starter, groupId(event), "recall_others_message")) {
            reply(plugin, event, "撤回他人消息需要机器人为群管理员且群主已授权「撤回成员消息」权限（recall_others_message），本次未执行");
            return;
        }
        String error = agent.ai.GroupManagementApi.recallMessage(starter, groupId(event), messageId);
        if (error != null && error.contains("40064004")) {
            reply(plugin, event, "撤回失败：该消息发送已超过 2 分钟，不可撤回（不再重试）");
        } else {
            reply(plugin, event, error == null ? "已撤回该消息" : "撤回失败：" + error);
        }
    }

    /** 取 @ 的成员 openid，没有 @ 时用参数文本（openid）。 */
    private String targetOpenId(GroupMessageEvent event, String params) {
        // 群聊 v2 事件的 @ 在 metadata.mentions 中，rawMessage.mentions 常为空。
        try {
            JSONArray list = null;
            try { list = event.getMetadata().getJSONArray("mentions"); } catch (Throwable ignored) { }
            if (list != null) {
                for (int i = 0; i < list.size(); i++) {
                    com.alibaba.fastjson.JSONObject m = list.getJSONObject(i);
                    if (m == null) continue;
                    if (Boolean.TRUE.equals(m.getBoolean("is_you"))) continue;
                    String openid = m.getString("member_openid");
                    if (openid != null && !openid.trim().isEmpty()) return openid;
                }
            }
        } catch (Throwable ignored) { }
        String trimmed = params.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
