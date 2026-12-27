package agent.render;

import agent.text.McTextParser;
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
import java.io.InputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * 「玩家信息」大卡片渲染器（Java 手写版，原 Kotlin v8 语义 1:1）。
 * 布局：① 左上标题 ② 右上时间 ③ 左大卡（头像+称号名字+模型）④ 右大卡（在线日历）
 * ⑤ 玩家信息（智能排版自适应）⑥ 近期击杀/死亡 ⑦ 近期聊天 ⑧ powered by。
 */
public final class PlayerInfoCardRenderer {
    private static final int W = 760;
    private static final int MARGIN = 18;
    private static final int CARD_GAP = 12;

    private static final Color INK = new Color(35, 47, 65);
    private static final Color MUTED = new Color(96, 112, 140);
    private static final Color TEAL = new Color(27, 139, 152);
    private static final Color GOLD = new Color(220, 151, 62);
    private static final Color KILL_GREEN = new Color(24, 138, 88);
    private static final Color DEATH_RED = new Color(198, 74, 74);
    private static final Color DAY_GREEN = new Color(126, 217, 87);
    private static final Color DAY_YELLOW = new Color(245, 197, 66);
    private static final Color DAY_RED = new Color(232, 106, 106);
    private static final Color DAY_FUTURE = new Color(74, 101, 164);
    private static final Color EXP_ORANGE = new Color(230, 180, 60);
    private static final DateTimeFormatter TIME_FMT =
        DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai"));

    /** 平台侧注入的字体族（Prepared.fontFamily 为空时回退逻辑字体）。 */
    private static volatile String fontFamily = null;

    private static BufferedImage sharedMascot = null;
    private static boolean mascotLoaded = false;

    private PlayerInfoCardRenderer() { }

    /** 平台侧准备的渲染数据（原 Kotlin data class，重载构造等价 @JvmOverloads）。 */
    public static final class Prepared {
        public final String playerName;
        public final String uuid;
        public final boolean online;
        public final BufferedImage headImage;
        public final BufferedImage modelImage;
        public final String worldName;
        public final String fontFamily;
        public final int pingMs;
        public final String permGroup;
        public final String headerTitle;
        public final long firstPlayedMs;

        public Prepared(String playerName, String uuid, boolean online, BufferedImage headImage,
                        BufferedImage modelImage, String worldName, String fontFamily, int pingMs,
                        String permGroup, String headerTitle, long firstPlayedMs) {
            this.playerName = playerName;
            this.uuid = uuid;
            this.online = online;
            this.headImage = headImage;
            this.modelImage = modelImage;
            this.worldName = worldName == null ? "" : worldName;
            this.fontFamily = fontFamily;
            this.pingMs = pingMs;
            this.permGroup = permGroup == null ? "" : permGroup;
            this.headerTitle = headerTitle == null ? "玩家信息" : headerTitle;
            this.firstPlayedMs = firstPlayedMs;
        }

        public Prepared(String playerName, boolean online, BufferedImage headImage, BufferedImage modelImage) {
            this(playerName, null, online, headImage, modelImage, "", null, -1, "", "玩家信息", -1L);
        }

        public Prepared(String playerName, String uuid, boolean online, BufferedImage headImage, BufferedImage modelImage) {
            this(playerName, uuid, online, headImage, modelImage, "", null, -1, "", "玩家信息", -1L);
        }
        public Prepared(String playerName, boolean online, BufferedImage headImage,
                        BufferedImage modelImage, String worldName, String fontFamily) {
            this(playerName, null, online, headImage, modelImage, worldName, fontFamily, -1, "", "玩家信息", -1L);
        }
    }

    private static synchronized BufferedImage mascot() {
        if (!mascotLoaded) {
            mascotLoaded = true;
            try (InputStream in = PlayerInfoCardRenderer.class.getResourceAsStream("/online/HuHo.png")) {
                if (in == null) return null;
                BufferedImage source = ImageIO.read(in);
                if (source == null) return null;
                BufferedImage img = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = img.createGraphics();
                g.drawImage(source, 0, 0, null);
                g.dispose();
                int[] pixels = ((java.awt.image.DataBufferInt) img.getRaster().getDataBuffer()).getData();
                for (int i = 0; i < pixels.length; i++) {
                    if ((pixels[i] >>> 24) < 36) pixels[i] = pixels[i] & 0x00ffffff;
                }
                sharedMascot = img;
            } catch (Throwable ignored) { }
        }
        return sharedMascot;
    }

