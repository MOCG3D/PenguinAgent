package kit.addonkit.detect;

import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 能力探测注册表（组件 4 的地基）。
 *
 * 用 Class.forName 探测宿主 classpath 上是否存在特定能力类：
 * 存在 → 该能力"由宿主提供"，AddonKit 不接管；
 * 不存在 → 记为"宿主缺失"，由开启的模块补齐。
 * 探测目标都是字符串常量，AddonKit 编译期不依赖 HuHoBot 任何类。
 */
public final class CapabilityReport {

    /** 能力项：id → 说明。探测目标是 HuHoBot Penguin 各版本中的真实类名。 */
    private static final Map<String, String> TARGETS = new LinkedHashMap<>();

    static {
        // Addon 脚本扩展（PenguinAgent fork 的 script_host 体系）
        TARGETS.put("addons", "agent.spigot.scripting.ScriptAddonLoader");
        // 现代化查在线（本地渲染图片：皮肤头像/分页/管理员置顶）
        TARGETS.put("online-modern", "agent.spigot.onlinelist.OnlineListPlayer");
        // 公共服务（remote-management 协议）
        TARGETS.put("remote-service", "agent.remote.RemoteManagement");
        // QQ 收发核心（QQ 桥接的前提；原版 HuHoBot 类名不同则探测失败）
        TARGETS.put("qq-core", "agent.QClient");
        // 脚本引擎：Rhino（主包内置；没有它 JS 宿主无法自建）
        TARGETS.put("js-engine", "org.mozilla.javascript.Context");
    }

    private final Plugin plugin;
    private final Map<String, Boolean> present = new LinkedHashMap<>();

    public CapabilityReport(Plugin plugin) {
        this.plugin = plugin;
    }

    public void probe() {
        for (Map.Entry<String, String> e : TARGETS.entrySet()) {
            boolean found;
            try {
                Class.forName(e.getValue(), false, plugin.getClass().getClassLoader());
                found = true;
            } catch (Throwable t) {
                found = false;
            }
            present.put(e.getKey(), found);
        }
    }

    /** 某能力是否由宿主提供。 */
    public boolean has(String id) {
        return present.getOrDefault(id, false);
    }

    public boolean missing(String id) {
        return !has(id);
    }

    public List<String> render() {
        List<String> out = new ArrayList<>();
        out.add("§b── AddonKit 能力探测报告 ──");
        out.add("§7宿主: §f" + plugin.getServer().getName() + " §7| 插件版本: §f"
                + plugin.getPluginMeta().getVersion());
        out.add("");
        for (Map.Entry<String, String> e : TARGETS.entrySet()) {
            boolean ok = has(e.getKey());
            out.add((ok ? "§a✔ " : "§c✘ ") + label(e.getKey())
                    + " §8(" + (ok ? "由宿主提供" : "宿主缺失，可由模块补齐") + ")§7");
        }
        out.add("");
        out.add("§7模块开关见 config.yml；探测在每次启动时重新进行。");
        return out;
    }

    private static String label(String id) {
        return switch (id) {
            case "addons" -> "Addon 脚本扩展";
            case "online-modern" -> "现代化查在线";
            case "remote-service" -> "公共服务协议";
            case "qq-core" -> "QQ 收发核心";
            case "js-engine" -> "JavaScript 引擎 (Rhino)";
            default -> id;
        };
    }
}
