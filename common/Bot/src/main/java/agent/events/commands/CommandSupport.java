package agent.events.commands;

import agent.HuHoBot;
import agent.QClient;
import agent.datapack.AdministratorAccessMode;
import agent.state.CommandRepositories;
import agent.state.PermissionGroupsStore;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import io.github.kloping.qqbot.entities.ex.msg.MessageChain;

/**
 * 迁移命令共享的上下文工具（Java 手写版，原 Kotlin open class 语义 1:1）。
 *
 * 统一处理群/用户标识、管理员鉴权、敏感词审核和游戏命令回报。
 */
public abstract class CommandSupport extends BaseCommand {

    protected String groupId(GroupMessageEvent event) {
        try {
            if (event.getGroupOpenId() != null) return event.getGroupOpenId();
        } catch (Throwable ignored) { }
        return event.getGroupId();
    }

    protected String userId(GroupMessageEvent event) {
        try {
            if (event.getSender() != null) {
                if (event.getSender().getOpenid() != null) return event.getSender().getOpenid();
                if (event.getSender().getId() != null) return event.getSender().getId();
            }
        } catch (Throwable ignored) { }
        return "";
    }

    protected void reply(HuHoBot plugin, GroupMessageEvent event, String message) {
        QClient.sendTextToGroup(groupId(event), plugin.auditText(message));
    }

    protected void sendMessage(GroupMessageEvent event, String message) {
        QClient.sendTextToGroup(groupId(event), message);
    }

    protected void replyWithImg(HuHoBot plugin, GroupMessageEvent event, String message, String imgUrl) {
        plugin.replyWithImg(event, message, imgUrl);
    }

    /** 发送 PNG 字节数组作为图片消息。 */
    protected void replyWithImgBytes(HuHoBot plugin, GroupMessageEvent event, String text, byte[] imgBytes) {
        try {
            MessageChain message = new MessageChain();
            if (text != null && !text.trim().isEmpty()) message.text(plugin.auditText(text));
            message.image(imgBytes);
            event.sendMessage(message);
        } catch (Exception error) {
            plugin.log_error("发送图片消息失败: " + error.getMessage());
        }
    }

    /** 检查用户是否为管理员（不发送错误消息）。 */
    protected boolean isAdmin(HuHoBot plugin, GroupMessageEvent event) {
        String groupId = groupId(event);
        String userId = userId(event);
        String role = memberRole(event);
        boolean qqAdmin = "owner".equals(role) || "admin".equals(role);
        boolean manualAdmin = plugin.getAdminList().contains(userId)
            || CommandRepositories.INSTANCE.getAdministrators().contains(groupId, userId);
        AdministratorAccessMode defaultMode = AdministratorAccessMode.fromConfig(plugin.getAdminMode());
        AdministratorAccessMode configuredMode =
            CommandRepositories.INSTANCE.getGroupSettings().administratorMode(groupId, defaultMode);
        switch (configuredMode) {
            case QQ: return qqAdmin;
            case MANUAL: return manualAdmin;
            case BOTH: return qqAdmin || manualAdmin;
            default: return false;
        }
    }

    protected boolean requireAdmin(HuHoBot plugin, GroupMessageEvent event) {
        String groupId = groupId(event);
        String userId = userId(event);
        String role = memberRole(event);
        boolean qqAdmin = "owner".equals(role) || "admin".equals(role);
        boolean manualAdmin = plugin.getAdminList().contains(userId)
            || CommandRepositories.INSTANCE.getAdministrators().contains(groupId, userId);
        AdministratorAccessMode defaultMode = AdministratorAccessMode.fromConfig(plugin.getAdminMode());
        AdministratorAccessMode configuredMode =
            CommandRepositories.INSTANCE.getGroupSettings().administratorMode(groupId, defaultMode);
        boolean allowed;
        switch (configuredMode) {
            case QQ: allowed = qqAdmin; break;
            case MANUAL: allowed = manualAdmin; break;
            case BOTH: allowed = qqAdmin || manualAdmin; break;
            default: allowed = false;
        }
        if (!allowed) {
            sendMessage(event, "你没有执行此命令的管理员权限");
        }
        return allowed;
    }

    protected void executeGameCommand(HuHoBot plugin, GroupMessageEvent event, String command, boolean direct) {
        String outgoingCommand = direct
            ? command
            : "huhobot run " + groupId(event) + " " + userId(event) + " " + command;

        if (CommandBlacklistGuard.INSTANCE.isBlocked(plugin, outgoingCommand)) {
            sendMessage(event, "此命令已被管理员禁止执行");
            return;
        }

        final GroupMessageEvent fe = event;
        plugin.sendCommand(outgoingCommand).whenComplete((result, error) -> {
            if (error != null || result == null) {
                sendMessage(fe, "游戏桥接未配置或执行失败");
            } else {
                String raw = result.getRawString()
                    .replaceAll("\u001B\\[[0-9;]*m", "")
                    .replaceAll("\\[[0-9;]*m", "")
                    .replaceAll("§[0-9a-fk-orA-FK-OR]", "");
                QClient.replyText(fe, raw.trim().isEmpty() ? "已发送执行请求" : raw);
            }
        });
    }

    protected void executeCustomCommand(HuHoBot plugin, GroupMessageEvent event, String params, boolean admin) {
        String type = admin ? "adminrun" : "run";
        executeGameCommand(plugin, event,
            "huhobot " + type + " " + groupId(event) + " " + userId(event) + " " + params, true);
    }

    private String memberRole(GroupMessageEvent event) {
        try {
            if (event.getSender() != null && event.getSender().getMeta() != null) {
                String role = event.getSender().getMeta().getString("member_role");
                return role != null ? role.toLowerCase() : "";
            }
        } catch (Exception ignored) { }
        return "";
    }

    /** 静态管理员检查，供 BaseCommand.handleMessage 仅管理员命令拦截使用。 */
    public static boolean checkAdmin(HuHoBot plugin, GroupMessageEvent event) {
        String groupId;
        try {
            groupId = event.getGroupOpenId() != null ? event.getGroupOpenId() : event.getGroupId();
        } catch (Throwable ignored) {
            groupId = event.getGroupId();
        }
        String userId = "";
        try {
            if (event.getSender() != null) {
                if (event.getSender().getOpenid() != null) userId = event.getSender().getOpenid();
                else if (event.getSender().getId() != null) userId = event.getSender().getId();
            }
        } catch (Throwable ignored) { }
        String role = "";
        try {
            if (event.getSender() != null && event.getSender().getMeta() != null) {
                String r = event.getSender().getMeta().getString("member_role");
                if (r != null) role = r.toLowerCase();
            }
        } catch (Exception ignored) { }
        boolean qqAdmin = "owner".equals(role) || "admin".equals(role);
        boolean manualAdmin = plugin.getAdminList().contains(userId)
            || CommandRepositories.INSTANCE.getAdministrators().contains(groupId, userId);
        boolean permissionGroupAdmin = PermissionGroupsStore.isAdminByGroup(userId);
        AdministratorAccessMode defaultMode = AdministratorAccessMode.fromConfig(plugin.getAdminMode());
        AdministratorAccessMode configuredMode =
            CommandRepositories.INSTANCE.getGroupSettings().administratorMode(groupId, defaultMode);
        switch (configuredMode) {
            case QQ: return qqAdmin || permissionGroupAdmin;
            case MANUAL: return manualAdmin || permissionGroupAdmin;
            case BOTH: return qqAdmin || manualAdmin || permissionGroupAdmin;
            default: return false;
        }
    }
}
