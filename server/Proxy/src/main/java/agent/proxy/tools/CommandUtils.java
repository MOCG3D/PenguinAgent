package agent.proxy.tools;

/**
 * Proxy 命令路由结果与解析工具（原 KT data class + object）。
 * serverName 为空时在代理本地执行；否则通过 Redis 发送到指定子服。
 */
public final class CommandUtils {

    /** 路由结果（原 KT data class）。 */
    public static final class ParsedCommand {
        public final String serverName;
        public final String command;

        public ParsedCommand(String serverName, String command) {
            this.serverName = serverName;
            this.command = command;
        }

        public String getServerName() { return serverName; }
        public String getCommand() { return command; }
    }

    private CommandUtils() { }

    /** 以第一个冒号分割 `服务器名:命令`，命令中的后续冒号保持不变。 */
    public static ParsedCommand splitCommand(String rawCommand) {
        if (rawCommand == null) return new ParsedCommand(null, "");
        int colon = rawCommand.indexOf(':');
        if (colon < 0) return new ParsedCommand(null, rawCommand);
        String serverName = rawCommand.substring(0, colon).trim();
        if (serverName.isEmpty()) return new ParsedCommand(null, rawCommand);
        String command = rawCommand.substring(colon + 1);
        while (command.startsWith(" ")) command = command.substring(1);
        return new ParsedCommand(serverName, command);
    }
}
