package agent.allay;

import agent.QClient;
import java.util.regex.Pattern;
import org.allaymc.api.eventbus.EventHandler;
import org.allaymc.api.eventbus.event.player.PlayerChatEvent;
import org.allaymc.api.eventbus.event.server.PlayerJoinEvent;
import org.allaymc.api.eventbus.event.server.PlayerQuitEvent;

/**
 * 游戏事件 → QQ 互通管线（Allay）。
 * Allay 事件走注解注册（EventBus.registerListener 扫描 @EventHandler）。
 */
public final class GameEvents {
    private static final Pattern SECTION_COLOUR = Pattern.compile("§.");
    private static final Pattern AMP_COLOUR = Pattern.compile("&[0-9a-fk-orA-FK-OR]");

    private GameEvents() { }

    public static void registerAll(HuHoBotAllay bot) {
        org.allaymc.api.server.Server.getInstance().getEventBus().registerListener(bot);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        HuHoBotAllay bot = HuHoBotAllay.getInstance();
        agent.provider.PlayerEventFormat fmt = bot.getPlayerEventFormat();
        if (!fmt.getJoinEnabled() && !fmt.getAlwaysForward()) return;
        String name = playerName(event.getPlayer());
        if (bot.getActivityStore() != null) {
            try {
                bot.getActivityStore().recordJoin(name, name, 0, 0.0, "", "");
                bot.getActivityStore().sessionBegin(name);
            } catch (Throwable ignored) { }
        }
        if (QClient.getStarter() != null) QClient.broadcastPlayerJoin(name);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        HuHoBotAllay bot = HuHoBotAllay.getInstance();
        agent.provider.PlayerEventFormat fmt = bot.getPlayerEventFormat();
        if (!fmt.getQuitEnabled() && !fmt.getAlwaysForward()) return;
        String name = playerName(event.getPlayer());
        if (bot.getActivityStore() != null) {
            try { bot.getActivityStore().sessionEnd(name); } catch (Throwable ignored) { }
        }
        if (QClient.getStarter() != null) QClient.broadcastPlayerQuit(name);
    }

    @EventHandler
    public void onChat(PlayerChatEvent event) {
        HuHoBotAllay bot = HuHoBotAllay.getInstance();
        agent.provider.ChatFormat fmt = bot.getChatFormat();
        String message = event.getMessage();
        if (!fmt.getStartWith().isEmpty() && !message.startsWith(fmt.getStartWith())) return;
        if (!fmt.getStartWith().isEmpty()) message = message.substring(fmt.getStartWith().length());
        if (fmt.getStripColourCodes()) {
            message = AMP_COLOUR.matcher(SECTION_COLOUR.matcher(message).replaceAll("")).replaceAll("");
        }
        if (message.trim().isEmpty()) return;
        if (QClient.getStarter() != null) {
            QClient.broadcastGameMessage(playerName(event.getPlayer()), message);
        }
    }

    private static String playerName(Object player) {
        for (String method : new String[]{"getOriginName", "getName"}) {
            try {
                Object result = player.getClass().getMethod(method).invoke(player);
                if (result instanceof String && !((String) result).isEmpty()) return (String) result;
            } catch (Exception ignored) { }
        }
        return "unknown";
    }
}
