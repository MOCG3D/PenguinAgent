package agent.addon;

import agent.events.commands.RegisteredCommand;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** HuHoBot 扩展注册中心（原 KT object 语义 1:1）。 */
public final class AddonManager {
    private static final Map<String, Addon> ADDONS = new LinkedHashMap<>();
    private static final Map<String, List<RegisteredCommand>> ADDON_COMMANDS = new LinkedHashMap<>();

    private AddonManager() { }

    /** 已注册的扩展数量。 */
    public static int size() { return ADDONS.size(); }

    /** 注册一个扩展及其命令列表。 */
    public static void register(Addon addon, List<RegisteredCommand> commands) {
        ADDONS.put(addon.name, addon);
        if (commands != null && !commands.isEmpty()) {
            List<RegisteredCommand> list = ADDON_COMMANDS.get(addon.name);
            if (list == null) { list = new ArrayList<>(); ADDON_COMMANDS.put(addon.name, list); }
            list.addAll(commands);
        }
    }

    public static void register(Addon addon) { register(addon, Collections.emptyList()); }

    /** 获取所有已注册扩展（按名称排序）。 */
    public static List<Addon> allAddons() {
        List<Addon> out = new ArrayList<>(ADDONS.values());
        out.sort(Comparator.comparing(a -> a.name));
        return out;
    }

    /** 获取指定扩展的命令列表。 */
    public static List<RegisteredCommand> commandsOf(String addonName) {
        List<RegisteredCommand> list = ADDON_COMMANDS.get(addonName);
        return list != null ? new ArrayList<>(list) : new ArrayList<>();
    }

    /** 向已注册扩展追加命令（若扩展未注册则忽略；按 command 去重）。 */
    public static void addCommand(String addonName, RegisteredCommand command) {
        if (!ADDONS.containsKey(addonName)) return;
        List<RegisteredCommand> list = ADDON_COMMANDS.get(addonName);
        if (list == null) { list = new ArrayList<>(); ADDON_COMMANDS.put(addonName, list); }
        for (RegisteredCommand existing : list) {
            if (existing.command.equals(command.command)) return;
        }
        list.add(command);
    }

    /** 检查扩展是否已注册。 */
    public static boolean contains(String name) { return ADDONS.containsKey(name); }

    /** 卸载一个扩展及其登记的命令归属（自定义命令本身在 CustomCommandRegistry，由调用方注销）。 */
    public static void unregister(String name) {
        ADDONS.remove(name);
        ADDON_COMMANDS.remove(name);
    }
}
