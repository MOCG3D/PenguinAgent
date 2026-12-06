package agent.tools;

/** 公共入口（KT object → Java static，调用方零改动）。 */
public final class McColours {
    private McColours() { }
    public static String strip(String text) { return ToolsImpl.stripMcColours(text); }
}
