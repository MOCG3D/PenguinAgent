package agent.datapack;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 一条绑定记录。
 *
 * 绑定以 openid 为唯一标识（见 {@link agent.state.BindingRepository}），
 * 因此这里保存的是「QQ openid → MC 玩家名列表 + QQ 昵称 + 显示名称偏好」。
 *
 * 一个 QQ 号可以绑定多个游戏账号，上限由 `binding.max-bindings` 决定；
 * playerNames 按绑定先后排列，第一个即主账号，单账号服务器与旧数据里
 * 它就等于原来的 playerName。
 */
public final class BindingInfo {
    public final List<String> playerNames;
    public final String qqDisplayNameMode;
    public final String mcDisplayNameMode;
    public final String qqUsername;
    /** 已锁定的游戏账号（始终取自 playerNames，大小写与绑定时一致）。 */
    public final List<String> lockedPlayerNames;

    public BindingInfo(List<String> playerNames, String qqDisplayNameMode, String mcDisplayNameMode,
                       String qqUsername, List<String> lockedPlayerNames) {
        this.playerNames = playerNames == null ? Collections.<String>emptyList() : playerNames;
        this.qqDisplayNameMode = qqDisplayNameMode == null ? "QQ" : qqDisplayNameMode;
        this.mcDisplayNameMode = mcDisplayNameMode == null ? "QQ" : mcDisplayNameMode;
        this.qqUsername = qqUsername == null ? "" : qqUsername;
        this.lockedPlayerNames = lockedPlayerNames == null ? Collections.<String>emptyList() : lockedPlayerNames;
    }

    public BindingInfo() {
        this(new ArrayList<String>(), "QQ", "QQ", "", new ArrayList<String>());
    }

    public List<String> getPlayerNames() { return playerNames; }
    public String getQqDisplayNameMode() { return qqDisplayNameMode; }
    public String getMcDisplayNameMode() { return mcDisplayNameMode; }
    public String getQqUsername() { return qqUsername; }
    public List<String> getLockedPlayerNames() { return lockedPlayerNames; }

    /** 主账号：多账号时用于默认展示，单账号时就是唯一角色。 */
    public String getPlayerName() {
        return playerNames.isEmpty() ? "" : playerNames.get(0);
    }

    /** 是否绑定了该游戏账号（大小写不敏感）。 */
    public boolean hasPlayer(String target) {
        for (String p : playerNames) if (p.equalsIgnoreCase(target)) return true;
        return false;
    }

    /** 该游戏账号是否已被锁定（大小写不敏感）。 */
    public boolean hasLockedPlayer(String target) {
        for (String p : lockedPlayerNames) if (p.equalsIgnoreCase(target)) return true;
        return false;
    }
}
