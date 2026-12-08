package agent.provider;

/**
 * 管理员模式（原 KT enum 语义 1:1）。
 * from() 为 Java static，KT 调用方 AdminMode.from(...) 与 Java 调用方均兼容。
 */
public enum AdminMode {
    /** 仅 QQ 号（见 ConfigProvider.getAdminList）生效 */
    QQ("qq"),

    /** 仅通过配置文件指定的管理员生效 */
    CONFIG("config"),

    /** 两者皆可 */
    BOTH("both");

    public final String value;

    AdminMode(String value) { this.value = value; }

    public String getValue() { return value; }

    public static AdminMode from(String value) {
        if (value == null) return null;
        for (AdminMode mode : values()) {
            if (mode.value.equalsIgnoreCase(value)) return mode;
        }
        return null;
    }
}
