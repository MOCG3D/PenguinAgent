package agent.spigot.events;

import org.bukkit.entity.Entity;
import org.bukkit.entity.Projectile;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;

/**
 * 把 Bukkit 死亡事件转成中文播报文案（原 KT object）。
 *
 * 原版死亡消息取自服务端语言包，默认是英文，直接转发到 QQ 群可读性很差，
 * 因此按击杀者与死亡原因自行拼装中文描述。
 */
public final class DeathMessage {
    private DeathMessage() { }

    /** 击杀者名称：玩家击杀取玩家名，投射物取发射者；环境死亡返回 null。 */
    public static String killerOf(PlayerDeathEvent event) {
        String victim = event.getEntity().getName();
        org.bukkit.entity.Player killer = event.getEntity().getKiller();
        if (killer != null && !killer.getName().equalsIgnoreCase(victim)) {
            return killer.getName();
        }
        Entity damager = null;
        if (event.getEntity().getLastDamageCause() instanceof EntityDamageByEntityEvent) {
            damager = ((EntityDamageByEntityEvent) event.getEntity().getLastDamageCause()).getDamager();
        }
        String sourceName = damager != null ? sourceName(damager) : null;
        if (sourceName != null && !sourceName.trim().isEmpty() && !sourceName.equalsIgnoreCase(victim)) {
            return sourceName;
        }
        return null;
    }

    /** 中文死亡描述，不含死者名，可直接拼在 {name} 之后。 */
    public static String describe(PlayerDeathEvent event) {
        String killer = killerOf(event);
        if (killer != null) return "被" + killer + "杀死了";

        EntityDamageEvent last = event.getEntity().getLastDamageCause();
        EntityDamageEvent.DamageCause cause = last != null ? last.getCause() : null;
        if (cause == null) return "死了";
        switch (cause) {
            case FALL: return "从高处摔落而死";
            case LAVA: return "掉进了岩浆";
            case FIRE:
            case FIRE_TICK:
            case MELTING: return "被火烧死了";
            case HOT_FLOOR: return "被岩浆烫死了";
            case DROWNING: return "溺水而死了";
            case SUFFOCATION: return "窒息而死了";
            case VOID: return "掉进了虚空";
            case LIGHTNING: return "被闪电劈死了";
            case BLOCK_EXPLOSION:
            case ENTITY_EXPLOSION: return "被炸死了";
            case POISON:
            case WITHER:
            case MAGIC: return "中毒而死了";
            case STARVATION: return "饿死了";
            case FALLING_BLOCK: return "被掉落的方块砸死了";
            case THORNS: return "被荆棘刺死了";
            case FLY_INTO_WALL: return "撞墙死了";
            default: return "死了";
        }
    }

    private static String sourceName(Entity damager) {
        if (damager instanceof Projectile) {
            Object shooter = ((Projectile) damager).getShooter();
            if (shooter instanceof Entity) return ((Entity) shooter).getName();
            return null;
        }
        return damager.getName();
    }
}
