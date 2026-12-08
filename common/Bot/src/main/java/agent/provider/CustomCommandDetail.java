package agent.provider;

/** 自定义命令配置明细（原 KT data class）。 */
public final class CustomCommandDetail {
    public final String key;
    public final String command;
    public final int permission;
    public final boolean pushMenu;

    public CustomCommandDetail(String key, String command, int permission, boolean pushMenu) {
        this.key = key;
        this.command = command;
        this.permission = permission;
        this.pushMenu = pushMenu;
    }

    public CustomCommandDetail(String key, String command, int permission) {
        this(key, command, permission, true);
    }

    public String getKey() { return key; }
    public String getCommand() { return command; }
    public int getPermission() { return permission; }
    public boolean getPushMenu() { return pushMenu; }
}
