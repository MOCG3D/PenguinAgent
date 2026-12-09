package agent.spigot.inventory;

import agent.render.ActivityStore;
import agent.render.CalendarGrid;
import agent.render.PlayerSkin;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import javax.imageio.ImageIO;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * 「我的绑定」个人卡片：皮肤头像 + 名称/称号/后缀 + 经验 + 累计击杀/死亡
 * + 本月在线日历（按当月天数自动排版，闰年自适应）+ 累计/本月/连续在线天数。
 * 亮色风格与查在线一致；所有绘制均防御式，任何一项失败不影响整卡输出。
 */
public final class BindingCardRenderer {
    private static final int W = 760;
    private static final int MAX_RICH = 4;
    private static final int CARD_H = 258;
    private static final int CELL = 26;
    private static final int GAP = 3;

    private static final Color INK = new Color(35, 47, 65);
    private static final Color SUB_INK = new Color(88, 105, 126);
    private static final Color SIGNED_FILL = new Color(46, 160, 67);
    private static final Color MISSED_FILL = new Color(255, 214, 214);
    private static final Color MISSED_INK = new Color(163, 61, 61);
    private static final Color TODAY_FILL = new Color(255, 212, 120);
    private static final Color TODAY_INK = new Color(140, 86, 8);
    private static final Color FUTURE_FILL = new Color(236, 241, 248);
    private static final Color FUTURE_INK = new Color(160, 172, 188);

    private BindingCardRenderer() { }

