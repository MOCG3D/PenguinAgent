package agent.text;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Minecraft 文本 → 彩色分段（Java 手写版，与原 Kotlin 版语义一致）。
 * 使用真正的 Adventure MiniMessage；保留嵌套、渐变、HEX、斜体、下划线及换行。
 */
public final class McTextParser {
    private static final Color DEFAULT = new Color(35, 47, 65);
    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final String[] COLOURS = {
        "000000", "0000aa", "00aa00", "00aaaa", "aa0000", "aa00aa", "ffaa00", "aaaaaa",
        "555555", "5555ff", "55ff55", "55ffff", "ff5555", "ff55ff", "ffff55", "ffffff"
    };
    private static final Pattern HEX6 = Pattern.compile("[0-9a-fA-F]{6}");
    private static final String HEX_CHARS = "0123456789abcdef";

    private McTextParser() { }

    /** Legacy（§/&，含 &#RRGGBB 与 §x 转义）-> MiniMessage，不吞普通 & 或未知转义。 */
    public static String normalise(String input) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        int n = input.length();
        while (i < n) {
            char ch = input.charAt(i);
            if ((ch == '§' || ch == '&') && i + 1 < n) {
                char c = Character.toLowerCase(input.charAt(i + 1));
                String hex = null;
                int consumed = 0;
                if (c == '#' && i + 8 <= n) {
                    hex = input.substring(i + 2, i + 8);
                    consumed = 8;
                }
                if (c == 'x' && i + 14 <= n) {
                    String seq = input.substring(i + 2, i + 14);
                    boolean all = true;
                    for (int k = 0; k < 6; k++) {
                        char sep = seq.charAt(k * 2);
                        if (sep != '§' && sep != '&') { all = false; break; }
                    }
                    if (all) {
                        StringBuilder h = new StringBuilder();
                        for (int k = 0; k < 6; k++) h.append(seq.charAt(k * 2 + 1));
                        hex = h.toString();
                        consumed = 14;
                    }
                }
                if (hex != null && HEX6.matcher(hex).matches()) {
                    out.append("<reset><color:#").append(hex).append('>');
                    i += consumed;
                    continue;
                }
                int idx = HEX_CHARS.indexOf(c);
                String tag;
                if (idx >= 0) {
                    tag = "<reset><color:#" + COLOURS[idx] + ">";
                } else {
                    switch (c) {
                        case 'l': tag = "<bold>"; break;
                        case 'm': tag = "<strikethrough>"; break;
                        case 'n': tag = "<underlined>"; break;
                        case 'o': tag = "<italic>"; break;
                        case 'k': tag = ""; break;
                        case 'r': tag = "<reset>"; break;
                        default: tag = null;
                    }
                }
                if (tag != null) {
                    out.append(tag);
                    i += 2;
                    continue;
                }
            }
            out.append(ch);
            i++;
        }
        return out.toString();
    }

    public static List<TextSegment> flatten(Component component) {
        return flatten(component, DEFAULT);
    }

    public static List<TextSegment> flatten(Component component, Color defaultColor) {
        List<TextSegment> out = new ArrayList<>();
        walk(component, Style.empty(), defaultColor, out);
        return out;
    }

    private static void walk(Component c, Style inherited, Color defaultColor, List<TextSegment> out) {
        Style st = c.style().merge(inherited, Style.Merge.Strategy.IF_ABSENT_ON_TARGET);
        String text = (c instanceof TextComponent) ? ((TextComponent) c).content() : "";
        if (!text.isEmpty()) {
            Color color = st.color() != null ? new Color(st.color().value()) : defaultColor;
            out.add(new TextSegment(text, color,
                st.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE,
                st.decoration(TextDecoration.ITALIC) == TextDecoration.State.TRUE,
                st.decoration(TextDecoration.UNDERLINED) == TextDecoration.State.TRUE,
                st.decoration(TextDecoration.STRIKETHROUGH) == TextDecoration.State.TRUE));
        }
        for (Component child : c.children()) walk(child, st, defaultColor, out);
    }

    public static List<TextSegment> parse(String input) {
        return parse(input, DEFAULT);
    }

    public static List<TextSegment> parse(String input, Color defaultColor) {
        Component component;
        try {
            component = MINI.deserialize(normalise(input));
        } catch (Throwable t) {
            component = Component.text(input);
        }
        return flatten(component, defaultColor);
    }

    public static String plainText(String input) {
        StringBuilder sb = new StringBuilder();
        for (TextSegment s : parse(input)) sb.append(s.getText());
        return sb.toString();
    }
}
