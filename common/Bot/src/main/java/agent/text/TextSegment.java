package agent.text;

import java.awt.Color;

/** 单段带样式的文本（原 Kotlin data class 的 Java 手写版，字段语义不变）。 */
public final class TextSegment {
    public final String text;
    public final Color color;
    public final boolean bold;
    public final boolean italic;
    public final boolean underline;
    public final boolean strike;

    public TextSegment(String text, Color color) {
        this(text, color, false, false, false, false);
    }

    public TextSegment(String text, Color color, boolean bold, boolean italic, boolean underline, boolean strike) {
        this.text = text;
        this.color = color;
        this.bold = bold;
        this.italic = italic;
        this.underline = underline;
        this.strike = strike;
    }

    public String getText() { return text; }
    public Color getColor() { return color; }
    public boolean isBold() { return bold; }
    public boolean isItalic() { return italic; }
    public boolean isUnderline() { return underline; }
    public boolean isStrike() { return strike; }

    /** 等价 Kotlin copy(text=...)：返回替换文本的新段。 */
    public TextSegment withText(String newText) {
        return new TextSegment(newText, color, bold, italic, underline, strike);
    }

    @Override
    public String toString() {
        return "TextSegment(" + text + ", " + color + (bold ? ", bold" : "") + ")";
    }
}
