package agent.velocity.events;

import agent.QClient;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PostLoginEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;

/** Velocity 游戏事件 → QQ 互通（原 KT class）。 */
public class GameChat {

    @Subscribe
    public void onPlayerChat(PlayerChatEvent event) {
        QClient.broadcastGameMessage(event.getPlayer().getUsername(), event.getMessage());
    }

    @Subscribe
    public void onPlayerJoin(PostLoginEvent event) {
        QClient.broadcastPlayerJoin(event.getPlayer().getUsername());
    }

    @Subscribe
    public void onPlayerQuit(DisconnectEvent event) {
        if (event.getLoginStatus() == DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN) {
            QClient.broadcastPlayerQuit(event.getPlayer().getUsername());
        }
    }
}
