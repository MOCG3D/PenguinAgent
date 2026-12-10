package agent.spigot.onlinelist;

/** 在线列表渲染用玩家快照（主线程快照，不可变；原 KT data class）。 */
public final class OnlineListPlayer {
    public final String name;
    public final String uuid;
    public final String skinUrl;
    public final boolean administrator;
    /** LuckPerms 前缀（可能含颜色代码）；空 = 无。 */
    public final String prefix;
    /** LuckPerms 后缀（可能含颜色代码）；空 = 无。 */
    public final String suffix;
    /** 头像直链（如 mc-heads 头像 API）；下载后直接使用，不做皮肤裁剪。 */
    public final String headUrl;
    /** 玩家延迟（毫秒）；-1 表示未知。 */
    public final int pingMs;
    /** 实际服务器显示名（TAB/聊天组件可提供）；空时按前缀+原名+后缀组合。 */
    public final String displayName;

    public OnlineListPlayer(String name, String uuid, String skinUrl, boolean administrator,
                            String prefix, String suffix, String headUrl, int pingMs, String displayName) {
        this.name = name;
        this.uuid = uuid;
        this.skinUrl = skinUrl;
        this.administrator = administrator;
        this.prefix = prefix == null ? "" : prefix;
        this.suffix = suffix == null ? "" : suffix;
        this.headUrl = headUrl == null ? "" : headUrl;
        this.pingMs = pingMs;
        this.displayName = displayName == null ? "" : displayName;
    }

    public OnlineListPlayer(String name, String uuid, String skinUrl, boolean administrator) {
        this(name, uuid, skinUrl, administrator, "", "", "", -1, "");
    }

    public OnlineListPlayer(String name, String uuid, String skinUrl, boolean administrator, String prefix) {
        this(name, uuid, skinUrl, administrator, prefix, "", "", -1, "");
    }

    public OnlineListPlayer(String name, String uuid, String skinUrl, boolean administrator,
                            String prefix, String suffix) {
        this(name, uuid, skinUrl, administrator, prefix, suffix, "", -1, "");
    }

    /** 还原 KT copy(prefix=,suffix=) 语义。 */
    public OnlineListPlayer copyWith(String newPrefix, String newSuffix) {
        return new OnlineListPlayer(name, uuid, skinUrl, administrator,
            newPrefix, newSuffix, headUrl, pingMs, displayName);
    }

    /** 还原 KT copy(skinUrl=) 语义。 */
    public OnlineListPlayer copySkinUrl(String newSkinUrl) {
        return new OnlineListPlayer(name, uuid, newSkinUrl, administrator,
            prefix, suffix, headUrl, pingMs, displayName);
    }

    public String getName() { return name; }
    public String getUuid() { return uuid; }
    public String getSkinUrl() { return skinUrl; }
    public boolean getAdministrator() { return administrator; }
    public String getPrefix() { return prefix; }
    public String getSuffix() { return suffix; }
    public String getHeadUrl() { return headUrl; }
    public int getPingMs() { return pingMs; }
    public String getDisplayName() { return displayName; }
}