    public static void setFontFamily(String family) { fontFamily = family; }

    public static Font font(int style, int size) {
        String f = fontFamily;
        return new Font(f != null && !f.trim().isEmpty() ? f : Font.SANS_SERIF, style, size);
    }

    /** 便捷入口：无平台数据（模型/头像自动用默认皮肤生成）。 */
    public static byte[] render(ActivityStore store, String playerName) {
        return render(store, new Prepared(playerName, false, null, null));
    }

    public static byte[] render(ActivityStore store, Prepared data) {
        if (store == null) return null;
        String playerName = data.playerName;
        String uuid = data.uuid != null ? data.uuid
            : runCatchingNull(() -> store.findUuidByName(playerName));
        if (uuid == null) return null;
        ActivityStore.Snapshot snapshot = runCatchingNull(() -> store.snapshot(uuid));
        if (snapshot == null) return null;
        List<ActivityStore.RecentEvent> events = store.recentEvents(uuid, 5);
        agent.chatlog.ChatLogStore.Result chats =
            agent.chatlog.ChatLogStore.page(playerName, 1, 8, 200);
        String topWeapon = snapshot.getTopWeapon();

        // ---------- 皮肤：平台传入优先，否则默认皮肤生成（模型+头像都保证可用） ----------
        BufferedImage model = data.modelImage;
        BufferedImage head = data.headImage;
        if (model == null || head == null) {
            try {
                PlayerSkin skin;
                try {
                    skin = DefaultPlayerSkinProvider.defaultSkin(uuid, "1.21");
                } catch (Throwable t) {
                    skin = DefaultPlayerSkinProvider.defaultSkin();
                }
                if (model == null) {
                    model = new PlayerModelRenderer(210, 340).render(skin);
                }
                if (head == null) {
                    BufferedImage simg = skinImage(skin);
                    if (simg != null) {
                        BufferedImage face = simg.getSubimage(8, 8, 8, 8);
                        BufferedImage hi = new BufferedImage(52, 52, BufferedImage.TYPE_INT_ARGB);
                        Graphics2D hg = hi.createGraphics();
                        hg.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                            RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                        hg.drawImage(face, 0, 0, 52, 52, null);
                        hg.dispose();
                        head = hi;
                    }
                }
            } catch (Throwable ignored) { }
        }
        return renderInner(data, snapshot, events, chats, topWeapon, model, head);
    }

