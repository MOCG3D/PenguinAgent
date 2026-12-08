package agent.ai;

import agent.HuHoBot;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Agent Pro 模式工具集：让 AI 实时编写扩展 → 热加载 → 直接可用。
 *
 * 仅当配置 agent-pro.enabled 且平台提供 ExtensionBridge 时对 AI 可见。
 * 全部操作带崩溃应对：写入前备份、加载失败自动回滚、单个扩展失败不影响主进程。
 */
public final class AgentProTools {
    public static final String TOOL_LIST = "pro_list_extensions";
    public static final String TOOL_READ = "pro_read_extension";
    public static final String TOOL_WRITE = "pro_write_extension";
    public static final String TOOL_RELOAD = "pro_reload_extension";
    public static final String TOOL_UNLOAD = "pro_unload_extension";
    public static final String TOOL_DELETE = "pro_delete_extension";
    public static final String TOOL_STATUS = "pro_status";

    private static final int MAX_CODE_CHARS = 256 * 1024;
    private static final int MAX_NAME_CHARS = 64;

    private AgentProTools() { }

    /** Agent Pro 工具对 AI 是否可用。 */
    public static boolean available(HuHoBotLike plugin) {
        return plugin != null && plugin.isAgentProEnabled() && plugin.getExtensionBridge() != null;
    }

