package agent.provider;

/** 平台日志接口（原 KT interface 语义 1:1）。 */
public interface LoggerProvider {
    void log_info(String msg);

    void log_warning(String msg);

    void log_error(String msg);

    /** SDK 调试日志；平台没有单独调试级别时可默认归入普通信息日志。 */
    default void log_debug(String msg) {
        boolean debugEnabled = false;
        try {
            agent.provider.ConfigProvider plugin = BotShared.getPluginOrNull();
            debugEnabled = plugin != null && plugin.isDebugEnabled();
        } catch (Throwable ignored) { }
        if (debugEnabled) log_info("[DEBUG] " + LogSafety.clean(msg));
    }
}