    /** skin → image 提取（反射兼容 SkinFetcher.Skin 与默认皮肤对象）。 */
    private static BufferedImage skinImage(PlayerSkin skin) {
        try {
            java.lang.reflect.Method m = skin.getClass().getMethod("getImage");
            Object r = m.invoke(skin);
            return r instanceof BufferedImage ? (BufferedImage) r : null;
        } catch (Throwable t) {
            try {
                java.lang.reflect.Field f = skin.getClass().getField("image");
                Object r = f.get(skin);
                return r instanceof BufferedImage ? (BufferedImage) r : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static byte[] renderInner(Prepared data, ActivityStore.Snapshot snapshot,
                                      List<ActivityStore.RecentEvent> events,
                                      agent.chatlog.ChatLogStore.Result chats, String topWeapon,
                                      BufferedImage model, BufferedImage head) {
        int eventRows = Math.max(Math.min(events.size(), 5), 1);
        int chatRows = Math.max(Math.min(chats.getEntries().size(), 8), 1);
        int titleH = 34;
        int mainH = 408;
        int infoCardH = 34 + 4 * 22 + 16;
        int eventH = 34 + eventRows * 20 + 16;
        int chatH = 34 + chatRows * 20 + 16;
        int footerH = 24;
        int H = MARGIN + titleH + mainH + CARD_GAP + infoCardH + CARD_GAP + eventH + CARD_GAP + chatH + footerH + MARGIN;

        BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setFont(font(Font.PLAIN, 14));

        // 背景：浅色渐变 + HuHo 娘立绘（右侧半透明）
        g.setPaint(new GradientPaint(0, 0, new Color(236, 244, 252), 0, H, new Color(214, 231, 246)));
        g.fillRect(0, 0, W, H);
        BufferedImage mascot = mascot();
        if (mascot != null) {
            int mh = (int) (H * 0.96f);
            int mw = (int) ((float) mascot.getWidth() / mascot.getHeight() * mh);
            java.awt.Composite old = g.getComposite();
            g.setComposite(java.awt.AlphaComposite.SrcOver.derive(0.18f));
            g.drawImage(mascot, W - mw + 14, H - mh, mw, mh, null);
            g.setComposite(old);
        }

        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Shanghai"));
        int y = MARGIN;

        // ── ① 左上标题 ② 右上时间 ──
        g.setFont(font(Font.BOLD, 18));
        g.setColor(INK);
        int tx = MARGIN + 2;
        g.drawString(data.headerTitle + ":", tx, y + 18);
        tx += g.getFontMetrics().stringWidth(data.headerTitle + ":") + 6;
        tx = drawSegments(g, McTextParser.parse(data.playerName, INK), tx, y + 18);
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(MUTED);
        String nowText = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        g.drawString(nowText, W - MARGIN - g.getFontMetrics().stringWidth(nowText) - 2, y + 18);
        y += titleH;

        // ── ③④ 主区两卡 ──
        int rowTop = y;
        int leftW = (W - MARGIN * 2 - CARD_GAP) / 2;
        int rightW = W - MARGIN * 2 - CARD_GAP - leftW;

        // ③ 左大卡：头像 + 称号/名字/权限组 + 模型
        drawCard(g, MARGIN, rowTop, leftW, mainH);
        int headSize = 52;
        int hx = MARGIN + 14;
        int hy = rowTop + 14;
        if (head != null) g.drawImage(head, hx, hy, headSize, headSize, null);
        else {
            g.setColor(new Color(226, 234, 244));
            g.fill(new RoundRectangle2D.Float(hx, hy, headSize, headSize, 8, 8));
        }
        hx += headSize + 12;
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(MUTED);
        String pingLine = data.pingMs >= 0 ? "延迟: " + data.pingMs + "ms"
            : (data.online ? "延迟: --" : "状态: 离线");
        g.drawString(pingLine, hx, hy + 12);
        int sy = hy + 32;
        g.setFont(font(Font.BOLD, 16));
        int sx = hx;
        // 头像区名字行：<称号><玩家名><后缀> 单行（默认）；config 可切换两行
        // 称号/后缀原样显示（LP 里设置什么样就显示什么样，含自带 [] 括号），颜色按 MC 颜色码解析
        if (!snapshot.getTitle().trim().isEmpty()) {
            sx = drawSegments(g, McTextParser.parse(snapshot.getTitle(), TEAL), sx, sy) + 3;
        }
        sx = drawSegments(g, McTextParser.parse(data.playerName, INK), sx, sy);
        if (!snapshot.getSuffix().trim().isEmpty()) {
            drawSegments(g, McTextParser.parse(snapshot.getSuffix(), GOLD), sx + 3, sy);
        }
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(MUTED);
        g.drawString("权限组: " + (data.permGroup.trim().isEmpty() ? "默认" : data.permGroup), hx, sy + 18);
        g.setColor(data.online ? new Color(76, 190, 120) : new Color(150, 160, 175));
        g.fill(new Ellipse2D.Float(hx - 10, sy + 11, 7, 7));

        int modelTop = rowTop + headSize + 24;
        int modelH = mainH - headSize - 52;
        if (model != null) {
            BufferedImage scaled = scale(model, leftW - 44, modelH);
            g.drawImage(scaled, MARGIN + 22, modelTop, null);
        } else {
            g.setColor(MUTED);
            g.setFont(font(Font.PLAIN, 13));
            g.drawString("模型渲染不可用", MARGIN + leftW / 2 - 44, modelTop + modelH / 2);
        }
        g.setColor(new Color(96, 112, 140));
        g.setFont(font(Font.PLAIN, 11));
        g.drawString("通过多种来源获取玩家的皮肤来显示其头像和生成皮肤模型", MARGIN + 14, rowTop + mainH - 12);

        // ④ 右大卡：在线日历
        int calX = MARGIN + leftW + CARD_GAP;
        drawCard(g, calX, rowTop, rightW, mainH);
        YearMonth month = YearMonth.now();
        g.setColor(INK);
        g.setFont(font(Font.BOLD, 17));
        g.drawString("在线日历", calX + 16, rowTop + 32);
        g.setFont(font(Font.BOLD, 14));
        g.setColor(TEAL);
        String monthText = month.getYear() + "年" + month.getMonthValue() + "月";
        g.drawString(monthText, calX + rightW - 16 - g.getFontMetrics().stringWidth(monthText), rowTop + 32);
        g.setFont(font(Font.PLAIN, 10));
        int legendX = calX + rightW - 100;
        Color[] legendColors = {DAY_GREEN, DAY_YELLOW, DAY_RED, DAY_FUTURE};
        String[] legendTexts = {"当天上线过服务器", "今天还没上线", "当天未上线过", "没到时间"};
        for (int i = 0; i < 4; i++) {
            g.setColor(legendColors[i]);
            g.fill(new RoundRectangle2D.Float(legendX, rowTop + 50 + i * 16, 11, 11, 4, 4));
            g.setColor(MUTED);
            g.drawString(legendTexts[i], legendX + 15, rowTop + 59 + i * 16);
        }
        String[] wdNames = {"一", "二", "三", "四", "五", "六", "日"};
        int gridLeft = calX + 16;
        int gridW = rightW - 32 - 112;
        int cw = gridW / 7;
        g.setFont(font(Font.PLAIN, 12));
        for (int i = 0; i < 7; i++) {
            g.setColor(MUTED);
            int w = g.getFontMetrics().stringWidth(wdNames[i]);
            g.drawString(wdNames[i], gridLeft + i * cw + cw / 2 - w / 2, rowTop + 58);
        }
        int firstDow = month.atDay(1).getDayOfWeek().getValue() - 1;
        LocalDate today = LocalDate.now();
        g.setFont(font(Font.PLAIN, 12));
        for (int day = 1; day <= month.lengthOfMonth(); day++) {
            LocalDate d = month.atDay(day);
            int col = (firstDow + day - 1) % 7;
            int week = (firstDow + day - 1) / 7;
            int x = gridLeft + col * cw;
            int yy = rowTop + 70 + week * 26;
            Color dayColor;
            if (snapshot.getSignedDays().contains(d)) dayColor = DAY_GREEN;
            else if (d.isAfter(today)) dayColor = DAY_FUTURE;
            else if (d.isEqual(today)) dayColor = DAY_YELLOW;
            else dayColor = DAY_RED;
            g.setColor(dayColor);
            g.fill(new RoundRectangle2D.Float(x, yy - 13, cw - 5, 20, 8, 8));
            g.setColor(Color.WHITE);
            String t = String.valueOf(day);
            g.drawString(t, x + (cw - 5) / 2 - g.getFontMetrics().stringWidth(t) / 2, yy + 3);
        }
        YearMonth fm = YearMonth.from(today);
        int monthDays = 0;
        for (LocalDate d : snapshot.getSignedDays()) if (YearMonth.from(d).equals(fm)) monthDays++;
        g.setFont(font(Font.PLAIN, 12));
        g.setColor(INK);
        int weeksUsed = (firstDow + month.lengthOfMonth() - 1) / 7 + 1;
        int statsY = rowTop + 70 + weeksUsed * 26 + 10;
        g.drawString("连续在线天数: " + snapshot.getStreakDays(), calX + 16, statsY);
        g.drawString("本月在线天数: " + monthDays, calX + 16, statsY + 19);
        String totalText = "累计在线天数: " + snapshot.getTotalDays();
        g.drawString(totalText, calX + rightW - g.getFontMetrics().stringWidth(totalText) - 16, statsY + 19);
        int dividerY = statsY + 32;
        g.setColor(new Color(200, 214, 232));
        g.drawLine(calX + 16, dividerY, calX + rightW - 16, dividerY);
        g.setColor(INK);
        g.drawString("今日在线时长: " + dur(snapshot.getPlaytimeTodaySec()), calX + 16, dividerY + 20);
        g.drawString("本周在线时长: " + dur(snapshot.getPlaytimeWeekSec()), calX + 16, dividerY + 40);
        String totalTime = "累计在线时长: " + dur(snapshot.getPlaytimeTotalSec());
        g.drawString(totalTime, calX + rightW - g.getFontMetrics().stringWidth(totalTime) - 16, dividerY + 40);

        y = rowTop + mainH + CARD_GAP;

        // ── ⑤ 玩家信息卡：智能排版自适应 ──
        drawCard(g, MARGIN, y, W - MARGIN * 2, infoCardH);
        g.setColor(INK);
        g.setFont(font(Font.BOLD, 15));
        g.drawString("玩家信息", MARGIN + 16, y + 24);
        g.setFont(font(Font.PLAIN, 13));
        int col1x = MARGIN + 16;
        String blood = "血量: " + (int) snapshot.getHealth() + "/" + (int) snapshot.getMaxHealth();
        String expText = "经验值: Lv." + snapshot.getExpLevel();
        long firstSeenMs = snapshot.getFirstSeen() > 0 ? snapshot.getFirstSeen()
            : (data.firstPlayedMs > 0 ? data.firstPlayedMs : snapshot.getInstallAt());
        String firstSeenText;
        if (firstSeenMs > 0) {
            firstSeenText = "首次进入服务器时间: " + LocalDateTime.ofInstant(
                Instant.ofEpochMilli(firstSeenMs), ZoneId.of("Asia/Shanghai"))
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        } else {
            firstSeenText = "首次进入服务器时间: 未知";
        }
        String weaponText = "常用武器: " + (topWeapon != null ? topWeapon : "暂无数据");
        String groupText = "权限组: " + (data.permGroup.trim().isEmpty() ? "默认" : data.permGroup);
        String titleVal = snapshot.getTitle().trim().isEmpty() ? "无" : snapshot.getTitle();
        String suffixVal = snapshot.getSuffix().trim().isEmpty() ? "无" : snapshot.getSuffix();
        int col1Max = Math.max(Math.max(
                g.getFontMetrics().stringWidth(blood) + 18,
                g.getFontMetrics().stringWidth("称号: ") + g.getFontMetrics().stringWidth(titleVal)),
            Math.max(g.getFontMetrics().stringWidth("后缀: ") + g.getFontMetrics().stringWidth(suffixVal),
                g.getFontMetrics().stringWidth("当前状态: 在线")));
        int col2x = col1x + col1Max + 42;
        int col3Max = Math.max(Math.max(g.getFontMetrics().stringWidth(firstSeenText),
                g.getFontMetrics().stringWidth(weaponText)), g.getFontMetrics().stringWidth(groupText));
        int col3x = W - MARGIN - 16 - col3Max;

        g.setColor(DEATH_RED);
        g.setFont(font(Font.BOLD, 14));
        g.drawString("❤", col1x, y + 48);
        g.setColor(INK);
        g.setFont(font(Font.PLAIN, 13));
        g.drawString(blood, col1x + 16, y + 48);
        g.setColor(EXP_ORANGE);
        g.setFont(font(Font.BOLD, 13));
        g.drawString("✦", col2x, y + 48);
        g.setColor(INK);
        g.setFont(font(Font.PLAIN, 13));
        g.drawString(expText, col2x + 14, y + 48);
        int barX = col2x + 14 + g.getFontMetrics().stringWidth(expText) + 10;
        double prog = Math.min(Math.max(snapshot.getExpProgress(), 0.0), 1.0);
        String pct = (int) (prog * 100) + "%";
        int pctW = g.getFontMetrics().stringWidth(pct);
        int barW = Math.max(col3x - 14 - pctW - 10 - barX, 0);
        if (barW >= 56) {
            g.setColor(new Color(210, 220, 235));
            g.fill(new RoundRectangle2D.Float(barX, y + 39, barW, 9, 5, 5));
            g.setColor(EXP_ORANGE);
            g.fill(new RoundRectangle2D.Float(barX, y + 39, (float) (barW * prog), 9, 5, 5));
            g.setColor(MUTED);
            g.setFont(font(Font.PLAIN, 11));
            g.drawString(pct, barX + barW + 6, y + 48);
            g.setFont(font(Font.PLAIN, 13));
        } else {
            g.setColor(MUTED);
            g.setFont(font(Font.PLAIN, 11));
            g.drawString(pct, col3x - pctW - 20, y + 48);
            g.setFont(font(Font.PLAIN, 13));
        }
        g.setColor(INK);
        g.drawString(firstSeenText, col3x, y + 48);

        g.drawString("称号: ", col1x, y + 70);
        drawSegments(g, McTextParser.parse(titleVal, INK),
            col1x + g.getFontMetrics().stringWidth("称号: "), y + 70);
        g.setColor(INK);
        g.drawString("死亡数: " + snapshot.getDeaths(), col2x, y + 70);
        g.drawString(weaponText, col3x, y + 70);

        g.drawString("后缀: ", col1x, y + 92);
        drawSegments(g, McTextParser.parse(suffixVal, INK),
            col1x + g.getFontMetrics().stringWidth("后缀: "), y + 92);
        g.setColor(INK);
        g.drawString("击杀玩家数: " + snapshot.getKills(), col2x, y + 92);
        g.drawString(groupText, col3x, y + 92);

        g.drawString("当前状态: " + (data.online ? "在线" : "离线"), col1x, y + 114);
        if (!data.worldName.trim().isEmpty()) g.drawString("所在世界: " + data.worldName, col2x, y + 114);

        y += infoCardH + CARD_GAP;

        // ── ⑥ 近期击杀/死亡记录 ──
        drawCard(g, MARGIN, y, W - MARGIN * 2, eventH);
        g.setColor(INK);
        g.setFont(font(Font.BOLD, 14));
        g.drawString("近期击杀 / 死亡记录", MARGIN + 16, y + 22);
        if (events.isEmpty()) {
            g.setColor(MUTED);
            g.setFont(font(Font.PLAIN, 13));
            g.drawString("暂无战斗记录（安装本版本后随战斗自动累计）", MARGIN + 16, y + 44);
        } else {
            int ey = y + 44;
            for (ActivityStore.RecentEvent ev : events.subList(0, Math.min(5, events.size()))) {
                String time = LocalDateTime.ofInstant(Instant.ofEpochMilli(ev.getTs()),
                    ZoneId.of("Asia/Shanghai")).format(TIME_FMT);
                g.setFont(font(Font.PLAIN, 12));
                int timeW = g.getFontMetrics().stringWidth(time);
                int timeX = W - MARGIN - timeW - 10;
                if ("kill".equals(ev.getKind())) {
                    g.setColor(KILL_GREEN);
                    g.setFont(font(Font.BOLD, 13));
                    g.drawString("⚔", MARGIN + 14, ey);
                    drawFitted(g, McTextParser.parse(ev.getDetail().trim().isEmpty() ? "击杀" : ev.getDetail(), KILL_GREEN),
                        MARGIN + 34, ey, timeX - 14);
                } else {
                    g.setColor(DEATH_RED);
                    g.setFont(font(Font.BOLD, 13));
                    g.drawString("✟", MARGIN + 14, ey);
                    drawFitted(g, McTextParser.parse(ev.getDetail().trim().isEmpty() ? "死亡" : ev.getDetail(), DEATH_RED),
                        MARGIN + 34, ey, timeX - 14);
                }
                g.setColor(MUTED);
                g.setFont(font(Font.PLAIN, 12));
                g.drawString(time, timeX, ey);
                ey += 20;
            }
        }

        y += eventH + CARD_GAP;

        // ── ⑦ 近期聊天记录 ──
        drawCard(g, MARGIN, y, W - MARGIN * 2, chatH);
        g.setColor(INK);
        g.setFont(font(Font.BOLD, 14));
        g.drawString("近期聊天记录", MARGIN + 16, y + 22);
        if (chats.getEntries().isEmpty()) {
            g.setColor(MUTED);
            g.setFont(font(Font.PLAIN, 13));
            g.drawString("暂无公开聊天记录", MARGIN + 16, y + 44);
        } else {
            int cy = y + 44;
            int n = Math.min(8, chats.getEntries().size());
            for (int i = 0; i < n; i++) {
                agent.chatlog.ChatLogStore.Entry entry = chats.getEntries().get(i);
                String time = LocalDateTime.ofInstant(Instant.ofEpochMilli(entry.getAt()),
                    ZoneId.of("Asia/Shanghai")).format(TIME_FMT);
                g.setFont(font(Font.PLAIN, 11));
                int timeW = g.getFontMetrics().stringWidth(time);
                int timeX = W - MARGIN - timeW - 10;
                g.setFont(font(Font.PLAIN, 13));
                g.setColor(INK);
                String display = entry.getDisplay().trim().isEmpty() ? entry.getName() : entry.getDisplay();
                List<agent.text.TextSegment> segs =
                    new ArrayList<>(McTextParser.parse("<" + display + ">", INK));
                segs.addAll(McTextParser.parse(" " + entry.getMessage(), INK));
                drawFitted(g, segs, MARGIN + 14, cy, timeX - 14);
                g.setColor(MUTED);
                g.setFont(font(Font.PLAIN, 11));
                g.drawString(time, timeX, cy);
                cy += 20;
            }
        }

        // ── ⑧ 底部 powered by ──
        g.setFont(font(Font.PLAIN, 11));
        g.setColor(MUTED);
        String foot = "powered by HuHoBot PenguinAgent";
        g.drawString(foot, (W - g.getFontMetrics().stringWidth(foot)) / 2, H - MARGIN + 4);

        g.dispose();
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            if (!ImageIO.write(img, "png", bytes)) return null;
            return bytes.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    private static String dur(long sec) {
        long h = sec / 3600;
        long m = (sec % 3600) / 60;
        if (h >= 24) return (h / 24) + "天" + (h % 24) + "小时" + (m > 0 ? " " + m + "分" : "");
        if (h > 0) return h + "小时" + m + "分";
        return m + "分钟";
    }

    /** 段落绘制，超宽截断为省略号（逐段收缩）。 */
    private static void drawFitted(Graphics2D g, List<agent.text.TextSegment> segments, int startX, int y, int maxX) {
        int total = 0;
        for (agent.text.TextSegment s : segments) total += g.getFontMetrics().stringWidth(s.getText());
        if (startX + total <= maxX) {
            drawSegments(g, segments, startX, y);
            return;
        }
        int used = 0;
        List<agent.text.TextSegment> out = new ArrayList<>();
        int budget = maxX - startX - g.getFontMetrics().stringWidth("…");
        for (agent.text.TextSegment seg : segments) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < seg.getText().length(); i++) {
                String ch = String.valueOf(seg.getText().charAt(i));
                int w = g.getFontMetrics().stringWidth(ch);
                if (used + w > budget) break;
                sb.append(ch);
                used += w;
            }
            if (sb.length() > 0) out.add(seg.withText(sb.toString()));
            if (used >= budget) break;
        }
        if (out.isEmpty()) return;
        agent.text.TextSegment last = out.remove(out.size() - 1);
        out.add(last.withText(last.getText() + "…"));
        drawSegments(g, out, startX, y);
    }

    private static void drawCard(Graphics2D g, int x, int y, int w, int h) {
        RoundRectangle2D.Float card = new RoundRectangle2D.Float(x, y, w, h, 14, 14);
        g.setPaint(new GradientPaint(x, y, new Color(255, 255, 255, 210), x, y + h, new Color(240, 246, 252, 170)));
        g.fill(card);
        g.setColor(new Color(179, 199, 225, 225));
        g.setStroke(new BasicStroke(1f));
        g.draw(card);
    }

    /** 等比缩放并居中（不拉伸变形）。 */
    private static BufferedImage scale(BufferedImage src, int w, int h) {
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        double r = Math.min((double) w / src.getWidth(), (double) h / src.getHeight());
        int nw = Math.max(1, (int) (src.getWidth() * r));
        int nh = Math.max(1, (int) (src.getHeight() * r));
        g.drawImage(src, (w - nw) / 2, (h - nh) / 2, nw, nh, null);
        g.dispose();
        return out;
    }

    /** 颜色段绘制：返回结束 x。 */
    public static int drawSegments(Graphics2D g, List<agent.text.TextSegment> segments, int startX, int y) {
        int x = startX;
        Color oldColor = g.getColor();
        for (agent.text.TextSegment seg : segments) {
            g.setColor(seg.getColor());
            Font old = g.getFont();
            if (seg.isBold()) g.setFont(old.deriveFont(Font.BOLD));
            g.drawString(seg.getText(), x, y);
            x += g.getFontMetrics().stringWidth(seg.getText());
            g.setFont(old);
        }
        g.setColor(oldColor);
        return x;
    }

    private interface Throwing<T> { T get() throws Exception; }

    private static <T> T runCatchingNull(Throwing<T> fn) {
        try {
            return fn.get();
        } catch (Throwable t) {
            return null;
        }
    }
}
