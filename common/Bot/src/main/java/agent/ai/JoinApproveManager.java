package agent.ai;

import agent.provider.BotShared;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.ArrayList;
import java.util.List;
import io.github.kloping.qqbot.Starter;

/**
 * 入群自动审批（Java 手写版，原 Kotlin object 语义 1:1）。
 *
 * QQ 官方机器人对群聊没有"成员变动"事件，只能轮询 getJoinRequests（白名单能力，
 * 普通 bot 返回 11253 —— 一旦确认不可用就永久停用轮询）。
 */
public final class JoinApproveManager {
    private static final String DISABLE_REASON_11253 = "11253";

    private static volatile boolean platformDisabled = false;
    private static volatile boolean timerStarted = false;
    private static volatile agent.tools.Cancelable timerHandle = null;

    private JoinApproveManager() { }

    public static void start() {
        agent.HuHoBot plugin = BotShared.getPluginOrNull();
        if (plugin == null) return;
        if (!plugin.isJoinApproveEnabled() || timerStarted || platformDisabled) return;
        long interval = Math.min(Math.max(plugin.getJoinApproveIntervalSeconds(), 10), 600) * 20;
        timerStarted = true;
        timerHandle = plugin.submitTimer(interval, interval, () -> {
            if (!plugin.isJoinApproveEnabled() || platformDisabled) return;
            pollOnce();
        });
        plugin.log_info("入群自动审批已启用（每 " + interval / 20 + " 秒轮询一次）");
    }

    public static void stop() {
        agent.tools.Cancelable handle = timerHandle;
        if (handle != null) handle.cancel();
        timerHandle = null;
        timerStarted = false;
    }

    /** 轮询所有已配置群的待审申请，按策略审批。 */
    public static void pollOnce() {
        agent.HuHoBot plugin = BotShared.getPluginOrNull();
        if (plugin == null) return;
        Starter starter = agent.QClient.getStarter();
        if (starter == null) return;
        List<JSONObject> strategies = plugin.getJoinApproveStrategies();
        if (strategies.isEmpty()) return;
        for (String groupOpenId : plugin.getGroupOpenIdList()) {
            JSONObject resp;
            try {
                resp = GroupManagementApi.getJoinRequests(starter, groupOpenId);
            } catch (Throwable error) {
                if ((error.getMessage() == null ? "" : error.getMessage()).contains(DISABLE_REASON_11253)) {
                    platformDisabled = true;
                    plugin.log_info("入群审批接口不可用（QQ 白名单能力），自动审批已停用");
                }
                continue;
            }
            JSONObject data = resp.getJSONObject("data");
            if (data == null) data = resp;
            JSONArray requests = data.getJSONArray("join_requests");
            if (requests == null) requests = data.getJSONArray("requests");
            if (requests == null) requests = data.getJSONArray("items");
            if (requests == null) continue;
            for (int i = 0; i < requests.size(); i++) {
                JSONObject request = requests.getJSONObject(i);
                if (request != null) handleRequest(starter, groupOpenId, request, strategies, plugin);
            }
        }
    }

    private static void handleRequest(Starter starter, String groupOpenId, JSONObject request,
                                      List<JSONObject> strategies, agent.HuHoBot plugin) {
        String applicant = request.getString("member_openid");
        if (applicant == null) applicant = request.getString("openid");
        if (applicant == null) return;
        String requestId = request.getString("join_request_id");
        if (requestId == null) requestId = request.getString("request_id");
        if (requestId == null) return;
        Integer status = request.getInteger("status");
        if (status == null) status = request.getInteger("request_status");
        if (status != null && status != 0 && status != 1) return;

        for (JSONObject strategy : strategies) {
            String mode = strategy.getString("mode");
            if (mode == null) continue;
            mode = mode.trim().toLowerCase();
            if (!"allow".equals(mode) && !"deny".equals(mode)) continue;
            List<String> openids = new ArrayList<>();
            JSONArray openidsArr = strategy.getJSONArray("openids");
            if (openidsArr != null) {
                for (Object o : openidsArr) {
                    if (o != null) openids.add(String.valueOf(o));
                }
            }
            openids.removeIf(s -> s.trim().isEmpty());
            if (!openids.isEmpty() && !openids.contains(applicant)) continue;
            boolean approve = "allow".equals(mode);
            try {
                GroupManagementApi.approveJoinRequest(starter, groupOpenId, applicant, requestId, approve,
                    strategy.getString("reject-reason") == null ? "" : strategy.getString("reject-reason"),
                    false);
                plugin.log_info("入群申请已自动" + (approve ? "通过" : "拒绝") + ": " + applicant
                    + "（策略 " + strategy.getString("name") + "）");
            } catch (Throwable error) {
                plugin.log_warning("入群自动审批失败(" + applicant + "): " + error.getMessage());
            }
            return; // 第一条命中的策略生效
        }
    }
}
