package agent.state;

import agent.provider.BotShared;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 超级权限组（插件 data/permission-groups.yml）。
 *
 * 用法：在配置文件里新增一个权限组，把成员的 member_openid 填进 members，
 * 该组即可单独配置可用命令范围与是否视为管理员。命令名与 QQ 面板里的
 * 一致（不带斜杠）；`commands: []` 表示完全继承全局配置。
 */
public final class PermissionGroupsStore {
    /** 权限组（原 Kotlin data class）。 */
    public static final class Group {
        public final String name;
        public final List<String> members;
        public final List<String> commands;
        public final boolean admin;

        public Group(String name, List<String> members, List<String> commands, boolean admin) {
            this.name = name;
            this.members = members;
            this.commands = commands;
            this.admin = admin;
        }

        public String getName() { return name; }
        public List<String> getMembers() { return members; }
        public List<String> getCommands() { return commands; }
        public boolean isAdmin() { return admin; }
    }

    private static volatile List<Group> groups = Collections.emptyList();
    private static volatile File file = null;

    private PermissionGroupsStore() { }

    public static void configure(File dataFolder) {
        file = dataFolder == null ? null : new File(dataFolder, "permission-groups.yml");
        reload();
    }

    public static void reload() {
        File f = file;
        if (f == null) return;
        try {
            groups = loadGroups(f);
        } catch (Throwable error) {
            groups = Collections.emptyList();
            try {
                agent.HuHoBot plugin = BotShared.INSTANCE.getPluginOrNull();
                if (plugin != null) plugin.log_error("权限组配置加载失败: " + error.getMessage());
            } catch (Throwable ignored) { }
        }
    }

    private static List<Group> loadGroups(File f) throws Exception {
        if (!f.isFile()) {
            // 首次生成示例文件
            Map<String, Object> initial = new LinkedHashMap<>();
            initial.put("groups", new ArrayList<Object>());
            List<String> header = java.util.Arrays.asList(
                "HuHoBot 权限组配置",
                "groups 下新增权限组；members 填 member_openid（成员标识，不是群标识）；commands 空列表继承全局。",
                "可复制的双组示例见 data/guide/permission-groups.example.yml；示例不会自动启用。",
                "admin: true 会授予插件管理员能力，请勿用于普通成员；QQ 平台群管权限另行判定。"
            );
            SimpleYaml.write(f, initial, header);
            return Collections.emptyList();
        }
        Map<String, Object> root = SimpleYaml.read(f);
        Object raw = root.get("groups");
        if (!(raw instanceof List)) throw new IllegalStateException("groups 必须是列表；不用时写 groups: []");
        List<Group> out = new ArrayList<>();
        for (Object item : (List<?>) raw) {
            if (!(item instanceof Map)) continue;
            Map<?, ?> m = (Map<?, ?>) item;
            String name = String.valueOf(m.get("name") == null ? "" : m.get("name")).trim();
            if (name.isEmpty()) continue;
            List<String> members = stringList(m.get("members"));
            List<String> commands = stringList(m.get("commands"));
            String adminRaw = String.valueOf(m.get("admin") == null ? "" : m.get("admin"));
            boolean admin = Boolean.TRUE.equals(m.get("admin")) || adminRaw.equalsIgnoreCase("true");
            out.add(new Group(name, members, commands, admin));
        }
        return out;
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List)) return Collections.emptyList();
        List<String> out = new ArrayList<>();
        for (Object item : (List<?>) value) {
            String s = item == null ? "" : item.toString().trim();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }

    public static List<Group> all() {
        return groups;
    }

    /** 返回该 openid 所属的第一个权限组（一个成员可被多个组包含，按文件顺序取第一个）。 */
    public static Group groupOf(String openId) {
        if (openId == null || openId.trim().isEmpty()) return null;
        for (Group g : groups) {
            if (g.members.contains(openId)) return g;
        }
        return null;
    }

    /** openid 是否在任何权限组中。 */
    public static boolean contains(String openId) {
        return groupOf(openId) != null;
    }

    /**
     * 命令可见性判定：返回
     * - null → 该成员不在任何权限组，走全局配置；
     * - true → 权限组明确允许；
     * - false → 权限组未包含该命令。
     */
    public static Boolean commandAllowed(String openId, String command) {
        Group group = groupOf(openId);
        if (group == null) return null;
        if (group.admin || group.commands.isEmpty()) return null; // 空列表=继承全局
        for (String c : group.commands) {
            if (c.equalsIgnoreCase(command)) return Boolean.TRUE;
        }
        return Boolean.FALSE;
    }

    /** 权限组成员是否按组配置视为管理员。 */
    public static boolean isAdminByGroup(String openId) {
        Group g = groupOf(openId);
        return g != null && g.admin;
    }

    /** 供 WebUI/命令列出；返回只读快照。 */
    public static List<Group> snapshot() {
        return Collections.unmodifiableList(groups);
    }
}
