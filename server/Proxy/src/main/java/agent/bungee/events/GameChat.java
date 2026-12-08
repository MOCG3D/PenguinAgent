package agent.bungee.events;

import agent.QClient;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.event.ChatEvent;
import net.md_5.bungee.api.event.PlayerDisconnectEvent;
import net.md_5.bungee.api.event.PostLoginEvent;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.event.EventHandler;

/** BungeeCord 游戏事件 → QQ 互通（原 KT class）。 */
public class GameChat implements Listener {

    @EventHandler
    public void onPlayerChat(ChatEvent event) {
        if (event.isCommand() || event.isProxyCommand()) return;
        if (event.getSender() instanceof ProxiedPlayer) {
            QClient.broadcastGameMessage(((ProxiedPlayer) event.getSender()).getName(), event.getMessage());
        }
    }

    @EventHandler
    public void onPlayerJoin(PostLoginEvent event) {
        QClient.broadcastPlayerJoin(event.getPlayer().getName());
    }

    @EventHandler
    public void onPlayerQuit(PlayerDisconnectEvent event) {
        QClient.broadcastPlayerQuit(event.getPlayer().getName());
    }
}
