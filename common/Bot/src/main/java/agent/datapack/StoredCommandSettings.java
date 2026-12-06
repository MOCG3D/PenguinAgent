package agent.datapack;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 命令状态存档结构（原 KT internal data class；跨模块共用，语义 1:1）。
 */
public final class StoredCommandSettings {
    public final Map<String, Set<String>> administrators;
    public final Map<String, Set<String>> authenticatedUsers;
    public final Map<String, AdministratorAccessMode> administratorModes;
    public final Map<String, Boolean> fullForwarding;
    /** openid → 绑定记录；同一 openid 在所有群共享同一条记录。 */
    public final Map<String, BindingInfo> bindings;
    /** `groupOpenId:memberOpenId` → member_role，供 Agent 审批鉴权使用的被动角色缓存。 */
    public final Map<String, String> memberRoles;

    public StoredCommandSettings() {
        this(new LinkedHashMap<String, Set<String>>(), new LinkedHashMap<String, Set<String>>(),
            new LinkedHashMap<String, AdministratorAccessMode>(), new LinkedHashMap<String, Boolean>(),
            new LinkedHashMap<String, BindingInfo>(), new LinkedHashMap<String, String>());
    }

    public StoredCommandSettings(Map<String, Set<String>> administrators,
                                 Map<String, AdministratorAccessMode> administratorModes,
                                 Map<String, Boolean> fullForwarding,
                                 Map<String, BindingInfo> bindings,
                                 Map<String, String> memberRoles) {
        this(administrators, Collections.<String, Set<String>>emptyMap(), administratorModes,
            fullForwarding, bindings, memberRoles);
    }

    public StoredCommandSettings(Map<String, Set<String>> administrators,
                                 Map<String, Set<String>> authenticatedUsers,
                                 Map<String, AdministratorAccessMode> administratorModes,
                                 Map<String, Boolean> fullForwarding,
                                 Map<String, BindingInfo> bindings,
                                 Map<String, String> memberRoles) {
        this.administrators = administrators == null ? Collections.<String, Set<String>>emptyMap() : administrators;
        this.authenticatedUsers = authenticatedUsers == null ? Collections.<String, Set<String>>emptyMap() : authenticatedUsers;
        this.administratorModes = administratorModes == null ? Collections.<String, AdministratorAccessMode>emptyMap() : administratorModes;
        this.fullForwarding = fullForwarding == null ? Collections.<String, Boolean>emptyMap() : fullForwarding;
        this.bindings = bindings == null ? Collections.<String, BindingInfo>emptyMap() : bindings;
        this.memberRoles = memberRoles == null ? Collections.<String, String>emptyMap() : memberRoles;
    }

    public Map<String, Set<String>> getAdministrators() { return administrators; }
    public Map<String, Set<String>> getAuthenticatedUsers() { return authenticatedUsers; }
    public Map<String, AdministratorAccessMode> getAdministratorModes() { return administratorModes; }
    public Map<String, Boolean> getFullForwarding() { return fullForwarding; }
    public Map<String, BindingInfo> getBindings() { return bindings; }
    public Map<String, String> getMemberRoles() { return memberRoles; }
}
