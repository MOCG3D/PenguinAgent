package agent.spigot.inventory;

import agent.render.ActivityStore;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;

/** 记录玩家进出（= 每日签到）、经验与称号快照、累计击杀/死亡。全部轻量、绝不抛出（原 KT class）。 */
public class ActivityListener implements Listener {
    private final ActivityStore store;
    /** 在线时长心跳：每 60 秒结算一次（防崩溃丢时长）。 */
    private final BukkitTask heartbeatTask;

    public ActivityListener(ActivityStore store) {
        this.store = store;
        BukkitTask task = null;
        try {
            org.bukkit.plugin.Plugin pl = org.bukkit.Bukkit.getPluginManager().getPlugin("HuHoBotPenguin");
            if (pl != null) {
                task = org.bukkit.Bukkit.getScheduler().runTaskTimer(pl,
                    (Runnable) () -> {
                        for (org.bukkit.entity.Player player : org.bukkit.Bukkit.getOnlinePlayers()) {
                            try { store.sessionHeartbeat(player.getUniqueId().toString()); } catch (Throwable ignored) { }
                        }
                    }, 20L * 60, 20L * 60);
            }
        } catch (Throwable ignored) { }
        this.heartbeatTask = task;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        try {
            org.bukkit.entity.Player player = event.getPlayer();
            String prefix = "";
            String suffix = "";
            try {
                org.bukkit.scoreboard.Team team = org.bukkit.Bukkit.getScoreboardManager()
                    .getMainScoreboard().getEntryTeam(player.getName());
                if (team != null) {
                    prefix = team.getPrefix() == null ? "" : team.getPrefix().replace('§', '&');
                    suffix = team.getSuffix() == null ? "" : team.getSuffix().replace('§', '&');
                }
            } catch (Throwable ignored) { }
            store.recordJoin(player.getUniqueId().toString(), player.getName(),
                player.getLevel(), player.getExp(), prefix, suffix);
            store.sessionBegin(player.getUniqueId().toString());
            try {
                // 血量上限：兼容 1.20.x(GENERIC_MAX_HEALTH) 与 1.21.2+(MAX_HEALTH) 枚举名
                double maxHealth = player.getHealth();
                try {
                    org.bukkit.attribute.Attribute attr = org.bukkit.Registry.ATTRIBUTE
                        .get(org.bukkit.NamespacedKey.minecraft("max_health"));
                    if (attr != null && player.getAttribute(attr) != null) {
                        maxHealth = player.getAttribute(attr).getValue();
                    }
                } catch (Throwable ignored) { }
                // 权限组：使用计分板队伍名（多数服务器将 LuckPerms 组同步到 team）
                String permGroup = "";
                try {
                    org.bukkit.scoreboard.Team team = org.bukkit.Bukkit.getScoreboardManager()
                        .getMainScoreboard().getEntryTeam(player.getName());
                    if (team != null) permGroup = team.getName();
                } catch (Throwable ignored) { }
                store.recordHealthAndGroup(player.getUniqueId().toString(), player.getHealth(), maxHealth, permGroup);
            } catch (Throwable ignored) { }
        } catch (Throwable ignored) { }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        try {
            org.bukkit.entity.Player player = event.getPlayer();
            String prefix = "";
            String suffix = "";
            try {
                org.bukkit.scoreboard.Team team = org.bukkit.Bukkit.getScoreboardManager()
                    .getMainScoreboard().getEntryTeam(player.getName());
                if (team != null) {
                    prefix = team.getPrefix() == null ? "" : team.getPrefix().replace('§', '&');
                    suffix = team.getSuffix() == null ? "" : team.getSuffix().replace('§', '&');
                }
            } catch (Throwable ignored) { }
            store.recordProfile(player.getUniqueId().toString(), player.getName(),
                player.getLevel(), player.getExp(), prefix, suffix);
            store.sessionEnd(player.getUniqueId().toString());
        } catch (Throwable ignored) { }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(EntityDeathEvent event) {
        if (!(event.getEntity() instanceof org.bukkit.entity.Player)) return;
        org.bukkit.entity.Player victim = (org.bukkit.entity.Player) event.getEntity();
        String reason = "";
        try {
            if (event instanceof org.bukkit.event.entity.PlayerDeathEvent
                && ((org.bukkit.event.entity.PlayerDeathEvent) event).getDeathMessage() != null) {
                reason = ((org.bukkit.event.entity.PlayerDeathEvent) event).getDeathMessage().toString();
            }
        } catch (Throwable ignored) { }
        try { store.recordDeath(victim.getUniqueId().toString()); } catch (Throwable ignored) { }
        try { store.recordDeathEvent(victim.getUniqueId().toString(), reason); } catch (Throwable ignored) { }
        org.bukkit.entity.Player killer = null;
        try { killer = victim.getKiller(); } catch (Throwable ignored) { }
        if (killer == null || killer == victim) return;
        try { store.recordKill(killer.getUniqueId().toString()); } catch (Throwable ignored) { }
        try {
            org.bukkit.inventory.ItemStack item = killer.getInventory().getItemInMainHand();
            String name;
            if (item.hasItemMeta() && item.getItemMeta().hasDisplayName()) {
                name = item.getItemMeta().getDisplayName().toString().replaceAll("§.", "");
            } else {
                name = item.getType().toString().toLowerCase().replace('_', ' ');
            }
            if (name.isBlank()) name = item.getType().toString();
            String weapon = "· ⚔ " + name;
            store.recordKillEvent(killer.getUniqueId().toString(), "击杀了 " + victim.getName() + " " + weapon);
        } catch (Throwable ignored) { }
    }
}
