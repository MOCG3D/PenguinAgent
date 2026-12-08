package agent.provider;

/** MOTD 查询配置（原 KT data class）。 */
public final class Motd {
    public final String serverIP;
    public final int serverPort;
    public final String api;
    public final String text;
    public final boolean postImg;
    public final boolean useMarkdown;

    public Motd(String serverIP, int serverPort, String api, String text, boolean postImg, boolean useMarkdown) {
        this.serverIP = serverIP;
        this.serverPort = serverPort;
        this.api = api;
        this.text = text;
        this.postImg = postImg;
        this.useMarkdown = useMarkdown;
    }

    public String getServerIP() { return serverIP; }
    public int getServerPort() { return serverPort; }
    public String getApi() { return api; }
    public String getText() { return text; }
    public boolean getPostImg() { return postImg; }
    public boolean getUseMarkdown() { return useMarkdown; }
}
