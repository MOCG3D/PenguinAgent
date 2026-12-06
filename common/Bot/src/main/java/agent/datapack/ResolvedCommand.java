package agent.datapack;

/** 一条命令解析结果。 */
public final class ResolvedCommand {
    public final String command;
    public final String error;

    public ResolvedCommand() {
        this(null, null);
    }

    public ResolvedCommand(String command, String error) {
        this.command = command;
        this.error = error;
    }

    public String getCommand() { return command; }
    public String getError() { return error; }
}
