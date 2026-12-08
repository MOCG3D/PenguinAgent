package agent.nukkit;

import agent.QClient;
import java.util.regex.Pattern;

/** 游戏事件 → QQ 互通管线。格式化口径与 Spigot 版一致（chat-format / player-events.* 配置）。 */
public final class GameEvents {
    private static final Pattern SECTION_COLOUR = Pattern.compile("§.");
    private static final Pattern AMP_COLOUR = Pattern.compile("&[0-9a-fk-orA-FK-OR]");

    private GameEvents() { }

    public static void onJoin(HuHoBotNukkit bot, String playerName) {
        agent.provider.PlayerEventFormat fmt = bot.getPlayerEventFormat();
        if (!fmt.getJoinEnabled() && !fmt.getAlwaysForward()) return;
        agent.monitor.OnlineHistoryStore.record(1);
        if (QClient.getStarter() != null) QClient.broadcastPlayerJoin(playerName);
    }

    public static void onQuit(HuHoBotNukkit bot, String playerName) {
        agent.provider.PlayerEventFormat fmt = bot.getPlayerEventFormat();
        if (!fmt.getQuitEnabled() && !fmt.getAlwaysForward()) return;
        agent.monitor.OnlineHistoryStore.record(-1);
        if (QClient.getStarter() != null) QClient.broadcastPlayerQuit(playerName);
    }

    public static void onChat(HuHoBotNukkit bot, String playerName, String rawMessage) {
        agent.provider.ChatFormat fmt = bot.getChatFormat();
        String message = rawMessage;
        if (!fmt.getStartWith().isEmpty() && !message.startsWith(fmt.getStartWith())) return;
        if (!fmt.getStartWith().isEmpty()) message = message.substring(fmt.getStartWith().length());
        if (fmt.getStripColourCodes()) {
            message = AMP_COLOUR.matcher(SECTION_COLOUR.matcher(message).replaceAll("")).replaceAll("");
        }
        if (message.trim().isEmpty()) return;
        agent.chatlog.ChatLogStore.record(new agent.chatlog.ChatLogStore.Entry(
            playerName, playerName, message, System.currentTimeMillis()));
        if (QClient.getStarter() != null) QClient.broadcastGameMessage(playerName, message);
    }

    public static void onDeath(HuHoBotNukkit bot, String playerName, String deathMessage) {
        agent.provider.PlayerEventFormat fmt = bot.getPlayerEventFormat();
        if (!fmt.getDeathEnabled()) return;
        // PNX 的死亡消息多为翻译键；尽力使用原文，其余交给通用格式
        String message = deathMessage == null || deathMessage.trim().isEmpty() ? "死亡了" : deathMessage;
        if (QClient.getStarter() != null) {
            QClient.broadcastPlayerDeath(playerName, message, null, null);
        }
    }
}
