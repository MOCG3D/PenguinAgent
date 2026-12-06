package agent.state;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 保存各群手动添加的机器人管理员。 */
public final class AdministratorRepository {
    private final Runnable persist;
    private final Map<String, Set<String>> usersByGroup = new ConcurrentHashMap<>();

    public AdministratorRepository(Runnable persist) {
        this.persist = persist;
    }

    public boolean contains(String groupId, String userId) {
        Set<String> users = usersByGroup.get(groupId);
        return users != null && users.contains(userId);
    }

    public boolean add(String groupId, String userId) {
        boolean changed = usersByGroup
            .computeIfAbsent(groupId, k -> ConcurrentHashMap.newKeySet())
            .add(userId);
        if (changed) persist.run();
        return changed;
    }

    public boolean remove(String groupId, String userId) {
        Set<String> users = usersByGroup.get(groupId);
        boolean changed = users != null && users.remove(userId);
        Set<String> after = usersByGroup.get(groupId);
        if (after == null || after.isEmpty()) usersByGroup.remove(groupId);
        if (changed) persist.run();
        return changed;
    }

    void replaceAll(Map<String, Set<String>> values) {
        usersByGroup.clear();
        for (Map.Entry<String, Set<String>> e : values.entrySet()) {
            Set<String> set = ConcurrentHashMap.newKeySet();
            set.addAll(e.getValue());
            usersByGroup.put(e.getKey(), set);
        }
    }

    Map<String, Set<String>> snapshot() {
        Map<String, Set<String>> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> e : usersByGroup.entrySet()) {
            out.put(e.getKey(), new java.util.LinkedHashSet<>(e.getValue()));
        }
        return out;
    }
}
