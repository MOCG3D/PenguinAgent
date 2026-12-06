package agent.provider;

/** 插件实例共享入口（KT object → Java static，语义 1:1）。 */
public final class BotShared {
    private static volatile agent.HuHoBot plugin;

    private BotShared() { }

    public static void setInstance(agent.HuHoBot instance) {
        plugin = instance;
    }

    public static boolean isInitialized() {
        return plugin != null;
    }

    public static agent.HuHoBot getPluginOrNull() {
        return isInitialized() ? plugin : null;
    }

    public static agent.HuHoBot getPlugin() {
        return plugin;
    }
}
