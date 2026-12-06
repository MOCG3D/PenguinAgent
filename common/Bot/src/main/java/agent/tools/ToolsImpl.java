package agent.tools;

import io.github.kloping.qqbot.entities.qqpd.data.Emoji;
import io.github.kloping.qqbot.utils.BaseUtils;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 工具集实现（Java 手写版）。本文件承载实现体，各公共入口类
 * （McColours/MessageAttachmentParser/CollectionUtils/FaceEmojiParser/
 *  MiniMessageSupport/QqBotConsoleOutputFilter/Utilities）委托到这里。
 */
final class ToolsImpl {
    private static final Pattern MC_LEGACY = Pattern.compile("[§&][0-9a-fk-orA-FK-OR]");
    private static final Pattern MC_HEX = Pattern.compile("[§&]x(?:[§&][0-9a-fA-F]){6}");
    private static final Pattern ATTACHMENT = Pattern.compile("\\[(voice|pic|video|file):([^]]*)]");
    private static final Pattern ANSI_ESCAPE = Pattern.compile("\\u001B\\[[;\\d]*[ -/]*[@-~]");
    private static final Pattern INT = Pattern.compile("-?\\d+");

    private ToolsImpl() { }

    static String stripMcColours(String text) {
        if (text.indexOf('§') < 0 && text.indexOf('&') < 0) return text;
        return MC_LEGACY.matcher(MC_HEX.matcher(text).replaceAll("")).replaceAll("");
    }

    static String parseAttachments(String content) {
        java.util.regex.Matcher m = ATTACHMENT.matcher(content);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String payload = m.group(2);
            String replacement;
            switch (m.group(1)) {
                case "voice": {
                    int bar = payload.indexOf('|');
                    String text = bar >= 0 ? payload.substring(bar + 1).trim() : "";
                    replacement = text.isEmpty() ? "[语音]" : "[语音:" + text + "]";
                    break;
                }
                case "pic": replacement = "[图片]"; break;
                case "video": replacement = "[视频]"; break;
                case "file": replacement = "[文件:" + payload + "]"; break;
                default: replacement = m.group(0);
            }
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }

    static List<List<String>> chunkSet(java.util.Set<String> set, int size) {
        List<String> all = new ArrayList<>(set);
        List<List<String>> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i += size) {
            out.add(all.subList(i, Math.min(i + size, all.size())));
        }
        return out;
    }

    static List<String> searchInSet(java.util.Set<String> set, String keyword) {
        List<String> out = new ArrayList<>();
        for (String s : set) if (s.contains(keyword)) out.add(s);
        return out;
    }

    static String parseFaceEmoji(String content) {
        java.util.regex.Matcher m = BaseUtils.EMOJI_V2.matcher(content);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            String replacement;
            java.util.Map<String, Object> attributes = null;
            try {
                attributes = BaseUtils.parseAngleBracketsEmoji(m.group());
            } catch (Throwable ignored) { }
            if (attributes == null) {
                replacement = m.group();
            } else {
                Integer faceType = toInt(attributes.get("faceType"));
                if (faceType == null) {
                    replacement = m.group();
                } else if (faceType == 1) {
                    Integer faceId = toInt(attributes.get("faceId"));
                    if (faceId == null) {
                        replacement = m.group();
                    } else {
                        Emoji hit = null;
                        for (Emoji e : Emoji.VALUES) {
                            if (e.getType() == faceType && e.getId() == faceId) { hit = e; break; }
                        }
                        replacement = hit != null ? "[表情:" + hit.getText() + "]" : "[表情]";
                    }
                } else if (faceType == 2) {
                    replacement = "[EMOJI]";
                } else if (faceType == 6) {
                    replacement = "[动画表情]";
                } else {
                    replacement = "[表情]";
                }
            }
            m.appendReplacement(out, java.util.regex.Matcher.quoteReplacement(replacement));
        }
        m.appendTail(out);
        return out.toString();
    }

    private static Integer toInt(Object o) {
        if (o == null) return null;
        try {
            return Integer.parseInt(String.valueOf(o));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String getPackID() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    static String stripAnsiEscape(String text) {
        return ANSI_ESCAPE.matcher(text).replaceAll("");
    }

    static String filterTextByRegex(String text, List<String> patterns, boolean removeAnsiEscape) {
        String source = removeAnsiEscape ? stripAnsiEscape(text) : text;
        if (patterns.isEmpty()) return source;
        String result = source;
        for (String pattern : patterns) {
            if (pattern.trim().isEmpty()) continue;
            result = Pattern.compile(pattern).matcher(result).replaceAll("");
        }
        return result;
    }

    static boolean containsRegexMatch(String text, List<String> patterns, boolean removeAnsiEscape) {
        String source = removeAnsiEscape ? stripAnsiEscape(text) : text;
        for (String p : patterns) {
            if (p.trim().isEmpty()) continue;
            if (Pattern.compile(p).matcher(source).find()) return true;
        }
        return false;
    }

    static final char LEGACY_GUARD = '\uE000';
    static final net.kyori.adventure.text.minimessage.MiniMessage MINI_MESSAGE =
        net.kyori.adventure.text.minimessage.MiniMessage.builder().strict(false).build();
    static final net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer LEGACY_SERIALIZER =
        net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.builder()
            .hexColors()
            .useUnusualXRepeatedCharacterHexFormat()
            .build();
}
