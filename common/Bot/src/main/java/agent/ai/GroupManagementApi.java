package agent.ai;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import io.github.kloping.qqbot.Starter;
import java.io.ByteArrayOutputStream;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * QQ 群管理 API 封装（Java 手写版，原 Kotlin object 语义 1:1）。
 * 所有方法通过 HTTP 直接调用 QQ 开放平台 v2 接口。
 */
public final class GroupManagementApi {
    private static final String API_BASE = "https://api.sgroup.qq.com";

    private GroupManagementApi() { }

    public static JSONObject request(Starter starter, String method, String path) {
        return request(starter, method, path, null);
    }

    public static JSONObject request(Starter starter, String method, String path, JSONObject body) {
        try {
            URL url = new URL(API_BASE + path);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            // 统一使用 SDK 的 getHeaders()，确保 Authorization 和 X-Union-Appid 都正确
            io.github.kloping.qqbot.Start0 start0 = starter.APPLICATION.INSTANCE
                .getContextManager().getContextEntity(io.github.kloping.qqbot.Start0.class);
            for (Map.Entry<String, String> e : start0.getHeaders().entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setDoOutput(body != null);
            if (body != null) {
                OutputStreamWriter w = new OutputStreamWriter(conn.getOutputStream(), StandardCharsets.UTF_8);
                w.write(body.toJSONString());
                w.close();
            }
            int status = conn.getResponseCode();
            java.io.InputStream stream = status >= 200 && status <= 299 ? conn.getInputStream() : conn.getErrorStream();
            String text = "";
            if (stream != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = stream.read(buf)) > 0) out.write(buf, 0, n);
                stream.close();
                text = new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
            conn.disconnect();
            // QQ recall succeeds with HTTP 200 and an empty body.
            if (status >= 200 && status <= 299 && text.trim().isEmpty()) return new JSONObject();
            JSONObject resp = null;
            try { resp = JSON.parseObject(text); } catch (Throwable ignored) { }
            Integer apiCode = resp != null
                ? (resp.getInteger("code") != null ? resp.getInteger("code") : resp.getInteger("err_code"))
                : null;
            if (status < 200 || status > 299 || resp == null || (apiCode != null && apiCode != 0)) {
                String code = apiCode != null ? String.valueOf(apiCode) : String.valueOf(status);
                String msg = resp != null
                    ? (resp.getString("message") != null ? resp.getString("message") : resp.getString("msg"))
                    : null;
                throw new RuntimeException("API 错误 [" + code + "]: " + (msg != null ? msg : "未知错误"));
            }
            return resp;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    // ── 群信息 ──

    public static JSONObject getGroupInfo(Starter starter, String groupOpenId) {
        return request(starter, "GET", "/v2/groups/" + groupOpenId + "/info");
    }

    public static JSONObject getBotState(Starter starter, String groupOpenId) {
        return request(starter, "GET", "/v2/groups/" + groupOpenId + "/bot_state");
    }

    /** 获取用户基本信息（官方 20261116 新增：GET /v2/users/{user_openid}/info）。 */
    public static JSONObject getUserInfo(Starter starter, String userOpenId) {
        return request(starter, "GET", "/v2/users/" + userOpenId + "/info");
    }

    /**
     * 机器人管理员权限校验（bot_state.admin_permissions）。
     * 权限项固定 3 个：remove_member / recall_others_message / at_all_members。
     * @return true=该项权限已获群主授权；查询失败时返回 false（保守拒绝高风险操作）。
     */
    public static boolean hasAdminPermission(Starter starter, String groupOpenId, String permissionKey) {
        try {
            JSONObject state = getBotState(starter, groupOpenId);
            JSONObject perms = state != null ? state.getJSONObject("admin_permissions") : null;
            if (perms == null) return false;
            JSONObject item = perms.getJSONObject(permissionKey);
            if (item == null) {
                // 兼容数组形态 [{key, authorized}] 或直接布尔
                Object raw = perms.get(permissionKey);
                if (raw instanceof Boolean) return (Boolean) raw;
                return false;
            }
            Object auth = item.get("authorized");
            if (auth instanceof Boolean) return (Boolean) auth;
            Object status = item.get("status");
            return "authorized".equals(status) || "granted".equals(status);
        } catch (Exception e) {
            return false;
        }
    }

    // ── 群成员 ──

    /** 查询群成员在当前群里的身份。返回 null 表示查询失败（不抛异常）。 */
    public static String getMemberRole(Starter starter, String groupOpenId, String memberOpenId) {
        try {
            JSONObject resp = request(starter, "GET", "/v2/groups/" + groupOpenId + "/members/" + memberOpenId);
            String role = resp.getString("member_role");
            return role != null ? role : resp.getString("role");
        } catch (Exception e) {
            return null;
        }
    }

    // ── 入群申请 ──

    public static JSONObject getJoinRequests(Starter starter, String groupOpenId, String cursor, int limit) {
        StringBuilder query = new StringBuilder();
        if (cursor != null && !cursor.isEmpty()) query.append("cursor=").append(cursor);
        if (limit != 20) query.append(query.length() > 0 ? "&" : "").append("limit=").append(limit);
        String q = query.length() > 0 ? "?" + query : "";
        return request(starter, "GET", "/v2/groups/" + groupOpenId + "/join_request_list" + q);
    }

    public static JSONObject getJoinRequests(Starter starter, String groupOpenId) {
        return getJoinRequests(starter, groupOpenId, "", 20);
    }

    // ── 群公告 ──

    /**
     * 查询群公告列表（官方 20261211 新增）。
     * 返回公告与入群须知合并列表，按时间倒序；入群须知仅在首页出现且排在最前。
     * cursor 首页传空；limit 单页数量，默认 10，最大 50；next_cursor 为空表示没有更多。
     */
    public static JSONObject getGroupAnnounces(Starter starter, String groupOpenId, String cursor, int limit) {
        StringBuilder query = new StringBuilder();
        if (cursor != null && !cursor.isEmpty()) query.append("cursor=").append(cursor);
        if (limit > 0 && limit != 10) query.append(query.length() > 0 ? "&" : "").append("limit=").append(limit);
        String q = query.length() > 0 ? "?" + query : "";
        return request(starter, "GET", "/v2/groups/" + groupOpenId + "/announces" + q);
    }

    public static JSONObject getGroupAnnounces(Starter starter, String groupOpenId) {
        return getGroupAnnounces(starter, groupOpenId, "", 10);
    }

    public static JSONObject approveJoinRequest(Starter starter, String groupOpenId, String memberOpenId,
                                                String joinRequestId, boolean approve) {
        return approveJoinRequest(starter, groupOpenId, memberOpenId, joinRequestId, approve, "", false);
    }

    public static JSONObject approveJoinRequest(Starter starter, String groupOpenId, String memberOpenId,
                                                String joinRequestId, boolean approve, String rejectReason,
                                                boolean blacklist) {
        JSONObject body = new JSONObject();
        body.put("op", approve ? "approve" : "decline");
        body.put("join_request_id", joinRequestId);
        if (!approve && !rejectReason.isEmpty()) body.put("reject_reason", rejectReason);
        if (!approve) body.put("add_to_member_blacklist", blacklist);
        return request(starter, "POST", "/v2/groups/" + groupOpenId + "/approval_join_request/" + memberOpenId, body);
    }

    // ── 禁言 ──

    public static JSONObject getMuteStatus(Starter starter, String groupOpenId) {
        return request(starter, "GET", "/v2/groups/" + groupOpenId + "/restrict_chat_setting");
    }

    public static JSONObject setMemberMute(Starter starter, String groupOpenId,
                                           String memberOpenId, String op) {
        return setMemberMute(starter, groupOpenId, memberOpenId, op, 1);
    }

    public static JSONObject setMemberMute(Starter starter, String groupOpenId,
                                           String memberOpenId, String op, int minutes) {
        JSONObject body = new JSONObject();
        com.alibaba.fastjson.JSONArray members = new com.alibaba.fastjson.JSONArray();
        JSONObject member = new JSONObject();
        member.put("op", op);
        member.put("member_openid", memberOpenId);
        if ("add".equals(op)) {
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.add(java.util.Calendar.MINUTE, Math.min(Math.max(minutes, 1), 43200));
            java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX");
            member.put("mute_expire_at", sdf.format(cal.getTime()));
        }
        members.add(member);
        body.put("members", members);
        return request(starter, "POST", "/v2/groups/" + groupOpenId + "/restrict_chat_setting", body);
    }

    // ── 自动审批策略 ──

    public static JSONObject listAutoApprovePolicies(Starter starter, String cursor, int limit) {
        StringBuilder query = new StringBuilder();
        if (cursor != null && !cursor.isEmpty()) query.append("cursor=").append(cursor);
        if (limit != 20) query.append(query.length() > 0 ? "&" : "").append("limit=").append(limit);
        String q = query.length() > 0 ? "?" + query : "";
        return request(starter, "GET", "/v2/groups/join_approval_strategy" + q);
    }

    public static JSONObject listAutoApprovePolicies(Starter starter) {
        return listAutoApprovePolicies(starter, "", 20);
    }

    public static JSONObject createAutoApprovePolicy(Starter starter) {
        return createAutoApprovePolicy(starter, null, null, true, "");
    }

    public static JSONObject createAutoApprovePolicy(Starter starter, List<String> groupOpenIds,
                                                     List<String> groupIds, boolean enable, String remark) {
        JSONObject body = new JSONObject();
        if (groupOpenIds != null && !groupOpenIds.isEmpty()) {
            com.alibaba.fastjson.JSONArray arr = new com.alibaba.fastjson.JSONArray();
            arr.addAll(groupOpenIds);
            body.put("group_openids", arr);
        }
        if (groupIds != null && !groupIds.isEmpty()) {
            com.alibaba.fastjson.JSONArray arr = new com.alibaba.fastjson.JSONArray();
            arr.addAll(groupIds);
            body.put("group_ids", arr);
        }
        body.put("is_enable", enable ? "on" : "off");
        if (remark != null && !remark.isEmpty()) body.put("remark", remark);
        return request(starter, "POST", "/v2/groups/join_approval_strategy", body);
    }

    public static JSONObject updateAutoApprovePolicy(Starter starter, String strategyId) {
        return updateAutoApprovePolicy(starter, strategyId, null, null, null);
    }

    public static JSONObject updateAutoApprovePolicy(Starter starter, String strategyId,
                                                     Boolean enable, String remark, JSONObject groupAction) {
        JSONObject body = new JSONObject();
        if (enable != null) body.put("is_enable", enable ? "on" : "off");
        if (remark != null) body.put("remark", remark);
        if (groupAction != null) body.put("group_action", groupAction);
        return request(starter, "PATCH", "/v2/groups/join_approval_strategy/" + strategyId, body);
    }

    public static JSONObject deleteAutoApprovePolicy(Starter starter, String strategyId) {
        return request(starter, "DELETE", "/v2/groups/join_approval_strategy/" + strategyId);
    }

    public static JSONObject executeAutoApprovePolicy(Starter starter, String strategyId) {
        return request(starter, "POST", "/v2/groups/join_approval_strategy/" + strategyId + "/execute");
    }

    public static JSONObject updateWhitelistUsers(Starter starter, String strategyId,
                                                  String op, List<String> users) {
        JSONObject body = new JSONObject();
        body.put("op", op);
        com.alibaba.fastjson.JSONArray arr = new com.alibaba.fastjson.JSONArray();
        arr.addAll(users);
        body.put("whitelist_users", arr);
        return request(starter, "POST", "/v2/groups/join_approval_strategy/" + strategyId + "/whitelist_users", body);
    }

    // ── 群管理 ──

    /** 移除群成员（踢人）。返回 null 表示成功。 */
    public static String removeMember(Starter starter, String groupOpenId, String memberOpenId) {
        return removeMember(starter, groupOpenId, memberOpenId, false);
    }

    public static String removeMember(Starter starter, String groupOpenId,
                                      String memberOpenId, boolean rejectAddRequest) {
        try {
            JSONObject body = new JSONObject();
            body.put("reject_add_request", rejectAddRequest);
            JSONObject resp = request(starter, "DELETE",
                "/v2/groups/" + groupOpenId + "/members/" + memberOpenId, body);
            Integer code = resp.getInteger("code");
            if (code == null) code = resp.getInteger("err_code");
            if (code == null || code == 0) return null;
            String msg = resp.getString("message");
            return "错误码 " + code + "：" + (msg != null ? msg : "");
        } catch (Throwable error) {
            return error.getMessage() != null ? error.getMessage() : "未知错误";
        }
    }

    /** 撤回群消息。返回 null 表示成功。 */
    /** 单聊消息撤回：DELETE /v2/users/{openid}/messages/{message_id}（官方 api-v2）。 */
    public static String recallC2cMessage(Starter starter, String userOpenId, String messageId) {
        try {
            JSONObject resp = request(starter, "DELETE", "/v2/users/" + userOpenId + "/messages/" + messageId);
            Integer code = resp.getInteger("code");
            if (code == null) code = resp.getInteger("err_code");
            if (code == null || code == 0) return null;
            String msg = resp.getString("message");
            return "错误码 " + code + "：" + (msg != null ? msg : "");
        } catch (Throwable error) {
            return error.getMessage() != null ? error.getMessage() : "未知错误";
        }
    }

    public static String recallMessage(Starter starter, String groupOpenId, String messageId) {
        try {
            JSONObject resp = request(starter, "DELETE", "/v2/groups/" + groupOpenId + "/messages/" + messageId);
            Integer code = resp.getInteger("code");
            if (code == null) code = resp.getInteger("err_code");
            if (code == null || code == 0) return null;
            String msg = resp.getString("message");
            return "错误码 " + code + "：" + (msg != null ? msg : "");
        } catch (Throwable error) {
            return error.getMessage() != null ? error.getMessage() : "未知错误";
        }
    }
}
