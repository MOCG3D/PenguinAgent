package agent.events.commands;

/** 已完成注册、可用于消息分发及 QQ 指令面板同步的指令元数据（原 KT data class）。 */
public final class RegisteredCommand {
    public final String command;
    public final String describe;
    public final boolean onlyAdmin;
    /** 命令来源：null 表示内置命令，非空表示扩展名称。 */
    public final String source;

    public RegisteredCommand(String command, String describe, boolean onlyAdmin, String source) {
        this.command = command;
        this.describe = describe;
        this.onlyAdmin = onlyAdmin;
        this.source = source;
    }

    public RegisteredCommand(String command, String describe, boolean onlyAdmin) {
        this(command, describe, onlyAdmin, null);
    }

    public RegisteredCommand(String command, String describe) {
        this(command, describe, false, null);
    }

    public String getCommand() { return command; }
    public String getDescribe() { return describe; }
    public boolean getOnlyAdmin() { return onlyAdmin; }
    public boolean isOnlyAdmin() { return onlyAdmin; }
    public String getSource() { return source; }
}
