package agent.ai;

import agent.provider.BotShared;
import agent.state.CommandRepositories;
import agent.tools.Cancelable;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 群成员校验 —— 退群自动解绑（Java 手写版，原 Kotlin object 语义 1:1）。
 *
 * QQ 官方 Bot API 不推送普通成员退群事件（只有机器人被移出群 GROUP_DEL_ROBOT），
 * 因此无法通过事件即时解绑。这里用轮询白名单接口定期拉取各群成员列表：
 * - 绑定者 openid 仍出现在任一已配置群 → 保留绑定；
 * - 所有群都查不到 → 视为已退群/被移出，解绑并记录日志；
 * - 接口返回 11253（非白名单能力）→ 永久停用并提示管理员。
 *
 * 配置：binding.member-check.{enabled,interval-minutes,notify-group}
 */
public final class GroupMemberVerifier {
    private static final String FORBIDDEN = "11253";

    private static volatile boolean started = false;
    private static volatile boolean platformDisabled = false;
    private static volatile Cancelable timerHandle = null;

    private GroupMemberVerifier() { }

    public static void start() {
        agent.HuHoBot plugin = BotShared.getPluginOrNull();
        if (plugin == null) return;
        if (!plugin.isMemberCheckEnabled() || started || platformDisabled) return;
        long interval = Math.min(Math.max(plugin.getMemberCheckIntervalMinutes(), 5), 24 * 60) * 60_000L / 50L;
        started = true;
        timerHandle = plugin.submitTimer(interval, interval, () -> {
            if (!plugin.isMemberCheckEnabled() || platformDisabled) return;
            plugin.submitAsync(() -> {
                try {
                    verifyOnce();
                } catch (Throwable t) {
                    plugin.log_warning("群成员校验失败: " + t.getMessage());
                }
            });
        });
        plugin.log_info("退群自动解绑已启用（每 " + plugin.getMemberCheckIntervalMinutes() + " 分钟校验一次）");
    }

    public static void stop() {
        Cancelable handle = timerHandle;
        if (handle != null) handle.cancel();
        timerHandle = null;
        started = false;
    }

    /** 执行一次校验。返回解绑人数（-1 表示接口不可用）。 */
    public static int verifyOnce() {
        agent.HuHoBot plugin = BotShared.getPluginOrNull();
        if (plugin == null) return -1;
        io.github.kloping.qqbot.Starter starter = agent.QClient.getStarter();
        if (starter == null) return -1;
        java.util.List<String> groups = plugin.getGroupOpenIdList();
        if (groups.isEmpty()) return 0;

        Set<String> present = new HashSet<>();
        for (String groupOpenId : groups) {
            String cursor = "";
            int page = 0;
            while (page < 20) {
                com.alibaba.fastjson.JSONObject response;
                try {
                    String query = cursor.trim().isEmpty() ? "?limit=100" : "?limit=100&cursor=" + cursor;
                    response = GroupManagementApi.INSTANCE.request(starter, "GET",
                        "/v2/groups/" + groupOpenId + "/members" + query, null);
                } catch (Throwable t) {
                    return -1;
                }
                if (response == null) return -1;
                Integer code = response.getInteger("code");
                if (code != null && String.valueOf(code).equals(FORBIDDEN)) {
                    platformDisabled = true;
                    plugin.log_warning("群成员列表是 QQ 白名单能力（11253），退群自动解绑已停用；"
                        + "申请到该能力后重启服务器即可自动生效");
                    return -1;
                }
                com.alibaba.fastjson.JSONObject data = response.getJSONObject("data");
                if (data == null) data = response;
                com.alibaba.fastjson.JSONArray members = data.getJSONArray("members");
                if (members == null) return -1;
                for (int i = 0; i < members.size(); i++) {
                    com.alibaba.fastjson.JSONObject member = members.getJSONObject(i);
                    if (member == null) continue;
                    String openid = member.getString("member_openid");
                    if (openid == null) openid = member.getString("openid");
                    if (openid != null) present.add(openid);
                }
                String next = data.getString("next_cursor");
                cursor = next == null ? "" : next;
                if (cursor.trim().isEmpty()) break;
                page++;
                if (page >= 20) return -1; // 分页未取全，不可删绑定。
            }
        }
        if (present.isEmpty()) return 0;

        int[] unbound = {0};
        for (Map.Entry<String, agent.datapack.BindingInfo> entry
                : CommandRepositories.INSTANCE.getBindings().snapshot().entrySet()) {
            String openId = entry.getKey();
            if (present.contains(openId)) continue;
            agent.datapack.BindingInfo info = entry.getValue();
            if (CommandRepositories.INSTANCE.getBindings().removeBinding(openId)) {
                unbound[0]++;
                String displayName = info.getQqUsername().isEmpty() ? openId : info.getQqUsername();
                plugin.log_info("退群解绑: " + displayName + " 已不在任何群，绑定已解除");
                if (plugin.isMemberCheckNotifyGroup()) {
                    agent.QClient.sendTextToGroups(
                        "**退群自动解绑**\n> 用户：" + displayName + "\n"
                            + "> 已不在任何已配置群，绑定已解除",
                        "退群解绑通知");
                }
            }
        }
        if (unbound[0] > 0) plugin.log_info("本次退群校验共解绑 " + unbound[0] + " 个用户");
        return unbound[0];
    }
}
