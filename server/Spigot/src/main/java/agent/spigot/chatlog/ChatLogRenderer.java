package agent.spigot.chatlog;

import agent.chatlog.ChatLogStore;
import agent.spigot.manager.FontManager;
import agent.text.McTextParser;
import agent.text.TextSegment;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;

/** Chat cards deliberately reuse the online-list palette, fonts and rounded geometry. */
public final class ChatLogRenderer {
    public static final int WIDTH = 1200;
    private static final int M = 28;
    private static final int GAP = 8;
    private static final Color INK = new Color(33, 48, 68);
    private static final Color MUTED = new Color(96, 113, 134);
    private static final Color ACCENT = new Color(38, 150, 168);

    private ChatLogRenderer() { }

    public static byte[] render(String serverName, List<ChatLogStore.Entry> entries, int page,
                                int totalPages, int totalEntries, String playerFilter, int maxLength) {
        String title = playerFilter == null || playerFilter.trim().isEmpty()
            ? "服务器聊天记录" : playerFilter + " 的聊天记录";
        return renderWithTitle(serverName, entries, page, totalPages, totalEntries, title, maxLength);
    }

    /** 自定义标题渲染（「/聊天记录排除」「/聊天记录高级」复用同一视觉语言）。 */
    public static byte[] renderWithTitle(String serverName, List<ChatLogStore.Entry> entries, int page,
                                int totalPages, int totalEntries, String title, int maxLength) {
        String family = FontManager.chooseFont("");
        int header = 112;
        int perMessageWidth = WIDTH - M * 2 - 40;
        int[] lineCounts = new int[entries.size()];
        int listH = 0;
        for (int i = 0; i < entries.size(); i++) {
            lineCounts[i] = messageLines(entries.get(i).getMessage(), perMessageWidth);
            listH += cardHeight(lineCounts[i]) + GAP;
        }
        listH = Math.max(listH, cardHeight(1));
        int footer = 74;
        int height = header + listH + footer;
        BufferedImage image = new BufferedImage(WIDTH, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setPaint(new GradientPaint(0f, 0f, new Color(243, 249, 253),
                (float) WIDTH, (float) height, new Color(235, 240, 252)));
            g.fillRect(0, 0, WIDTH, height);
            g.setPaint(new GradientPaint(0f, 0f, new Color(232, 247, 250, 120),
                (float) WIDTH, 0f, new Color(242, 236, 250, 120)));
            g.fillRect(0, 0, WIDTH, header);

            drawRich(g, serverName, M, 44, WIDTH - M * 2, 22, family, 1, false);
            g.setFont(font(family, Font.BOLD, 26));
            g.setColor(ACCENT);
            g.drawString(title, M, 84);
            g.setFont(font(family, Font.PLAIN, 15));
            g.setColor(MUTED);
            String range = totalEntries == 0
                ? "暂无记录" : "第 " + page + " / " + totalPages + " 页 · 共 " + totalEntries + " 条";
            g.drawString(range, WIDTH - M - g.getFontMetrics().stringWidth(range), 84);

            int y = header;
            if (entries.isEmpty()) {
                card(g, M, y, WIDTH - M * 2, cardHeight(1) + 16);
                g.setFont(font(family, Font.PLAIN, 20));
                g.setColor(MUTED);
                g.drawString("最近没有可显示的公共聊天。", M + 22, y + 40);
            }
            SimpleDateFormat stamp = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);
            for (int index = 0; index < entries.size(); index++) {
                ChatLogStore.Entry entry = entries.get(index);
                int lines = lineCounts[index];
                int cardHeight = cardHeight(lines);
                card(g, M, y, WIDTH - M * 2, cardHeight);
                String display = entry.getDisplay() == null || entry.getDisplay().isEmpty()
                    ? entry.getName() : entry.getDisplay();
                drawRich(g, display, M + 20, y + 26, 520, 17, family, 1, true);
                g.setFont(font(family, Font.PLAIN, 13));
                g.setColor(MUTED);
                String time = stamp.format(new Date(entry.getAt()));
                g.drawString(time, WIDTH - M - 20 - g.getFontMetrics().stringWidth(time), y + 24);
                String text = entry.getMessage().length() > maxLength
                    ? entry.getMessage().substring(0, maxLength) + "…" : entry.getMessage();
                // 长消息在卡片内换行显示，避免一条占满或过早省略。
                drawRich(g, text, M + 20, y + 50, perMessageWidth, 18, family, lines, false);
                y += cardHeight + GAP;
            }

            g.setFont(font(family, Font.PLAIN, 14));
            g.setColor(MUTED);
            String footerText = "POWERED BY HU HOBOT · 仅显示当前内存中的最近公共聊天";
            g.drawString(footerText, (WIDTH - g.getFontMetrics().stringWidth(footerText)) / 2, height - 28);
        } finally {
            g.dispose();
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (Exception e) {
            return new byte[0];
        }
    }

    private static void drawRich(Graphics2D g, String raw, int x, int base, int w, int size,
                                 String family, int maxLines, boolean boldFirst) {
        List<TextSegment> segments = McTextParser.parse(
            raw.length() > 1024 ? raw.substring(0, 1024) : raw, INK);
        int px = x;
        int line = 0;
        boolean clipped = false;
        outer:
        for (TextSegment segment : segments) {
            int index = 0;
            String text = segment.getText();
            while (index < text.length()) {
                if (line >= maxLines) { clipped = true; break outer; }
                g.setFont(font(family, segment.isBold() || boldFirst ? Font.BOLD : Font.PLAIN, size));
                java.awt.FontMetrics metrics = g.getFontMetrics();
                int end = index;
                int width = 0;
                while (end < text.length()) {
                    int advance = metrics.charWidth(text.charAt(end));
                    if (px + width + advance > x + w) break;
                    width += advance;
                    end++;
                }
                if (end == index) {
                    if (line + 1 >= maxLines) { clipped = true; break outer; }
                    line++;
                    px = x;
                    continue;
                }
                g.setColor(segment.getColor());
                g.drawString(text.substring(index, end), px, base + line * (size + 6));
                px += width;
                index = end;
                if (index < text.length()) { line++; px = x; }
            }
        }
        if (clipped) {
            g.setColor(MUTED);
            g.setFont(font(family, Font.PLAIN, size));
            g.drawString("…", Math.min(px, x + w - 10), base + line * (size + 6));
        }
    }

    /** Conservative estimate: CJK glyphs are about one font-size wide. */
    private static int messageLines(String text, int width) {
        if (text.isEmpty()) return 1;
        int perLine = Math.max(width / 18, 12);
        return Math.min(Math.max((text.length() + perLine - 1) / perLine, 1), 4);
    }

    private static int cardHeight(int lines) { return 38 + lines * 22; }

    private static void card(Graphics2D g, int x, int y, int w, int h) {
        RoundRectangle2D.Float shape = new RoundRectangle2D.Float(x, y, w, h, 16f, 16f);
        g.setPaint(new GradientPaint((float) x, (float) y, new Color(255, 255, 255, 190),
            (float) x, (float) (y + h), new Color(228, 241, 252, 200)));
        g.fill(shape);
        g.setColor(new Color(255, 255, 255, 110));
        g.setStroke(new BasicStroke(1f));
        g.draw(shape);
    }

    private static Font font(String family, int style, int size) {
        return FontManager.font(family, style, size);
    }
}