    /** HuHoBot 直传重载（防御：JDK Proxy 动态实现下 default 方法可能返回 null）。 */
    public static boolean available(HuHoBot plugin) {
        if (plugin == null) return false;
        try {
            Object enabled = plugin.isAgentProEnabled();
            if (!Boolean.TRUE.equals(enabled)) return false;
            return plugin.getExtensionBridge() != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** 平台侧最小依赖视图（避免 common 直接依赖平台类型）。 */
    public interface HuHoBotLike {
        boolean isAgentProEnabled();

        ExtensionBridge getExtensionBridge();
    }

    /** 把 HuHoBot 适配为工具层依赖（平台接口继承本接口即可直传）。 */
    public static HuHoBotLike like(final HuHoBot plugin) {
        return new HuHoBotLike() {
            @Override
            public boolean isAgentProEnabled() { return plugin.isAgentProEnabled(); }

            @Override
            public ExtensionBridge getExtensionBridge() { return plugin.getExtensionBridge(); }
        };
    }

    /** 全部 Agent Pro 工具定义（function calling schema）。 */
    public static JSONArray definitions() {
        JSONArray tools = new JSONArray();
        tools.add(noArgTool(TOOL_LIST, "列出全部 Agent Pro 扩展及状态（loaded/unloaded/error）。"));
        tools.add(stringTool(TOOL_READ, "读取一个扩展的入口源码全文。",
            new String[]{"name"}, new String[]{"扩展名"}));
        tools.add(stringTool(TOOL_WRITE,
            "写入（创建或覆盖）一个扩展：实时编写 JS/Lua 代码，写入后即可用 pro_reload_extension 热加载。"
                + "写入前自动备份旧版；加载失败可用备份回滚。",
            new String[]{"name", "language", "code"},
            new String[]{"扩展名（目录名，字母数字-_）", "js 或 lua", "入口源码全文（main.js/main.lua 内容）"}));
        tools.add(stringTool(TOOL_RELOAD,
            "热加载/热重载一个扩展：立即生效，无需重启。失败时自动回滚到上一版本。",
            new String[]{"name"}, new String[]{"扩展名"}));
        tools.add(stringTool(TOOL_UNLOAD,
            "热卸载一个扩展：注销其注册的全部命令与事件回调，不影响其他扩展。",
            new String[]{"name"}, new String[]{"扩展名"}));
        tools.add(stringTool(TOOL_DELETE,
            "删除一个扩展（先热卸载，再删除目录）。不可恢复。",
            new String[]{"name"}, new String[]{"扩展名"}));
        tools.add(noArgTool(TOOL_STATUS, "查看 Agent Pro 运行状态：已加载数、扩展目录、API 能力摘要。"));
        return tools;
    }

    private static JSONObject noArgTool(String name, String desc) {
        return buildTool(name, desc, new String[0], new String[0]);
    }

    private static JSONObject stringTool(String name, String desc, String[] propNames, String[] descs) {
        return buildTool(name, desc, propNames, descs);
    }

    private static JSONObject buildTool(String name, String desc, String[] propNames, String[] descs) {
        JSONObject props = new JSONObject();
        for (int i = 0; i < propNames.length; i++) {
            JSONObject prop = new JSONObject();
            prop.put("type", "string");
            prop.put("description", descs[i]);
            props.put(propNames[i], prop);
        }
        JSONObject parameters = new JSONObject();
        parameters.put("type", "object");
        parameters.put("properties", props);
        if (propNames.length > 0) {
            parameters.put("required", new JSONArray(Arrays.asList(propNames)));
        }
        JSONObject function = new JSONObject();
        function.put("name", name);
        function.put("description", desc);
        function.put("parameters", parameters);
        JSONObject out = new JSONObject();
        out.put("type", "function");
        out.put("function", function);
        return out;
    }

    /** 执行一个 Agent Pro 工具。 */
    public static String execute(String name, JSONObject args, ExtensionBridge bridge) {
        if (bridge == null) return "Agent Pro 未在此平台启用（无扩展桥）。";
        String safeName = sanitizeName(args == null ? null : args.getString("name"));
        switch (name) {
            case TOOL_LIST: {
                Map<String, String> extensions = bridge.listExtensions();
                if (extensions.isEmpty()) return "当前没有扩展。可用 pro_write_extension 创建。";
                StringBuilder sb = new StringBuilder("扩展列表（").append(extensions.size()).append(" 个）：\n");
                for (Map.Entry<String, String> entry : extensions.entrySet()) {
                    sb.append("- ").append(entry.getKey()).append("：").append(entry.getValue()).append('\n');
                }
                return sb.toString().trim();
            }
            case TOOL_READ: {
                if (safeName == null) return "缺少 name";
                String code = bridge.readExtension(safeName);
                return code != null ? code : "扩展不存在：" + safeName;
            }
            case TOOL_WRITE: {
                if (safeName == null) return "缺少或非法的 name（只允许字母数字-_，最长 " + MAX_NAME_CHARS + " 字符）";
                String language = args.getString("language");
                String code = args.getString("code");
                if (language == null || (!language.equalsIgnoreCase("js") && !language.equalsIgnoreCase("lua"))) {
                    return "language 必须是 js 或 lua";
                }
                if (code == null || code.trim().isEmpty()) return "code 不能为空";
                if (code.length() > MAX_CODE_CHARS) {
                    return "code 超长（" + code.length() + " > " + MAX_CODE_CHARS + " 字符）";
                }
                return bridge.writeExtension(safeName, language.toLowerCase(), code);
            }
            case TOOL_RELOAD: {
                if (safeName == null) return "缺少 name";
                return bridge.reloadExtension(safeName);
            }
            case TOOL_UNLOAD: {
                if (safeName == null) return "缺少 name";
                return bridge.unloadExtension(safeName);
            }
            case TOOL_DELETE: {
                if (safeName == null) return "缺少 name";
                return bridge.deleteExtension(safeName);
            }
            case TOOL_STATUS: {
                StringBuilder sb = new StringBuilder("Agent Pro 状态：\n");
                for (String line : bridge.statusLines()) sb.append("- ").append(line).append('\n');
                sb.append("- API 能力：").append(bridge.apiSummary());
                return sb.toString();
            }
            default:
                return "未知 Agent Pro 工具：" + name;
        }
    }

    /** Agent Pro 系统提示词附加段（注入 Agent 系统提示）。 */
    public static String promptLine() {
        return "\n【Agent Pro 模式已启用】你可以实时编写扩展（JS/Lua）并热加载到本插件："
            + "\n1. 用 pro_list_extensions 查看现有扩展；pro_read_extension 读源码。"
            + "\n2. 用 pro_write_extension 写入代码（写入前自动备份旧版）。"
            + "\n3. 用 pro_reload_extension 热加载——立即生效，无需重启；失败会自动回滚上一版。"
            + "\n4. pro_unload_extension 热卸载；pro_delete_extension 删除。"
            + "\n扩展可以使用脚本 API 注册命令/事件/定时任务（见 pro_status 的 API 能力摘要）。"
            + "\n编写原则：入口函数 fail-fast，出错抛异常即可（引擎会捕获并回滚），不要吞错误；"
            + "避免无限循环与阻塞调用；注册的资源在卸载时会自动清理。";
    }

    static String sanitizeName(String name) {
        if (name == null) return null;
        String trimmed = name.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_NAME_CHARS) return null;
        // 只允许字母数字-_；包含其他字符一律拒绝（不做静默清洗，避免 AI 以为写入了别的名字）
        if (!trimmed.matches("[A-Za-z0-9_\\-]+")) return null;
        return trimmed;
    }

    /** 便于平台侧组装状态行。 */
    public static Map<String, String> statusMap(int loaded, int total, String folderPath) {
        Map<String, String> out = new LinkedHashMap<>();
        out.put("loaded", String.valueOf(loaded));
        out.put("total", String.valueOf(total));
        out.put("folder", folderPath);
        return out;
    }
}
