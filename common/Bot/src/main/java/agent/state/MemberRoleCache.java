package agent.state;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 各群成员的被动角色缓存：{@code groupOpenId:memberOpenId -> owner/admin/member}。
 *
 * 群消息事件（GROUP_AT_MESSAGE_CREATE）的 author 自带 member_role，这是 QQ 已开放的能力；
 * 按钮互动事件（INTERACTION_CREATE）不带角色，「获取群成员信息」接口又是白名单能力（11253）。
 * 因此把消息里被动拿到的角色缓存下来，供审批鉴权查询。
 *
 * 角色发生变化时立即落盘（实时刷新），重启后可直接恢复。
 */
public final class MemberRoleCache {
    private final Runnable persist;
    private final Map<String, String> roles = new ConcurrentHashMap<>();

    public MemberRoleCache(Runnable persist) {
        this.persist = persist;
    }

    private static String key(String groupOpenId, String memberOpenId) {
        return groupOpenId + ":" + memberOpenId;
    }

    public String role(String groupOpenId, String memberOpenId) {
        return roles.get(key(groupOpenId, memberOpenId));
    }

    public boolean isGroupAdmin(String groupOpenId, String memberOpenId) {
        String r = role(groupOpenId, memberOpenId);
        return "owner".equals(r) || "admin".equals(r);
    }

    /** 记录角色；值有变化时立即落盘。 */
    public boolean put(String groupOpenId, String memberOpenId, String role) {
        if (groupOpenId.trim().isEmpty() || memberOpenId.trim().isEmpty() || role.trim().isEmpty()) return false;
        String normalized = role.toLowerCase();
        String previous = roles.put(key(groupOpenId, memberOpenId), normalized);
        boolean changed = previous == null || !previous.equals(normalized);
        if (changed) persist.run();
        return changed;
    }

    void replaceAll(Map<String, String> values) {
        roles.clear();
        roles.putAll(values);
    }

    Map<String, String> snapshot() {
        return new HashMap<>(roles);
    }
}
