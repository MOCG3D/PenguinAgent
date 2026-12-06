package agent.state;

import agent.datapack.BindingInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 保存 QQ openid ↔ Minecraft 玩家名的绑定关系。
 *
 * 绑定只以 openid 为准，与 QQ 昵称、所在群都无关：同一个 openid 在任意一个群里
 * 绑定成功后，该服务器的所有群都视为已绑定（openid 相同即同一个人），
 * 玩家只需绑定一次。MC 玩家名同样全局唯一，避免多人顶替同一个角色。
 *
 * 一个 openid 可以绑定多个 MC 玩家名（上限由调用方按配置传入），
 * 每个角色还可以单独锁定，被锁定的角色无法进入服务器。
 */
public final class BindingRepository {
    private final Runnable persist;
    private final Map<String, BindingInfo> bindings = new ConcurrentHashMap<>();

    public BindingRepository(Runnable persist) {
        this.persist = persist;
    }

    public BindingInfo getBinding(String openId) {
        return bindings.get(openId);
    }

    /** 该 openid 已绑定的角色列表（按绑定顺序，第一个为主账号）。 */
    public List<String> playerNames(String openId) {
        BindingInfo info = bindings.get(openId);
        return info != null ? info.getPlayerNames() : new ArrayList<>();
    }

    /** 该 openid 是否已绑定指定角色。 */
    public boolean hasPlayer(String openId, String playerName) {
        BindingInfo info = bindings.get(openId);
        return info != null && info.hasPlayer(playerName);
    }

    /**
     * 新增一条绑定。
     *
     * 校验与写入放在同一个同步块里：两个群同时收到绑定请求时不会双双通过
     * 「还没到上限」「角色没被占用」的检查。
     *
     * @param maxBindings 该 QQ 号最多允许绑定的角色数，小于 1 时按 1 处理
     */
    public synchronized BindResult addBinding(String openId, String playerName) {
        return addBinding(openId, playerName, "", 1);
    }

