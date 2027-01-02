package agent.addon;

import agent.HuHoBot;
import agent.chatlog.ChatLogStore;
import agent.provider.BotShared;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Addon 生态稳定接口（宿主门面）。
 *
 * <p>设计原则：纯新增、零签名变更 —— 旧版脚本/扩展（BirdScriptApi、main.js 等）
 * 完全不受影响；新扩展通过本类获得稳定的宿主能力，不必依赖内部实现细节。</p>
 *
 * <p>能力版本用 {@link #version()} 暴露（语义化），未来只增不改；
 * 扩展应先检查能力再使用（{@link #has(String)}）。</p>
 */
public final class AddonApi {

    /** 接口语义版本：只增不改。 */
    public static final String VERSION = "1.0.0";

    /** 能力清单（新增能力时追加入内）。 */
    private static final List<String> CAPABILITIES = Collections.unmodifiableList(java.util.Arrays.asList(
        "chat.read",      // 读取最近公共聊天
        "chat.listen",    // 订阅新公共聊天
        "group.send",     // 发送 QQ 群消息
        "server.info",    // 平台/版本/在线玩家
        "log"             // 宿主日志
    ));

    private AddonApi() { }

    public static String version() { return VERSION; }

    public static boolean has(String capability) {
        return capability != null && CAPABILITIES.contains(capability.trim());
    }

    public static List<String> capabilities() { return CAPABILITIES; }

    // ==================== 聊天记录 ====================

    /** 最近公共聊天（旧→新，最多 limit 条）。宿主未就绪时返回空列表，绝不抛异常。 */
    public static List<ChatLogStore.Entry> recentChat(int limit) {
        try {
            return ChatLogStore.snapshot(Math.min(Math.max(limit, 0), 2000));
        } catch (Throwable ignored) {
            return new ArrayList<>();
        }
    }

    /** 订阅新的公共聊天。回调中禁止阻塞（来自聊天记录线程）。 */
    public static void onChat(ChatLogStore.Listener listener) {
        ChatLogStore.addListener(listener);
    }

    public static void offChat(ChatLogStore.Listener listener) {
        ChatLogStore.removeListener(listener);
    }

    // ==================== QQ 群消息 ====================

    /** 向 QQ 群发纯文本（受白名单/频控约束）。未就绪返回 false。 */
    public static boolean sendGroupMessage(String groupOpenId, String text) {
        try {
            if (groupOpenId == null || groupOpenId.trim().isEmpty()) return false;
            if (text == null || text.isEmpty()) return false;
            agent.QClient.sendTextToGroup(groupOpenId.trim(), text);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ==================== 服务端信息 ====================

    public static String platformName() {
        HuHoBot plugin = safePlugin();
        try { return plugin != null ? plugin.getPlatform() : ""; }
        catch (Throwable ignored) { return ""; }
    }

    public static String serverVersion() {
        HuHoBot plugin = safePlugin();
        try { return plugin != null ? plugin.getServerVersion() : ""; }
        catch (Throwable ignored) { return ""; }
    }

    public static List<String> onlinePlayers() {
        HuHoBot plugin = safePlugin();
        try {
            return plugin != null ? new ArrayList<>(plugin.getOnlineList()) : new ArrayList<>();
        } catch (Throwable ignored) {
            return new ArrayList<>();
        }
    }

    // ==================== 日志 ====================

    public static void log(String message) {
        HuHoBot plugin = safePlugin();
        try {
            if (plugin != null && message != null) plugin.log_info("[Addon] " + message);
        } catch (Throwable ignored) {
        }
    }

    private static HuHoBot safePlugin() {
        try { return BotShared.getPluginOrNull(); }
        catch (Throwable ignored) { return null; }
    }
}
