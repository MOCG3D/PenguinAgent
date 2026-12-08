package agent.provider;

/** 白名单命令配置（原 KT data class）。 */
public final class WhiteList {
    public final String addCommand;
    public final String delCommand;

    public WhiteList(String addCommand, String delCommand) {
        this.addCommand = addCommand;
        this.delCommand = delCommand;
    }

    public String getAddCommand() { return addCommand; }
    public String getDelCommand() { return delCommand; }
}