    public synchronized BindResult addBinding(String openId, String playerName, String qqUsername, int maxBindings) {
        String name = playerName.trim();
        if (openId.trim().isEmpty() || name.isEmpty()) return BindResult.INVALID_NAME;
        // 逗号用于存档里的角色列表分隔，冒号用于字段分隔，控制字符会破坏 INI 行
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == ',' || c == ':' || c < ' ' || c == '\u007F') return BindResult.INVALID_NAME;
        }
        BindingInfo old = bindings.get(openId);
        if (old != null && old.hasPlayer(name)) return BindResult.ALREADY_BOUND;
        if (findByPlayerName(name) != null) return BindResult.PLAYER_TAKEN;

        List<String> players = old != null ? old.getPlayerNames() : new ArrayList<>();
        if (players.size() >= Math.max(maxBindings, 1)) return BindResult.LIMIT_REACHED;

        List<String> newPlayers = new ArrayList<>(players);
        newPlayers.add(name);
        List<String> locked = old != null ? old.getLockedPlayerNames() : new ArrayList<>();
        bindings.put(openId, new BindingInfo(
            newPlayers,
            // 换绑角色时保留用户已切换过的显示名称设置
            old != null ? old.getQqDisplayNameMode() : "QQ",
            old != null ? old.getMcDisplayNameMode() : "QQ",
            qqUsername == null || qqUsername.trim().isEmpty() ? (old != null ? old.getQqUsername() : "") : qqUsername,
            locked
        ));
        persist.run();
        return BindResult.SUCCESS;
    }

    /**
     * 移除该 openid 下的指定角色。
     *
     * 移除最后一个角色时整条记录一起删除，避免留下空记录。
     *
     * @return 该角色原本是否存在
     */
    public synchronized boolean removePlayer(String openId, String playerName) {
        BindingInfo info = bindings.get(openId);
        if (info == null) return false;
        List<String> remaining = new ArrayList<>();
        for (String p : info.getPlayerNames()) {
            if (!p.equalsIgnoreCase(playerName)) remaining.add(p);
        }
        if (remaining.size() == info.getPlayerNames().size()) return false;

        if (remaining.isEmpty()) {
            bindings.remove(openId);
        } else {
            List<String> locked = new ArrayList<>();
            for (String p : info.getLockedPlayerNames()) {
                if (!p.equalsIgnoreCase(playerName)) locked.add(p);
            }
            bindings.put(openId, new BindingInfo(remaining, info.getQqDisplayNameMode(),
                info.getMcDisplayNameMode(), info.getQqUsername(), locked));
        }
        persist.run();
        return true;
    }

    /** 移除该 openid 的全部绑定（管理员强制解绑用）。 */
    public synchronized boolean removeBinding(String openId) {
        boolean changed = bindings.remove(openId) != null;
        if (changed) persist.run();
        return changed;
    }

    /** 按 MC 玩家名查找绑定（大小写不敏感）。 */
    public Map.Entry<String, BindingInfo> findByPlayerName(String playerName) {
        for (Map.Entry<String, BindingInfo> e : bindings.entrySet()) {
            if (e.getValue().hasPlayer(playerName)) return e;
        }
        return null;
    }

    /** 按 QQ 昵称反查 openid（昵称可能被玩家改过，仅供管理命令兜底使用）。 */
    public Map.Entry<String, BindingInfo> findByQqUsername(String qqUsername) {
        for (Map.Entry<String, BindingInfo> e : bindings.entrySet()) {
            if (e.getValue().getQqUsername().equalsIgnoreCase(qqUsername)) return e;
        }
        return null;
    }

    /**
     * 按任意标识查找绑定：先按 MC 玩家名，再按 openid，最后按 QQ 昵称。
     *
     * 供管理员的强制解绑命令使用，避免用户不知道对方的 openid 时无从下手。
     */
    public Map.Entry<String, BindingInfo> find(String target) {
        String key = target.trim();
        if (key.isEmpty()) return null;
        Map.Entry<String, BindingInfo> byName = findByPlayerName(key);
        if (byName != null) return byName;
        for (Map.Entry<String, BindingInfo> e : bindings.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key)) return e;
        }
        return findByQqUsername(key);
    }

    /**
     * 锁定或解锁某个角色。
     *
     * 只能操作该 openid 自己名下的角色，调用方仍需先做归属校验。
     */
    public synchronized LockResult setLocked(String openId, String playerName, boolean locked) {
        BindingInfo info = bindings.get(openId);
        if (info == null) return LockResult.NOT_FOUND;
        String actual = null;
        for (String p : info.getPlayerNames()) {
            if (p.equalsIgnoreCase(playerName)) { actual = p; break; }
        }
        if (actual == null) return LockResult.NOT_FOUND;
        if (info.hasLockedPlayer(actual) == locked) return LockResult.UNCHANGED;

        List<String> lockedNames = new ArrayList<>();
        if (locked) {
            lockedNames.addAll(info.getLockedPlayerNames());
            lockedNames.add(actual);
        } else {
            for (String p : info.getLockedPlayerNames()) {
                if (!p.equalsIgnoreCase(actual)) lockedNames.add(p);
            }
        }
        bindings.put(openId, new BindingInfo(info.getPlayerNames(), info.getQqDisplayNameMode(),
            info.getMcDisplayNameMode(), info.getQqUsername(), lockedNames));
        persist.run();
        return LockResult.UPDATED;
    }

    /** 该 MC 玩家名是否被任意 QQ 用户锁定。 */
    public boolean isLocked(String playerName) {
        for (BindingInfo info : bindings.values()) {
            if (info.hasLockedPlayer(playerName)) return true;
        }
        return false;
    }

    /** 当前所有被锁定的 MC 玩家名。 */
    public Set<String> lockedPlayerNames() {
        Set<String> out = new java.util.LinkedHashSet<>();
        for (BindingInfo info : bindings.values()) out.addAll(info.getLockedPlayerNames());
        return out;
    }

    public boolean updateSettings(String openId, String qqMode, String mcMode) {
        BindingInfo info = bindings.get(openId);
        if (info == null) return false;
        bindings.put(openId, new BindingInfo(
            info.getPlayerNames(),
            qqMode != null ? qqMode : info.getQqDisplayNameMode(),
            mcMode != null ? mcMode : info.getMcDisplayNameMode(),
            info.getQqUsername(),
            info.getLockedPlayerNames()
        ));
        persist.run();
        return true;
    }

    public Map<String, BindingInfo> allBindings() {
        return new LinkedHashMap<>(bindings);
    }

    public void replaceAll(Map<String, BindingInfo> values) {
        bindings.clear();
        bindings.putAll(values);
    }

    public Map<String, BindingInfo> snapshot() {
        return allBindings();
    }
}