    public static byte[] render(agent.spigot.HuHoBotSpigot plugin, List<String> playerNames, String title) {
        if (playerNames.isEmpty()) return null;
        ActivityStore store = plugin.getActivityStore();
        List<String> shown = playerNames.size() > MAX_RICH ? playerNames.subList(0, MAX_RICH) : playerNames;
        int height = 128 + shown.size() * (CARD_H + 14) + 46 + (playerNames.size() > MAX_RICH ? 26 : 0);
        BufferedImage image = new BufferedImage(W, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setPaint(new GradientPaint(0f, 0f, new Color(214, 238, 248),
                (float) W, (float) height, new Color(233, 228, 246)));
            g.fillRect(0, 0, W, height);
            g.setColor(INK);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 30));
            g.drawString(title, 36, 58);
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 15));
            g.setColor(SUB_INK);
            String note = playerNames.size() > MAX_RICH
                ? "共 " + playerNames.size() + " 个绑定角色（图表显示前 " + MAX_RICH + " 个）· 每天进入服务器记一次签到"
                : "共 " + playerNames.size() + " 个绑定角色 · 每天进入服务器记一次签到";
            g.drawString(note, 38, 86);
            int y = 112;
            for (String name : shown) {
                drawPlayerCard(g, name, store, y);
                y += CARD_H + 14;
            }
            if (playerNames.size() > MAX_RICH) {
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
                g.setColor(SUB_INK);
                StringBuilder rest = new StringBuilder("其余绑定角色：");
                for (int i = MAX_RICH; i < playerNames.size(); i++) {
                    if (i > MAX_RICH) rest.append("、");
                    rest.append(playerNames.get(i));
                }
                g.drawString(rest.toString(), 38, y + 8);
                y += 26;
            }
            drawLegend(g, y + 4);
            g.setColor(SUB_INK);
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
            g.drawString("Powered by HuHoBot", 36, height - 16);
        } finally {
            g.dispose();
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static void drawLegend(Graphics2D g, int y) {
        float x = 36f;
        Object[][] entries = {
            {SIGNED_FILL, Color.WHITE, "已签到"},
            {MISSED_FILL, MISSED_INK, "未签到"},
            {TODAY_FILL, TODAY_INK, "今天（尚未签到）"},
            {FUTURE_FILL, FUTURE_INK, "未到日期"}
        };
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        for (Object[] entry : entries) {
            g.setColor((Color) entry[0]);
            g.fill(new RoundRectangle2D.Float(x, y, 16f, 16f, 4f, 4f));
            g.setColor(SUB_INK);
            String label = (String) entry[2];
            g.drawString(label, x + 21f, y + 13f);
            x += 21f + g.getFontMetrics().stringWidth(label) + 18f;
        }
    }

    private static void drawPlayerCard(Graphics2D g, String name, ActivityStore store, int y) {
        // 卡片底
        RoundRectangle2D.Float card = new RoundRectangle2D.Float(
            28f, y, (W - 56), CARD_H, 16f, 16f);
        g.setPaint(new GradientPaint(28f, y, new Color(255, 255, 255, 200),
            28f, y + CARD_H, new Color(226, 240, 252, 170)));
        g.fill(card);
        g.setColor(new Color(179, 199, 225));
        g.setStroke(new BasicStroke(1f));
        g.draw(card);

        String uuid = null;
        try { uuid = Bukkit.getOfflinePlayer(name).getUniqueId().toString(); } catch (Throwable ignored) { }
        ActivityStore.Snapshot snapshot = uuid != null && store != null ? store.snapshot(uuid) : null;
        Player online = null;
        try { online = Bukkit.getPlayerExact(name); } catch (Throwable ignored) { }

        // 皮肤头像（真实皮肤优先，失败用纯色圆底）
        BufferedImage head = null;
        try { head = roundHead(SkinFetcher.fetchSkin(name), 56); } catch (Throwable ignored) { }
        if (head != null) {
            g.drawImage(head, 48, y + 20, null);
        } else {
            g.setColor(new Color(125, 95, 180));
            g.fill(new Ellipse2D.Float(48f, y + 20, 56f, 56f));
        }

        int leftX = 118;
        // 名称 + 称号/后缀
        g.setColor(INK);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 24));
        g.drawString(name, leftX, y + 44);
        int tagX = leftX + g.getFontMetrics().stringWidth(name) + 10;
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
        String playerTitle = snapshot != null && snapshot.getTitle() != null ? snapshot.getTitle() : "";
        String suffix = snapshot != null && snapshot.getSuffix() != null ? snapshot.getSuffix() : "";
        if (!playerTitle.trim().isEmpty()) {
            g.setColor(new Color(24, 98, 184));
            g.drawString(playerTitle.length() > 24 ? playerTitle.substring(0, 24) : playerTitle, tagX, y + 42);
            tagX += g.getFontMetrics().stringWidth(playerTitle.length() > 24
                ? playerTitle.substring(0, 24) : playerTitle) + 8;
        }
        if (!suffix.trim().isEmpty()) {
            g.setColor(new Color(122, 88, 32));
            g.drawString(suffix.length() > 24 ? suffix.substring(0, 24) : suffix, tagX, y + 42);
        }

        // 在线状态
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 15));
        if (online != null) {
            g.setColor(new Color(13, 123, 77));
            int ping = 0;
            try { ping = (int) online.getClass().getMethod("getPing").invoke(online); } catch (Throwable ignored) { }
            String world = online.getWorld() != null ? online.getWorld().getName() : "";
            g.drawString("在线 · " + ping + "ms · " + world, leftX, y + 68);
        } else {
            g.setColor(SUB_INK);
            g.drawString("离线", leftX, y + 68);
        }

        // 经验条
        int expLevel = online != null ? online.getLevel()
            : snapshot != null ? snapshot.getExpLevel() : 0;
        double expProgress = online != null ? (double) online.getExp()
            : snapshot != null ? snapshot.getExpProgress() : 0.0;
        g.setColor(SUB_INK);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        g.drawString("经验 Lv." + expLevel, leftX, y + 92);
        int barX = leftX + 78;
        int barW = 180;
        g.setColor(new Color(226, 232, 240));
        g.fill(new RoundRectangle2D.Float(barX, y + 81, barW, 10f, 5f, 5f));
        g.setColor(new Color(63, 118, 227));
        double ratio = Math.min(Math.max(expProgress, 0.0), 1.0);
        if (ratio > 0) {
            g.fill(new RoundRectangle2D.Float(barX, y + 81,
                Math.max((float) (barW * ratio), 4f), 10f, 5f, 5f));
        }

        // 统计
        if (snapshot != null) {
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
            LocalDate installDay = java.time.Instant.ofEpochMilli(snapshot.getInstallAt())
                .atZone(ZoneId.systemDefault()).toLocalDate();
            String[] lines = {
                "自 " + installDay + " 以来累计在线 " + snapshot.getTotalDays()
                    + " 天 · 本月 " + snapshot.getMonthDays() + " 天",
                "连续在线打卡 " + snapshot.getStreakDays() + " 天",
                "累计击杀 " + snapshot.getKills() + " · 累计死亡 " + snapshot.getDeaths()
            };
            int ly = y + 122;
            for (String line : lines) {
                g.setColor(INK);
                g.drawString(line, leftX, ly);
                ly += 24;
            }
        } else {
            g.setColor(SUB_INK);
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 14));
            g.drawString("统计暂不可用（安装本版本后随玩家进出自动累计）", leftX, y + 128);
        }

        // 右侧：本月在线日历
        Set<LocalDate> signed = snapshot != null && snapshot.getSignedDays() != null
            ? snapshot.getSignedDays() : java.util.Collections.emptySet();
        drawCalendar(g, y + 16, 412, YearMonth.now(), signed);
    }

    private static void drawCalendar(Graphics2D g, int top, int left, YearMonth month, Set<LocalDate> signed) {
        LocalDate today = LocalDate.now();
        List<CalendarGrid.Cell> cells = CalendarGrid.build(month, signed, today);
        int rows = cells.size() / 7;
        int gridW = 7 * (CELL + GAP) - GAP;
        int gridH = rows * (CELL + GAP) - GAP;

        // 月份标题
        g.setColor(INK);
        g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 15));
        g.drawString(month.getYear() + "年" + month.getMonthValue() + "月 在线日历", left, top + 14);

        // 星期表头（周一起始）
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 11));
        g.setColor(SUB_INK);
        String[] weekdays = {"一", "二", "三", "四", "五", "六", "日"};
        for (int i = 0; i < weekdays.length; i++) {
            int cx = left + i * (CELL + GAP);
            g.drawString(weekdays[i], cx + CELL / 2 - g.getFontMetrics().stringWidth(weekdays[i]) / 2, top + 32);
        }

        int gridTop = top + 40;
        for (int index = 0; index < cells.size(); index++) {
            CalendarGrid.Cell cell = cells.get(index);
            if (cell.getDay() == null) continue;
            int day = cell.getDay();
            int cx = left + (index % 7) * (CELL + GAP);
            int cy = gridTop + (index / 7) * (CELL + GAP);
            Color fill;
            Color text;
            switch (cell.getState()) {
                case SIGNED: fill = SIGNED_FILL; text = Color.WHITE; break;
                case MISSED: fill = MISSED_FILL; text = MISSED_INK; break;
                case TODAY_PENDING: fill = TODAY_FILL; text = TODAY_INK; break;
                default: fill = FUTURE_FILL; text = FUTURE_INK; break;
            }
            g.setColor(fill);
            g.fill(new RoundRectangle2D.Float(cx, cy, CELL, CELL, 6f, 6f));
            // 已签到的今天加金色描边突出
            if (cell.getState() == CalendarGrid.CellState.SIGNED
                && day == today.getDayOfMonth() && month.equals(YearMonth.from(today))) {
                g.setColor(new Color(255, 179, 0));
                g.setStroke(new BasicStroke(2f));
                g.draw(new RoundRectangle2D.Float(cx + 1f, cy + 1f, CELL - 2, CELL - 2, 6f, 6f));
                g.setStroke(new BasicStroke(1f));
            }
            g.setColor(text);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 12));
            String label = String.valueOf(day);
            g.drawString(label, cx + CELL / 2 - g.getFontMetrics().stringWidth(label) / 2, cy + CELL / 2 + 4);
        }
        // 网格外框（与左侧信息对齐的视觉锚）
        g.setColor(new Color(179, 199, 225));
        g.setStroke(new BasicStroke(1f));
        g.draw(new RoundRectangle2D.Float(left - 10, top - 6, gridW + 20, gridH + 52, 12f, 12f));
    }

    private static BufferedImage roundHead(PlayerSkin skin, int size) {
        if (skin == null || skin.getImage() == null) return null;
        // 皮肤 64x64：头在 (8,8,8,8)，放大到 size 圆形
        BufferedImage face = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = face.createGraphics();
        g2.drawImage(skin.getImage(), 0, 0, 8, 8, 8, 8, 16, 16, null);
        g2.dispose();
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setComposite(AlphaComposite.SrcIn);
            g.setColor(Color.WHITE);
            g.fill(new Ellipse2D.Float(0f, 0f, size, size));
            g.setComposite(AlphaComposite.SrcOver);
            g.drawImage(face, 0, 0, size, size, null);
        } finally {
            g.dispose();
        }
        return out;
    }
}
