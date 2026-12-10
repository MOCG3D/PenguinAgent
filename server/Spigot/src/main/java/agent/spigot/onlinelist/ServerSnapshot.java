package agent.spigot.onlinelist;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/** 在线列表渲染用服务器快照（原 KT data class，20 字段带默认 → Java 全参 + 常用重载）。 */
public final class ServerSnapshot {
    public final String serverName;
    public final int maxPlayers;
    public final int totalOnlinePlayers;
    public final List<OnlineListPlayer> players;
    public final long capturedAt;
    public final int currentPage;
    public final int totalPages;
    /** 服务器 MOTD（保留 § 颜色代码，渲染时解析成彩色）。 */
    public final String motd;
    /** 服务器图标（server-icon.png，未配置时为 null）。 */
    public final BufferedImage icon;
    /** 对外连接地址；为空表示用户尚未配置。 */
    public final String serverIp;
    public final int serverPort;
    /** 服务端品牌（Paper/Leaf/Purpur/Folia 等）。 */
    public final String brand;
    /** Bukkit/Minecraft 核心版本。 */
    public final String coreVersion;
    /** 协议版本描述（如 1.21.11 / 774）。 */
    public final String protocolVersion;
    /** ViaVersion 等插件推算出的支持版本范围；为空表示未检测到 Via。 */
    public final String viaRange;
    /** 服务器 TPS（Paper/Leaf/Folia 提供；老服务端为 null）。 */
    public final Double tps;
    /** 平均 tick 耗时（毫秒），同样仅新服务端可用。 */
    public final Double mspt;
    /** JVM 已用堆内存（MB）。 */
    public final long memoryUsedMb;
    /** JVM 最大堆内存（MB）。 */
    public final long memoryMaxMb;
    /** 地址是否为自动探测获得（渲染时可标注）。 */
    public final boolean ipAutoDetected;
    public final String configuredTitle;

    public ServerSnapshot(String serverName, int maxPlayers, int totalOnlinePlayers,
                          List<OnlineListPlayer> players, long capturedAt, int currentPage, int totalPages,
                          String motd, BufferedImage icon, String serverIp, int serverPort,
                          String brand, String coreVersion, String protocolVersion, String viaRange,
                          Double tps, Double mspt, long memoryUsedMb, long memoryMaxMb,
                          boolean ipAutoDetected, String configuredTitle) {
        this.serverName = serverName;
        this.maxPlayers = maxPlayers;
        this.totalOnlinePlayers = totalOnlinePlayers;
        this.players = players == null ? new ArrayList<>() : players;
        this.capturedAt = capturedAt;
        this.currentPage = currentPage;
        this.totalPages = totalPages;
        this.motd = motd == null ? "" : motd;
        this.icon = icon;
        this.serverIp = serverIp == null ? "" : serverIp;
        this.serverPort = serverPort;
        this.brand = brand == null ? "" : brand;
        this.coreVersion = coreVersion == null ? "" : coreVersion;
        this.protocolVersion = protocolVersion == null ? "" : protocolVersion;
        this.viaRange = viaRange == null ? "" : viaRange;
        this.tps = tps;
        this.mspt = mspt;
        this.memoryUsedMb = memoryUsedMb;
        this.memoryMaxMb = memoryMaxMb;
        this.ipAutoDetected = ipAutoDetected;
        this.configuredTitle = configuredTitle == null ? "在线列表" : configuredTitle;
    }

    /** 基础重载（其余走默认值）。 */
    public ServerSnapshot(String serverName, int maxPlayers, int totalOnlinePlayers,
                          List<OnlineListPlayer> players) {
        this(serverName, maxPlayers, totalOnlinePlayers, players,
            System.currentTimeMillis(), 1, 1, "", null, "", 25565,
            "", "", "", "", null, null, 0, 0, false, "在线列表");
    }

    public ServerSnapshot(String serverName, int maxPlayers, int totalOnlinePlayers,
                          List<OnlineListPlayer> players, long capturedAt) {
        this(serverName, maxPlayers, totalOnlinePlayers, players,
            capturedAt, 1, 1, "", null, "", 25565,
            "", "", "", "", null, null, 0, 0, false, "在线列表");
    }

    /** 测试/调用方便捷构造（与 KT 命名参数语义一致）。 */
    public ServerSnapshot(String serverName, int maxPlayers, int totalOnlinePlayers,
                          List<OnlineListPlayer> players, String brand, String coreVersion,
                          String protocolVersion, String motd) {
        this(serverName, maxPlayers, totalOnlinePlayers, players,
            System.currentTimeMillis(), 1, 1, motd, null, "", 25565,
            brand, coreVersion, protocolVersion, "", null, null, 0, 0, false, "在线列表");
    }

    /** 还原 KT copy(tps=,mspt=,memoryUsedMb=,memoryMaxMb=) 语义。 */
    public ServerSnapshot copy(Double tps, Double mspt, Long memoryUsedMb, Long memoryMaxMb) {
        return new ServerSnapshot(serverName, maxPlayers, totalOnlinePlayers, players,
            capturedAt, currentPage, totalPages, motd, icon, serverIp, serverPort,
            brand, coreVersion, protocolVersion, viaRange,
            tps != null ? tps : this.tps, mspt != null ? mspt : this.mspt,
            memoryUsedMb != null ? memoryUsedMb : this.memoryUsedMb,
            memoryMaxMb != null ? memoryMaxMb : this.memoryMaxMb,
            ipAutoDetected, configuredTitle);
    }

    public ServerSnapshot copy(Double mspt) {
        return copy(null, mspt, null, null);
    }

    /** 分页重建（等价 KT copy(players=,currentPage=,totalPages=)）。 */
    public ServerSnapshot withPage(List<OnlineListPlayer> pagedPlayers, int page, int pages) {
        return new ServerSnapshot(serverName, maxPlayers, totalOnlinePlayers, pagedPlayers,
            capturedAt, page, pages, motd, icon, serverIp, serverPort,
            brand, coreVersion, protocolVersion, viaRange,
            tps, mspt, memoryUsedMb, memoryMaxMb, ipAutoDetected, configuredTitle);
    }

    public String getServerName() { return serverName; }
    public int getMaxPlayers() { return maxPlayers; }
    public int getTotalOnlinePlayers() { return totalOnlinePlayers; }
    public List<OnlineListPlayer> getPlayers() { return players; }
    public long getCapturedAt() { return capturedAt; }
    public int getCurrentPage() { return currentPage; }
    public int getTotalPages() { return totalPages; }
    public String getMotd() { return motd; }
    public BufferedImage getIcon() { return icon; }
    public String getServerIp() { return serverIp; }
    public int getServerPort() { return serverPort; }
    public String getBrand() { return brand; }
    public String getCoreVersion() { return coreVersion; }
    public String getProtocolVersion() { return protocolVersion; }
    public String getViaRange() { return viaRange; }
    public Double getTps() { return tps; }
    public Double getMspt() { return mspt; }
    public long getMemoryUsedMb() { return memoryUsedMb; }
    public long getMemoryMaxMb() { return memoryMaxMb; }
    public boolean getIpAutoDetected() { return ipAutoDetected; }
    public String getConfiguredTitle() { return configuredTitle; }
}
