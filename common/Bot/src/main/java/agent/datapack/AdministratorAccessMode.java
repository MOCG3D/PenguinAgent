package agent.datapack;

/** 机器人管理员的判定方式。 */
public enum AdministratorAccessMode {
    QQ,
    MANUAL,
    BOTH;

    /** KT 版 fromConfig(AdminMode) 语义保留。 */
    public static AdministratorAccessMode fromConfig(agent.provider.AdminMode mode) {
        switch (mode) {
            case QQ: return QQ;
            case CONFIG: return MANUAL;
            case BOTH: return BOTH;
            default: return MANUAL;
        }
    }

    public static AdministratorAccessMode fromName(String value) {
        return AdministratorAccessMode.valueOf(value);
    }
}
