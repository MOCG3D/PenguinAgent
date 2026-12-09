package agent.spigot.onlinelist;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import kotlin.Pair;

/**
 * LuckPerms 反射桥（可选依赖；原 KT object 语义 1:1）。
 *
 * 未安装 LuckPerms 时所有方法安全返回空值；安装后提供
 * 前缀/后缀（含颜色代码）与权限组判断。全部反射调用，避免硬依赖。
 */
public final class LuckPermsBridge {
    private static final Class<?> PROVIDER_CLASS = findProviderClass();

    private LuckPermsBridge() { }

    private static Class<?> findProviderClass() {
        try {
            return Class.forName("net.luckperms.api.LuckPermsProvider");
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static boolean available() { return PROVIDER_CLASS != null; }

    private static Object provider() {
        try {
            return PROVIDER_CLASS != null ? PROVIDER_CLASS.getMethod("get").invoke(null) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object user(UUID uuid) {
        try {
            Object plugin = provider();
            if (plugin == null) return null;
            Object manager = plugin.getClass().getMethod("getUserManager").invoke(plugin);
            return manager.getClass().getMethod("getUser", UUID.class).invoke(manager, uuid);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 返回 (前缀, 后缀)，可能含 §/& 颜色代码。 */
    public static Pair<String, String> prefixSuffix(UUID uuid) {
        try {
            Object target = user(uuid);
            if (target == null) return new Pair<>("", "");
            Object cached = target.getClass().getMethod("getCachedData").invoke(target);
            Object meta = cached.getClass().getMethod("getMetaData").invoke(cached);
            Object prefix = meta.getClass().getMethod("getPrefix").invoke(meta);
            Object suffix = meta.getClass().getMethod("getSuffix").invoke(meta);
            return new Pair<>(prefix instanceof String ? (String) prefix : "",
                suffix instanceof String ? (String) suffix : "");
        } catch (Throwable ignored) {
            return new Pair<>("", "");
        }
    }

    /** 玩家是否属于配置中的任一组（主组 + 继承组）。 */
    public static boolean inGroups(UUID uuid, java.util.List<String> interesting) {
        if (interesting == null || interesting.isEmpty()) return false;
        Set<String> wanted = new LinkedHashSet<>();
        for (String group : interesting) wanted.add(group.trim().toLowerCase());
        try {
            Object target = user(uuid);
            if (target == null) return false;
            // 主组
            Object cached = target.getClass().getMethod("getCachedData").invoke(target);
            Object meta = cached.getClass().getMethod("getMetaData").invoke(cached);
            Object primary = target.getClass().getMethod("getPrimaryGroup").invoke(target);
            if (primary instanceof String && wanted.contains(((String) primary).toLowerCase())) return true;
            // 继承组：遍历节点，取 Group 类型节点的组名
            Object nodesObject = target.getClass().getMethod("getNodes").invoke(target);
            if (!(nodesObject instanceof Collection)) return false;
            for (Object node : (Collection<?>) nodesObject) {
                if (node == null) continue;
                try {
                    Object isGroup = node.getClass().getMethod("isGroup").invoke(node);
                    if (!Boolean.TRUE.equals(isGroup)) continue;
                    Object groupName = node.getClass().getMethod("getGroupName").invoke(node);
                    if (groupName instanceof String && wanted.contains(((String) groupName).toLowerCase())) {
                        return true;
                    }
                } catch (Throwable ignored) { }
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
