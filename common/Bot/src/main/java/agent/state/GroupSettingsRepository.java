package agent.state;

import agent.datapack.AdministratorAccessMode;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 保存每个群独立覆盖的管理员模式和全量转发开关。 */
public final class GroupSettingsRepository {
    private final Runnable persist;
    private final Map<String, AdministratorAccessMode> administratorModes = new ConcurrentHashMap<>();
    private final Map<String, Boolean> fullForwarding = new ConcurrentHashMap<>();
    private final Map<String, Boolean> motdBlocked = new ConcurrentHashMap<>();

    public GroupSettingsRepository(Runnable persist) {
        this.persist = persist;
    }

    public AdministratorAccessMode administratorMode(String groupId, AdministratorAccessMode def) {
        AdministratorAccessMode m = administratorModes.get(groupId);
        return m != null ? m : def;
    }

    public void setAdministratorMode(String groupId, AdministratorAccessMode mode) {
        if (administratorModes.put(groupId, mode) != mode) persist.run();
    }

    public boolean fullForwarding(String groupId, boolean def) {
        Boolean v = fullForwarding.get(groupId);
        return v != null ? v : def;
    }

    public void setFullForwarding(String groupId, boolean enabled) {
        if (fullForwarding.put(groupId, enabled) != enabled) persist.run();
    }

    public boolean isMotdBlocked(String groupId) {
        return Boolean.TRUE.equals(motdBlocked.get(groupId));
    }

    public void setMotdBlocked(String groupId, boolean blocked) {
        if (motdBlocked.put(groupId, blocked) != blocked) persist.run();
    }

    void replaceAll(Map<String, AdministratorAccessMode> modes, Map<String, Boolean> forwarding) {
        replaceAll(modes, forwarding, java.util.Collections.emptyMap());
    }

    void replaceAll(Map<String, AdministratorAccessMode> modes,
                    Map<String, Boolean> forwarding,
                    Map<String, Boolean> blocked) {
        administratorModes.clear();
        administratorModes.putAll(modes);
        fullForwarding.clear();
        fullForwarding.putAll(forwarding);
        motdBlocked.clear();
        motdBlocked.putAll(blocked);
    }

    Map<String, AdministratorAccessMode> administratorModeSnapshot() {
        return new java.util.HashMap<>(administratorModes);
    }

    Map<String, Boolean> fullForwardingSnapshot() {
        return new java.util.HashMap<>(fullForwarding);
    }

    Map<String, Boolean> motdBlockedSnapshot() {
        return new java.util.HashMap<>(motdBlocked);
    }
}
