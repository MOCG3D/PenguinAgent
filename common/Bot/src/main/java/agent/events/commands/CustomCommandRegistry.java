package agent.events.commands;

import agent.NicknameManager;
import agent.datapack.ResolvedCommand;
import agent.provider.CustomCommandDetail;
import agent.state.CommandRepositories;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 平台无关的自定义命令加载与解析器（Java 手写版，原 Kotlin object 语义 1:1）。 */
public final class CustomCommandRegistry {
    // 配置命令和运行时命令分开保存，避免 reload 时清掉第三方插件注册的命令。
    private static final ConcurrentHashMap<String, CustomCommandDetail> CONFIGURED = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CustomCommandDetail> RUNTIME = new ConcurrentHashMap<>();

    private CustomCommandRegistry() { }

    public static void replace(Iterable<CustomCommandDetail> values) {
        CONFIGURED.clear();
        for (CustomCommandDetail it : values) {
            if (it.getKey().trim().isEmpty() || it.getCommand().trim().isEmpty()) continue;
            String key = it.getKey().trim();
            CONFIGURED.put(key, new CustomCommandDetail(key, it.getCommand(), it.getPermission(), it.getPushMenu()));
        }
    }

    /** 注册一个运行时自定义命令，返回 false 表示 key 或 command 为空。 */
    public static boolean register(CustomCommandDetail value) {
        String key = value.getKey().trim();
        String command = value.getCommand().trim();
        if (key.isEmpty() || command.isEmpty()) return false;
        RUNTIME.put(key, new CustomCommandDetail(key, command, value.getPermission(), value.getPushMenu()));
        return true;
    }

    /** 注销一个运行时自定义命令。配置文件中的命令不会被此方法删除。 */
    public static boolean unregister(String key) {
        return RUNTIME.remove(key.trim()) != null;
    }

    public static void clearRuntime() {
        RUNTIME.clear();
    }

    /** 返回当前已加载的自定义命令快照，供指令面板同步等只读场景使用。 */
    public static List<CustomCommandDetail> snapshot() {
        Map<String, CustomCommandDetail> byKey = new LinkedHashMap<>();
        for (CustomCommandDetail d : CONFIGURED.values()) byKey.put(d.getKey().trim(), d);
        for (CustomCommandDetail d : RUNTIME.values()) byKey.put(d.getKey().trim(), d);
        List<CustomCommandDetail> out = new ArrayList<>(byKey.values());
        out.sort((a, b) -> a.getKey().compareTo(b.getKey()));
        return out;
    }

    /** 按配置中的 key 查找自定义命令。 */
    public static CustomCommandDetail find(String key) {
        String normalizedKey = key.trim();
        CustomCommandDetail hit = RUNTIME.get(normalizedKey);
        if (hit != null) return hit;
        hit = CONFIGURED.get(normalizedKey);
        if (hit != null) return hit;
        for (CustomCommandDetail d : RUNTIME.values()) {
            if (d.getKey().trim().equals(normalizedKey)) return d;
        }
        for (CustomCommandDetail d : CONFIGURED.values()) {
            if (d.getKey().trim().equals(normalizedKey)) return d;
        }
        return null;
    }

    public static ResolvedCommand resolve(String raw) {
        String[] parts = raw.trim().split("\\s+", 6);
        if (parts.length < 2 || !"huhobot".equals(parts[0]) || !"run".equals(parts[1]) && !"adminrun".equals(parts[1])) {
            return new ResolvedCommand(raw, null);
        }
        if (parts.length < 5) return new ResolvedCommand(null, "自定义命令参数不正确");

        boolean isAdmin = "adminrun".equals(parts[1]);
        String groupId = parts[2];
        String userId = parts[3];
        String invocation = parts[4] + (parts.length == 6 ? " " + parts[5] : "");
        String[] invocationParts = invocation.split("\\s+", 2);
        String key = invocationParts[0];
        String params = invocationParts.length > 1 ? invocationParts[1] : "";
        CustomCommandDetail detail = find(key);
        if (detail == null) return new ResolvedCommand(null, "未找到自定义命令：" + key);

        if (detail.getPermission() > 0 && !isAdmin) {
            return new ResolvedCommand(null, "此自定义命令仅管理员可执行");
        }

        String command = detail.getCommand()
            .replace("{params}", params)
            .replace("{group}", groupId)
            .replace("{user}", userId);
        // {name} = 绑定的 MC 玩家名，未绑定则返回 QQ 用户名
        agent.datapack.BindingInfo binding = CommandRepositories.INSTANCE.getBindings().getBinding(userId);
        String mcName = binding != null && binding.getPlayerName() != null
            ? binding.getPlayerName() : NicknameManager.INSTANCE.getNickname(userId);
        if (mcName == null) mcName = userId;
        command = command.replace("{name}", mcName);
        // {nickname} = 使用者的 QQ 用户名
        String qqNickname = NicknameManager.INSTANCE.getNickname(userId);
        if (qqNickname == null) qqNickname = userId;
        command = command.replace("{nickname}", qqNickname);
        String[] arguments = params.split("\\s+");
        int index = 0;
        for (String value : arguments) {
            if (value.isEmpty()) continue;
            command = command.replace("{" + index + "}", value)
                .replace("&" + (index + 1), value);
            index++;
        }
        return new ResolvedCommand(command, null);
    }
}
