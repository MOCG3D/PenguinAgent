package agent.tools;

/** MiniMessage 与传统颜色码的转换（公共入口）。 */
public final class MiniMessageSupport {
    private MiniMessageSupport() { }
    public static String toLegacy(String text) {
        if (text.isEmpty() || !text.contains("<")) return text;
        boolean hasLegacyCodes = text.indexOf('§') >= 0;
        String prepared = hasLegacyCodes ? text.replace('§', ToolsImpl.LEGACY_GUARD) : text;
        String converted;
        try {
            converted = ToolsImpl.LEGACY_SERIALIZER.serialize(ToolsImpl.MINI_MESSAGE.deserialize(prepared));
        } catch (Throwable t) {
            return text;
        }
        return hasLegacyCodes ? converted.replace(ToolsImpl.LEGACY_GUARD, '§') : converted;
    }
    public static String escape(String text) {
        return text.contains("<") ? ToolsImpl.MINI_MESSAGE.escapeTags(text) : text;
    }
}
