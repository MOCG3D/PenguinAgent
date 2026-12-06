package agent.tools;

/** 公共入口。 */
public final class MessageAttachmentParser {
    private MessageAttachmentParser() { }
    public static String parse(String content) { return ToolsImpl.parseAttachments(content); }
}
