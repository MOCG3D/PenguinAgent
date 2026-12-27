package agent.spigot.onlinelist;

import agent.monitor.OnlineHistoryStore;
import agent.text.McTextParser;
import agent.text.TextSegment;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.MultipleGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/** 玩家优先的亮色仪表板。所有块先测量再绘制；侧栏/文本均有严格裁剪范围。 */
public class OnlineListRenderer {
    public static final int WIDTH = 1200;
    private static final int M = 24;
    private static final int GAP = 10;
    private static final int CARD_HEIGHT = 76;
    private static final int ROW_GAP = 8;
    private static final int TITLE_HEIGHT = 36;
    private static final int MIN_PLAYER_ROWS = 3;
    private static final int PANEL_HEIGHT = 192;
    private static final Color INK = new Color(35, 47, 65);
    private static final Color MUTED = new Color(88, 105, 126);
    private static final Color GREEN = new Color(13, 123, 77);
    private static final Color RED = new Color(183, 40, 52);
    private static final Color BORDER = new Color(192, 211, 230, 210);
    private static final Color TRACK = new Color(213, 225, 239, 210);
    private static final Color TEAL = new Color(27, 139, 152);
    private static final Color CARD = new Color(255, 255, 255, 172);
    private static final Color CARD_EDGE = new Color(179, 199, 225, 225);
    private static final Color GOLD_EDGE = new Color(220, 151, 62);
    private static final Color VIOLET = new Color(125, 95, 180);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM-dd HH:mm")
        .withZone(ZoneId.of("Asia/Shanghai"));
    private static final AtomicInteger ASSET_PREPARES = new AtomicInteger();
    private static volatile BufferedImage sharedMascot;
    private static volatile boolean mascotLoaded;
    private static volatile Font sharedSymbols;
    private static volatile boolean symbolsLoaded;
    private static volatile List<BufferedImage> sharedHeads;
    private static volatile boolean headsLoaded;

    private final AvatarCache avatarCache;
    private final int cols;
    private final String configuredFont;
    private final String footerText;
    private final String protocolSummary;
    private final int maxRenderPlayers;
    private final List<String> customLines;
    private final String title;
    /** 玩家卡名字布局：single=单行 <称号><名><后缀>；two-line=两行 <名>/<称号><后缀>。 */
    private String nameLayout = "single";
    private final int side;
    private final int main;
    private final String family;

    /** 测试/调用方便捷重载（还原 KT 默认参数语义）。 */
    public OnlineListRenderer(AvatarCache avatarCache) {
        this(avatarCache, 2, "", "", null, 100, null, "在线列表");
    }

    public OnlineListRenderer(AvatarCache avatarCache, List<String> customLines) {
        this(avatarCache, 2, "", "", null, 100, customLines, "在线列表");
    }

    public OnlineListRenderer(AvatarCache avatarCache, int columns, List<String> customLines) {
        this(avatarCache, columns, "", "", null, 100, customLines, "在线列表");
    }

    public OnlineListRenderer(AvatarCache avatarCache, int columns) {
        this(avatarCache, columns, "", "", null, 100, null, "在线列表");
    }

    public OnlineListRenderer(AvatarCache avatarCache, int columns, String configuredFont,
                              String footerText, String protocolSummary, int maxRenderPlayers,
                              List<String> customLines, String title) {
        this.avatarCache = avatarCache;
        this.cols = Math.min(Math.max(columns, 1), 3);
        this.configuredFont = configuredFont != null ? configuredFont : "";
        this.footerText = footerText != null ? footerText : "Powered by HuHoBot";
        this.protocolSummary = protocolSummary;
        this.maxRenderPlayers = maxRenderPlayers;
        this.customLines = customLines != null ? customLines : new ArrayList<>();
        this.title = title != null ? title : "";
        this.nameLayout = "single";
        this.side = (WIDTH - M * 2 - GAP * this.cols) / (this.cols + 1);
        this.main = this.cols * this.side + (this.cols - 1) * GAP;
        this.family = agent.spigot.manager.FontManager.chooseFont(this.configuredFont);
    }

    public void setNameLayout(String layout) {
        if (layout != null && !layout.trim().isEmpty()) this.nameLayout = layout.trim();
    }

    public static int assetPreparationCount() { return ASSET_PREPARES.get(); }

    private static BufferedImage mascot() {
        if (!mascotLoaded) {
            synchronized (OnlineListRenderer.class) {
                if (!mascotLoaded) {
                    try (java.io.InputStream input =
                             OnlineListRenderer.class.getResourceAsStream("/online/HuHo.png")) {
                        if (input != null) {
                            BufferedImage source = ImageIO.read(input);
                            if (source != null) {
                                BufferedImage image = new BufferedImage(source.getWidth(),
                                    source.getHeight(), BufferedImage.TYPE_INT_ARGB);
                                Graphics2D g = image.createGraphics();
                                g.drawImage(source, 0, 0, null);
                                g.dispose();
                                int[] pixels = ((java.awt.image.DataBufferInt) image.getRaster().getDataBuffer()).getData();
                                for (int i = 0; i < pixels.length; i++) {
                                    if ((pixels[i] >>> 24) < 36) pixels[i] = pixels[i] & 0x00ffffff;
                                }
                                ASSET_PREPARES.incrementAndGet();
                                sharedMascot = image;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                mascotLoaded = true;
            }
        }
        return sharedMascot;
    }

    private static Font symbolFont() {
        if (!symbolsLoaded) {
            synchronized (OnlineListRenderer.class) {
                if (!symbolsLoaded) {
                    try (java.io.InputStream input =
                             OnlineListRenderer.class.getResourceAsStream("/fonts/HuHoSymbols.ttf")) {
                        if (input != null) sharedSymbols = Font.createFont(Font.TRUETYPE_FONT, input);
                    } catch (Throwable ignored) {
                    }
                    symbolsLoaded = true;
                }
            }
        }
        return sharedSymbols;
    }

    private static List<BufferedImage> defaultHeads() {
        if (!headsLoaded) {
            synchronized (OnlineListRenderer.class) {
                if (!headsLoaded) {
                    List<BufferedImage> heads = new ArrayList<>();
                    for (String name : new String[]{"steve", "alex", "ari", "efe", "kai", "makena",
                        "noor", "sunny", "zuri"}) {
                        try (java.io.InputStream input =
                                 OnlineListRenderer.class.getResourceAsStream("/online/head-" + name + ".png")) {
                            if (input != null) {
                                BufferedImage head = ImageIO.read(input);
                                if (head != null) heads.add(head);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    sharedHeads = heads;
                    headsLoaded = true;
                }
            }
        }
        return sharedHeads;
    }

    /** 原 KT data class Box。 */
    public static final class Box {
        public final int x;
        public final int y;
        public final int w;
        public final int h;

        Box(int x, int y, int w, int h) { this.x = x; this.y = y; this.w = w; this.h = h; }

        @Override public boolean equals(Object o) {
            if (!(o instanceof Box)) return false;
            Box b = (Box) o;
            return x == b.x && y == b.y && w == b.w && h == b.h;
        }

        @Override public int hashCode() { return java.util.Objects.hash(x, y, w, h); }
    }

    /** 原 KT data class Layout。 */
    public static final class Layout {
        public final Box players;
        public final Box sidebar;
        public final Box trend;
        public final Box metrics;
        public final Box footer;
        public final int height;

        Layout(Box players, Box sidebar, Box trend, Box metrics, Box footer, int height) {
            this.players = players;
            this.sidebar = sidebar;
            this.trend = trend;
            this.metrics = metrics;
            this.footer = footer;
            this.height = height;
        }
    }

    public List<Box> playerBoxes(ServerSnapshot snapshot) {
        int shown = Math.min(snapshot.getPlayers().size(), maxRenderPlayers);
        List<Box> boxes = new ArrayList<>();
        for (int index = 0; index < shown; index++) {
            boxes.add(new Box(M + (index % cols) * (side + GAP),
                M + TITLE_HEIGHT + (index / cols) * (CARD_HEIGHT + ROW_GAP), side, CARD_HEIGHT));
        }
        return boxes;
    }

    /** 左栏始终是玩家网格，右栏独占服务器资料；下排固定高度，不继承上方空隙。 */
    public Layout layout(ServerSnapshot s) {
        BufferedImage probeImage = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D probe = probeImage.createGraphics();
        int infoHeight;
        try {
            probe.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            infoHeight = sidebar(probe, s, false, null);
        } finally {
            probe.dispose();
        }
        // MOTD 自适应：MOTD 长（>60 字符）时信息卡（side）加宽、玩家列表（main）同步压缩，
        // 保证 MOTD 完整显示不截断；趋势/玩家区域在下一行自动分配剩余空间。
        String motdPlain = McTextParser.plainText(s.getMotd());
        int sideW = this.side;
        int mainW = this.main;
        if (motdPlain.length() > 60) {
            int extra = Math.min(200, (motdPlain.length() - 60) * 3);
            sideW = Math.min(this.side + extra, WIDTH - M * 2 - 420);
            mainW = Math.max(WIDTH - M * 2 - GAP - sideW, 420);
        }
        int shown = Math.min(s.getPlayers().size(), maxRenderPlayers);
        int rows = Math.max(MIN_PLAYER_ROWS, (shown + cols - 1) / cols);
        int playerHeight = TITLE_HEIGHT + rows * CARD_HEIGHT + (rows - 1) * ROW_GAP;
        int panelTop = M + Math.max(playerHeight, infoHeight) + GAP;
        int footerTop = panelTop + PANEL_HEIGHT + 8;
        int footerH = 136;
        return new Layout(new Box(M, M, mainW, playerHeight), new Box(M + mainW + GAP, M, sideW, infoHeight),
            new Box(M, panelTop, mainW, PANEL_HEIGHT), new Box(M + mainW + GAP, panelTop, sideW, PANEL_HEIGHT),
            new Box(0, footerTop, WIDTH, footerH), footerTop + footerH);
    }

    public byte[] render(ServerSnapshot snapshot) {
        List<OnlineListPlayer> allPlayers = snapshot.getPlayers();
        List<OnlineListPlayer> shown = allPlayers.size() > maxRenderPlayers
            ? allPlayers.subList(0, maxRenderPlayers) : allPlayers;
        Map<String, BufferedImage> heads = avatarCache.loadAll(shown);
        Layout l = layout(snapshot);
        BufferedImage image = new BufferedImage(WIDTH, l.height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            // 多段柔和底色，拒绝纯白画布；卡片稍透，让色彩与立绘从下面透出。
            g.setPaint(new LinearGradientPaint(0f, 0f, (float) WIDTH, (float) l.height,
                new float[]{0f, 0.48f, 1f}, new Color[]{new Color(210, 240, 250),
                new Color(226, 232, 250), new Color(239, 227, 244)},
                MultipleGradientPaint.CycleMethod.NO_CYCLE));
            g.fillRect(0, 0, WIDTH, l.height);
            // HuHo 娘放大、置中、柔和淡化为背景；只清理原图近透明边缘，不叠加外发光。
            BufferedImage m = mascot();
            if (m != null) {
                java.awt.Composite old = g.getComposite();
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.19f));
                int w = Math.min(1180, (int) (l.height * 0.86 * m.getWidth() / m.getHeight()));
                int h = (int) ((double) w * m.getHeight() / m.getWidth());
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(m, (WIDTH - w) / 2, (l.height - h) / 2, w, h, null);
                // 第二个淡化插画锚定左下，绘制在卡片底层而不是盖住趋势文字。
                int miniW = 112;
                int miniH = (int) ((double) miniW * m.getHeight() / m.getWidth());
                java.awt.Shape clip = g.getClip();
                g.clipRect(0, l.footer.y, 200, l.footer.h);
                g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.90f));
                g.drawImage(m, 14, l.footer.y + 4, miniW, miniH, null);
                g.setClip(clip);
                g.setComposite(old);
            }
            drawPlayers(g, snapshot, heads, l.players);
            card(g, l.sidebar, CARD);
            clipped(g, l.sidebar, () -> sidebar(g, snapshot, true, null));
            drawTrend(g, l.trend);
            drawMetrics(g, snapshot, l.metrics);
            drawFooter(g, snapshot, l.footer);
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

    private void drawPlayers(Graphics2D g, ServerSnapshot s, Map<String, BufferedImage> heads, Box box) {
        String heading = title.isEmpty() ? (s.getConfiguredTitle().isEmpty() ? "在线列表" : s.getConfiguredTitle())
            : title;
        rich(g, heading, box.x, box.y + 25, main, 24, 1, true, false);
        if (s.getPlayers().isEmpty()) {
            Box b = new Box(box.x, box.y + 36, main, 82);
            card(g, b, CARD);
            text(g, "当前没有玩家在线", b.x + 18, b.y + 34, 19, true, INK);
            text(g, "服务器仍在运行", b.x + 18, b.y + 59, 15, false, MUTED);
            return;
        }
        List<Box> boxes = playerBoxes(s);
        int count = Math.min(s.getPlayers().size(), boxes.size());
        for (int i = 0; i < count; i++) {
            OnlineListPlayer p = s.getPlayers().get(i);
            Box b = boxes.get(i);
            int x = b.x;
            int y = b.y;
            int cw = b.w;
            drawPlayerCard(g, b, p);
            clipped(g, b, () -> {
                BufferedImage head = heads.get(p.getUuid());
                if (head == null && !defaultHeads().isEmpty()) {
                    head = defaultHeads().get(Math.floorMod(p.getUuid().hashCode(), defaultHeads().size()));
                }
                if (head != null) {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                        RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
                    g.drawImage(roundHead(head), x + 10, y + 12, null);
                }
                drawPlayerName(g, p, x + 57, y + 23, cw - 67);
                String status = playerStatus(p);
                g.setFont(font(statusSize(), true, false));
                g.setColor(p.getAdministrator() ? new Color(141, 91, 23) : new Color(39, 128, 99));
                g.drawString(status, x + 57, y + 62);
                String ping = p.getPingMs() < 0 ? "延迟 —" : p.getPingMs() + " ms";
                int start = x + 57 + g.getFontMetrics().stringWidth(status) + 9;
                g.setFont(font(latencySize(), true, false));
                g.setColor(latencyColour(p.getPingMs()));
                g.drawString(ping, start, y + 62);
            });
        }
    }

    public static String playerStatus(OnlineListPlayer player) {
        return player.getAdministrator() ? "ADMIN" : "ONLINE";
    }

    public static int latencySize() { return 15; }

    public static int statusSize() { return 11; }

    public static boolean highlighted(OnlineListPlayer p) { return p.getAdministrator(); }

    private void drawPlayerCard(Graphics2D g, Box b, OnlineListPlayer p) {
        boolean admin = highlighted(p);
        Color start = admin ? new Color(255, 247, 224, 230) : new Color(255, 255, 255, 174);
        Color end = admin ? new Color(255, 226, 204, 226) : new Color(224, 242, 253, 183);
        RoundRectangle2D.Float shape = new RoundRectangle2D.Float(b.x, b.y, b.w, b.h, 17f, 17f);
        g.setPaint(new GradientPaint(b.x, b.y, start, b.x, b.y + b.h, end));
        g.fill(shape);
        g.setColor(admin ? GOLD_EDGE : CARD_EDGE);
        g.setStroke(new BasicStroke(admin ? 2.2f : 1f));
        g.draw(shape);
        if (admin) {
            g.setColor(new Color(255, 255, 255, 110));
            g.setStroke(new BasicStroke(0.8f));
            g.drawRoundRect(b.x + 3, b.y + 3, b.w - 6, b.h - 6, 13, 13);
        }
        // No lines or badges above any avatar, including administrators.
    }

    public static Color latencyColour(int ping) {
        if (ping < 0) return MUTED;
        if (ping <= 100) return GREEN;
        if (ping <= 200) return new Color(154, 96, 16);
        return RED;
    }

    /** 0..1 fill contracts used by the visible three progress bars. MSPT measures load against 100 ms. */
    public List<Double> performanceFractions(ServerSnapshot snapshot) {
        List<Double> out = new ArrayList<>();
        Double tps = snapshot.getTps();
        out.add(tps != null ? Math.min(Math.max(tps / 20.0, 0.0), 1.0) : 0.0);
        Double mspt = snapshot.getMspt();
        out.add(mspt != null ? Math.min(Math.max(mspt / 50.0, 0.0), 1.0) : 0.0);
        out.add(snapshot.getMemoryMaxMb() > 0
            ? Math.min(Math.max((double) snapshot.getMemoryUsedMb() / snapshot.getMemoryMaxMb(), 0.0), 1.0)
            : 0.0);
        return out;
    }

    private int sidebar(Graphics2D g, ServerSnapshot s, boolean draw, int[] detailsStart) {
        int x = M + main + GAP + 20;
        int w = side - 40;
        int y = M + 16;
        if (s.getIcon() != null) {
            if (draw) {
                java.awt.Shape oldClip = g.getClip();
                g.setClip(new RoundRectangle2D.Float(x, y, 52f, 52f, 14f, 14f));
                g.drawImage(s.getIcon(), x, y, 52, 52, null);
                g.setClip(oldClip);
                g.setColor(BORDER);
                g.setStroke(new BasicStroke(1.2f));
                g.drawRoundRect(x, y, 52, 52, 14, 14);
            }
        }
        int tx = s.getIcon() == null ? x : x + 64;
        int nw = s.getIcon() == null ? w : w - 64;
        int lines = rich(g, s.getServerName(), tx, y + 22, nw, 22, 3, draw, false);
        y += s.getIcon() == null ? lines * 28 + 7 : Math.max(56, lines * 28 + 5);
        String count = "在线玩家 " + s.getTotalOnlinePlayers() + " / " + s.getMaxPlayers();
        y += rich(g, "<bold>" + count + "</bold>", x, y + 20, w, 17, 2, draw, false) * 23 + 6;
        // 两行 JSON/MiniMessage MOTD 换行保留；侧栏窄时可自然延伸，所有已测行计入高度。
        if (s.getMotd() != null && !s.getMotd().trim().isEmpty()) {
            String motdPlain = McTextParser.plainText(s.getMotd());
            // 长 MOTD：缩小字号并允许多行，尽量完整呈现，不挤占下方信息。
            int motdSize = motdPlain.length() > 90 ? 15 : 17;
            int motdLines = motdPlain.length() > 90 ? 12 : 8;
            y += rich(g, s.getMotd().replace("\\n", "\n"), x, y + 20, w, motdSize, motdLines, draw, false)
                * (motdSize + 6) + 7;
        }
        if (s.getServerIp() != null && !s.getServerIp().trim().isEmpty()) {
            y += rich(g, "<bold>服务器地址：</bold>" + s.getServerIp(), x, y + 20, w, 17, 3, draw, false) * 23 + 7;
        }
        int customCount = 0;
        for (String line : customLines) {
            if (customCount >= 6) break;
            if (McTextParser.plainText(line).trim().isEmpty()) continue;
            y += rich(g, line, x, y + 18, w, 16, 5, draw, false) * 22 + 5;
            customCount++;
        }
        String version = "";
        Matcher matcher = Pattern.compile("\\d+\\.\\d+(?:\\.\\d+)?").matcher(s.getCoreVersion());
        if (matcher.find()) version = matcher.group();
        List<String[]> facts = new ArrayList<>();
        if (!s.getBrand().isEmpty()) facts.add(new String[]{"核心", s.getBrand()});
        if (!version.isEmpty()) facts.add(new String[]{"版本", version});
        if (!s.getProtocolVersion().isEmpty()) facts.add(new String[]{"协议", s.getProtocolVersion()});
        if (!s.getViaRange().isEmpty()) facts.add(new String[]{"兼容", s.getViaRange()});
        if (!facts.isEmpty()) y += 4;
        if (detailsStart != null) detailsStart[0] = y;
        for (String[] fact : facts) {
            int used = rich(g, "<bold>" + fact[0] + "</bold> · " + fact[1], x, y + 18, w, 16, 4, draw, false);
            y += used * 22 + 5;
        }
        return Math.max(y - M + 12, 150);
    }

    public int detailsTop(ServerSnapshot s) {
        BufferedImage probeImage = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = probeImage.createGraphics();
        int[] result = {0};
        try {
            sidebar(g, s, false, result);
        } finally {
            g.dispose();
        }
        return result[0];
    }

    public Color metricColour(int index, ServerSnapshot s) {
        Double severity;
        if (index == 0) {
            Double tps = s.getTps();
            severity = tps != null && Double.isFinite(tps) ? Math.min(Math.max((20.0 - tps) / 8.0, 0.0), 1.0) : null;
        } else if (index == 1) {
            Double mspt = s.getMspt();
            severity = mspt != null && Double.isFinite(mspt) ? Math.min(Math.max((mspt - 20.0) / 50.0, 0.0), 1.0) : null;
        } else {
            severity = s.getMemoryMaxMb() <= 0 ? null
                : Math.min(Math.max((double) s.getMemoryUsedMb() / s.getMemoryMaxMb() - 0.50, 0.0) / 0.45, 1.0);
        }
        if (severity == null) return MUTED;
        Color green = index == 1 ? new Color(25, 139, 155) : new Color(24, 147, 113);
        Color amber = new Color(194, 138, 40);
        Color red = new Color(208, 53, 76);
        Color from = severity < 0.5 ? green : amber;
        Color to = severity < 0.5 ? amber : red;
        double t = severity < 0.5 ? severity * 2 : (severity - 0.5) * 2;
        return new Color(
            (int) (from.getRed() + (to.getRed() - from.getRed()) * t),
            (int) (from.getGreen() + (to.getGreen() - from.getGreen()) * t),
            (int) (from.getBlue() + (to.getBlue() - from.getBlue()) * t));
    }

    private void drawMetrics(Graphics2D g, ServerSnapshot s, Box b) {
        card(g, b, CARD);
        text(g, "实时性能", b.x + 18, b.y + 29, 21, true, INK);
        double used = Math.max(s.getMemoryUsedMb(), 0.0);
        double max = Math.max(s.getMemoryMaxMb(), 0.0);
        List<Double> ratios = performanceFractions(s);
        String[] labels = {"TPS", "MSPT", "内存"};
        String[] values = new String[3];
        Double tps = s.getTps();
        values[0] = tps != null ? String.format(Locale.ROOT, "%.1f", Math.min(tps, 20.0)) : "";
        Double mspt = s.getMspt();
        values[1] = mspt != null ? String.format(Locale.ROOT, "%.1f ms", mspt) : "";
        values[2] = max > 0 ? String.format(Locale.ROOT, "%.1f / %.1f GiB", used / 1024, max / 1024) : "—";
        int barW = b.w - 38;
        for (int i = 0; i < 3; i++) {
            int rowY = b.y + 52 + i * 49;
            text(g, labels[i], b.x + 18, rowY, 15, false, MUTED);
            String value = values[i].isEmpty() ? "—" : values[i];
            g.setFont(font(18, true, false));
            Color valueColour = metricColour(i, s);
            g.setColor(valueColour);
            g.drawString(value, b.x + b.w - 18 - g.getFontMetrics().stringWidth(value), rowY);
            int trackY = rowY + 8;
            g.setColor(TRACK);
            g.fillRoundRect(b.x + 18, trackY, barW, 8, 8, 8);
            int fill = (int) (barW * ratios.get(i));
            fill = Math.min(Math.max(fill, 0), barW);
            if (fill > 0) {
                Color barColor = metricColour(i, s);
                g.setPaint(new GradientPaint(b.x + 18f, (float) trackY, barColor,
                    (float) (b.x + 18 + fill), (float) trackY, barColor.brighter()));
                g.fillRoundRect(b.x + 18, trackY, fill, 8, 8, 8);
                g.setPaint(Color.BLACK);
            }
        }
    }

    private void drawTrend(Graphics2D g, Box b) {
        card(g, b, CARD);
        text(g, "在线趋势 · 最近 48 小时", b.x + 18, b.y + 29, 21, true, INK);
        List<kotlin.Pair<Long, Integer>> pts = OnlineHistoryStore.recent(48);
        if (pts.size() < 2) {
            text(g, "正在记录在线人数，进出服立即采样", b.x + 18, b.y + 91, 18, false, MUTED);
            return;
        }
        int x = b.x + 43;
        int y = b.y + 47;
        int w = b.w - 57;
        int h = b.h - 85;
        int top = 1;
        for (kotlin.Pair<Long, Integer> point : pts) top = Math.max(top, point.getSecond());
        long first = pts.get(0).getFirst();
        long span = Math.max(1L, pts.get(pts.size() - 1).getFirst() - first);
        double[] xs = new double[pts.size()];
        double[] ys = new double[pts.size()];
        for (int i = 0; i < pts.size(); i++) {
            kotlin.Pair<Long, Integer> p = pts.get(i);
            xs[i] = x + (double) w * (p.getFirst() - first) / span;
            ys[i] = y + h - (double) h * p.getSecond() / top;
        }
        g.setStroke(new BasicStroke(1f));
        Set<Integer> gridLines = new LinkedHashSet<>();
        gridLines.add(0);
        gridLines.add(top / 4);
        gridLines.add(top / 2);
        gridLines.add((top * 3) / 4);
        gridLines.add(top);
        for (int n : gridLines) {
            int yy = (int) (y + h - (double) h * n / top);
            g.setColor(BORDER);
            g.drawLine(x, yy, x + w, yy);
            text(g, String.valueOf(n), b.x + 14, yy + 5, 14, false, MUTED);
        }
        Path2D.Double curve = new Path2D.Double();
        curve.moveTo(xs[0], ys[0]);
        double[] secants = new double[pts.size() - 1];
        for (int i = 0; i < pts.size() - 1; i++) {
            secants[i] = (ys[i + 1] - ys[i]) / Math.max(1e-9, xs[i + 1] - xs[i]);
        }
        double[] slopes = new double[pts.size()];
        slopes[0] = secants[0];
        slopes[slopes.length - 1] = secants[secants.length - 1];
        for (int i = 1; i < pts.size() - 1; i++) {
            double left = secants[i - 1];
            double right = secants[i];
            if (left * right <= 0.0) {
                slopes[i] = 0.0;
            } else {
                double dx0 = xs[i] - xs[i - 1];
                double dx1 = xs[i + 1] - xs[i];
                double weighted = (left * dx1 + right * dx0) / (dx0 + dx1);
                slopes[i] = Math.signum(weighted)
                    * Math.min(Math.abs(weighted), 3.0 * Math.min(Math.abs(left), Math.abs(right)));
            }
        }
        for (int i = 0; i < pts.size() - 1; i++) {
            double px = xs[i];
            double py = ys[i];
            double qx = xs[i + 1];
            double qy = ys[i + 1];
            double dx = qx - px;
            double cy1 = py + slopes[i] * dx / 3.0;
            double cy2 = qy - slopes[i + 1] * dx / 3.0;
            double low = Math.min(py, qy);
            double high = Math.max(py, qy);
            cy1 = Math.min(Math.max(cy1, low), high);
            cy2 = Math.min(Math.max(cy2, low), high);
            curve.curveTo(px + dx / 3.0, cy1, qx - dx / 3.0, cy2, qx, qy);
        }
        Path2D.Double area = new Path2D.Double(curve);
        area.lineTo(xs[xs.length - 1], y + h);
        area.lineTo(xs[0], y + h);
        area.closePath();
        g.setPaint(new GradientPaint(0f, (float) y, new Color(43, 157, 169, 105),
            0f, (float) (y + h), new Color(97, 145, 206, 8)));
        g.fill(area);
        g.setColor(TEAL);
        g.setStroke(new BasicStroke(3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        g.draw(curve);
        int peakIndex = 0;
        for (int i = 1; i < pts.size(); i++) {
            if (pts.get(i).getSecond() > pts.get(peakIndex).getSecond()) peakIndex = i;
        }
        kotlin.Pair<Long, Integer> peak = pts.get(peakIndex);
        double peakX = xs[peakIndex];
        double peakY = ys[peakIndex];
        g.setColor(Color.WHITE);
        g.fill(new Ellipse2D.Double(peakX - 6, peakY - 6, 12.0, 12.0));
        g.setColor(TEAL);
        g.setStroke(new BasicStroke(2f));
        g.draw(new Ellipse2D.Double(peakX - 6, peakY - 6, 12.0, 12.0));
        // 峰值人数直接标在峰值点旁边（自动避开左右边界，不遮挡数据）
        String label = "峰值 " + peak.getSecond() + " 人";
        g.setFont(font(14, true, false));
        int lw = g.getFontMetrics().stringWidth(label);
        int lx = (int) peakX + 12; // 默认放点右侧
        if (lx + lw > b.x + b.w - 8) lx = (int) peakX - lw - 12; // 越右界则放左侧
        int ly = (int) peakY - 10;
        if (ly < b.y + 20) ly = (int) peakY + 24; // 越上界则放点下方
        g.setColor(new Color(23, 78, 96));
        g.drawString(label, lx, ly);
        g.setFont(font(12, false, false));
        g.setColor(MUTED);
        g.drawString("48 小时在线趋势", b.x + 16, b.y + 26);
        List<kotlin.Pair<Double, String>> labels = trendTimeLabels(pts, 7, ZoneId.of("Asia/Shanghai"));
        g.setFont(font(11, false, false));
        g.setColor(MUTED);
        for (kotlin.Pair<Double, String> entry : labels) {
            int at = (int) (x + w * entry.getFirst());
            int width = g.getFontMetrics().stringWidth(entry.getSecond());
            int left = Math.min(Math.max(at - width / 2, x), x + w - width);
            g.drawString(entry.getSecond(), left, b.y + b.h - 11);
        }
    }

    public static List<kotlin.Pair<Double, String>> trendTimeLabels(
            List<kotlin.Pair<Long, Integer>> points, int slots, ZoneId zone) {
        List<kotlin.Pair<Double, String>> out = new ArrayList<>();
        if (points.isEmpty()) return out;
        long first = points.get(0).getFirst();
        long last = points.get(points.size() - 1).getFirst();
        long span = Math.max(last - first, 0L);
        int count = span == 0L ? 1 : Math.min(Math.max(slots, 2), 7);
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern(span < 120000L ? "HH:mm:ss" : "MM-dd HH:mm")
            .withZone(zone);
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < count; i++) {
            double fraction = count == 1 ? 0.0 : (double) i / (count - 1);
            String label = formatter.format(Instant.ofEpochMilli(first + (long) (span * fraction)));
            if (seen.add(label)) out.add(new kotlin.Pair<>(fraction, label));
        }
        return out;
    }

    private void drawFooter(Graphics2D g, ServerSnapshot s, Box b) {
        center(g, footerText.isEmpty() ? "Powered by HuHoBot" : footerText, b.y + 34, 16, false);
        if (s.getTotalPages() > 1) {
            center(g, "第 " + s.getCurrentPage() + " / " + s.getTotalPages() + " 页", b.y + 58, 15, true);
        }
        center(g, "更新 " + TIME.format(Instant.ofEpochMilli(s.getCapturedAt())), b.y + 84, 13, false);
        if (s.getPlayers().size() > maxRenderPlayers) center(g, "其余玩家见文字名单", b.y + 110, 13, false);
    }

    private static BufferedImage roundHead(BufferedImage head) {
        BufferedImage tile = new BufferedImage(38, 38, BufferedImage.TYPE_INT_ARGB);
        Graphics2D mask = tile.createGraphics();
        try {
            mask.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            mask.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            mask.setColor(Color.WHITE);
            mask.fillRoundRect(0, 0, 38, 38, 12, 12);
            mask.setComposite(AlphaComposite.SrcIn);
            mask.drawImage(head, 0, 0, 38, 38, null);
        } finally {
            mask.dispose();
        }
        return tile;
    }

    private void drawPlayerName(Graphics2D g, OnlineListPlayer p, int x, int base, int w) {
        boolean twoLine = "two-line".equalsIgnoreCase(nameLayout);
        String display = p.getDisplayName() == null || p.getDisplayName().isEmpty()
            ? p.getPrefix() + p.getName() + p.getSuffix() : p.getDisplayName();
        if (twoLine) {
            // 两行：上行玩家名，下行 <称号><后缀>（原样，含 LP 设置的括号与颜色）
            List<TextSegment> nameSeg = McTextParser.parse(p.getName(), INK);
            int size = 16;
            richSegments(g, nameSeg, x, base, w, size, 1, true, true);
            String meta = (p.getPrefix() == null ? "" : p.getPrefix()) + (p.getSuffix() == null ? "" : p.getSuffix());
            if (!meta.trim().isEmpty()) {
                richSegments(g, McTextParser.parse(meta, TEAL), x, base + 18, w, 12, 1, true, false);
            }
            return;
        }
        String display0 = display;
        List<TextSegment> segments = McTextParser.parse(
            display0.length() > 768 ? display0.substring(0, 768) : display0, INK);
        StringBuilder plainBuilder = new StringBuilder();
        for (TextSegment segment : segments) plainBuilder.append(segment.getText());
        String plain = plainBuilder.toString();
        int nameAt = p.getName().isEmpty() ? -1 : plain.lastIndexOf(p.getName());
        List<TextSegment> identity = nameAt < 0
            ? java.util.Collections.singletonList(new TextSegment(p.getName(), INK))
            : slice(segments, nameAt, nameAt + p.getName().length());
        List<TextSegment> metadata = nameAt < 0 ? segments : new ArrayList<>();
        if (nameAt >= 0) {
            metadata.addAll(slice(segments, 0, nameAt));
            metadata.addAll(slice(segments, nameAt + p.getName().length(), plain.length()));
        }
        // IDs are atomic identities, not ordinary words. Never wrap one around a long title.
        int size = 14;
        for (int candidate : new int[]{18, 16, 14}) {
            if (!wrapRich(g, identity, w, candidate, 1, true).trimmed) {
                size = candidate;
                break;
            }
        }
        richSegments(g, identity, x, base, w, size, 1, true, true);
        boolean hasMetadata = false;
        for (TextSegment segment : metadata) {
            if (!segment.getText().trim().isEmpty()) { hasMetadata = true; break; }
        }
        if (hasMetadata) richSegments(g, metadata, x, base + 20, w, 14, 1, true, false);
    }

    private static List<TextSegment> slice(List<TextSegment> segments, int start, int end) {
        List<TextSegment> out = new ArrayList<>();
        if (end <= start) return out;
        int offset = 0;
        for (TextSegment segment : segments) {
            int from = Math.max(start - offset, 0);
            int to = Math.min(end - offset, segment.getText().length());
            offset += segment.getText().length();
            if (from < to) out.add(segment.withText(segment.getText().substring(from, to)));
        }
        return out;
    }

    private static final class Glyph {
        final String value;
        final TextSegment style;
        final int width;

        Glyph(String value, TextSegment style, int width) {
            this.value = value;
            this.style = style;
            this.width = width;
        }
    }

    private static final class Wrapped {
        final List<List<Glyph>> rows;
        final boolean trimmed;

        Wrapped(List<List<Glyph>> rows, boolean trimmed) {
            this.rows = rows;
            this.trimmed = trimmed;
        }
    }

    private Wrapped wrapRich(Graphics2D g, List<TextSegment> segments, int w, int size,
                             int maxLines, boolean bold) {
        List<List<Glyph>> rows = new ArrayList<>();
        rows.add(new ArrayList<>());
        int width = 0;
        boolean trimmed = false;
        StringBuilder plainBuilder = new StringBuilder();
        for (TextSegment segment : segments) plainBuilder.append(segment.getText());
        String plain = plainBuilder.toString();
        java.text.BreakIterator breaker = java.text.BreakIterator.getCharacterInstance(Locale.ROOT);
        breaker.setText(plain);
        int segment = 0;
        int segmentEnd = segments.isEmpty() ? 0 : segments.get(0).getText().length();
        int begin = breaker.first();
        int end = breaker.next();
        while (end != java.text.BreakIterator.DONE) {
            while (segment < segments.size() - 1 && begin >= segmentEnd) {
                segment++;
                segmentEnd += segments.get(segment).getText().length();
            }
            TextSegment seg = segment < segments.size() ? segments.get(segment) : null;
            if (seg == null) break;
            String txt = plain.substring(begin, end);
            begin = end;
            end = breaker.next();
            if ("\r".equals(txt)) continue;
            if (txt.contains("\n")) {
                if (rows.size() >= maxLines) { trimmed = true; break; }
                rows.add(new ArrayList<>());
                width = 0;
                continue;
            }
            g.setFont(glyphFont(txt, size, bold || seg.isBold(), seg.isItalic()));
            int cw = g.getFontMetrics().stringWidth(txt);
            if (width + cw > w && !rows.get(rows.size() - 1).isEmpty()) {
                if (rows.size() >= maxLines) { trimmed = true; break; }
                rows.add(new ArrayList<>());
                width = 0;
            }
            rows.get(rows.size() - 1).add(new Glyph(txt, seg, cw));
            width += cw;
        }
        if (trimmed) {
            List<Glyph> row = rows.get(rows.size() - 1);
            TextSegment style = !row.isEmpty() ? row.get(row.size() - 1).style
                : segments.isEmpty() ? new TextSegment("", INK) : segments.get(0);
            g.setFont(glyphFont("…", size, bold || style.isBold(), style.isItalic()));
            int dots = g.getFontMetrics().stringWidth("…");
            while (!row.isEmpty() && width + dots > w) {
                width -= row.remove(row.size() - 1).width;
            }
            row.add(new Glyph("…", style, dots));
        }
        return new Wrapped(rows, trimmed);
    }

    /** 先测每个字素，再换行或省略；同一行的样式和渐变不会被重新拼接。 */
    private int rich(Graphics2D g, String raw, int x, int base, int w, int size, int maxLines,
                     boolean draw, boolean bold) {
        String clipped0 = raw.length() > 1536 ? raw.substring(0, 1536) : raw;
        return richSegments(g, McTextParser.parse(clipped0, INK), x, base, w, size, maxLines, draw, bold);
    }

    private int richSegments(Graphics2D g, List<TextSegment> segments, int x, int base, int w,
                             int size, int maxLines, boolean draw, boolean bold) {
        List<List<Glyph>> rows = wrapRich(g, segments, w, size, maxLines, bold).rows;
        if (draw) {
            java.awt.Shape old = g.getClip();
            g.clipRect(x, base - size - 3, w, maxLines * (size + 6) + 6);
            for (int row = 0; row < rows.size(); row++) {
                int xx = x;
                int yy = base + row * (size + 6);
                for (Glyph ch : rows.get(row)) {
                    g.setFont(glyphFont(ch.value, size, bold || ch.style.isBold(), ch.style.isItalic()));
                    g.setColor(ch.style.getColor());
                    Color colour = ch.style.getColor();
                    if (colour.getRed() * 0.2126 + colour.getGreen() * 0.7152
                        + colour.getBlue() * 0.0722 > 215) {
                        java.awt.font.GlyphVector vector = g.getFont().createGlyphVector(
                            g.getFontRenderContext(), ch.value);
                        java.awt.Shape shape = vector.getOutline((float) xx, (float) yy);
                        g.setColor(new Color(85, 103, 126));
                        g.setStroke(new BasicStroke(1.4f));
                        g.draw(shape);
                        g.setColor(ch.style.getColor());
                    }
                    g.drawString(ch.value, xx, yy);
                    if (ch.style.isUnderline()) g.drawLine(xx, yy + 2, xx + ch.width, yy + 2);
                    if (ch.style.isStrike()) g.drawLine(xx, yy - size / 3, xx + ch.width, yy - size / 3);
                    xx += ch.width;
                }
            }
            g.setClip(old);
        }
        return rows.size();
    }

    private static void text(Graphics2D g, String t, int x, int y, int size, boolean bold, Color c) {
        g.setFont(fontStatic(size, bold, false));
        g.setColor(c);
        g.drawString(t, x, y);
    }

    private void center(Graphics2D g, String t, int y, int size, boolean bold) {
        g.setFont(font(size, bold, false));
        g.setColor(MUTED);
        String safe = t.length() > 90 ? t.substring(0, 90) : t;
        g.drawString(safe, (WIDTH - g.getFontMetrics().stringWidth(safe)) / 2, y);
    }

    private Font glyphFont(String text, int size, boolean bold, boolean italic) {
        return agent.spigot.manager.FontManager.fontFor(text, family,
            (bold ? Font.BOLD : 0) | (italic ? Font.ITALIC : 0), size);
    }

    private Font font(int size, boolean bold, boolean italic) {
        return agent.spigot.manager.FontManager.font(family,
            (bold ? Font.BOLD : 0) | (italic ? Font.ITALIC : 0), size);
    }

    private static Font fontStatic(int size, boolean bold, boolean italic) {
        return new Font(Font.SANS_SERIF, (bold ? Font.BOLD : 0) | (italic ? Font.ITALIC : 0), size);
    }

    private void card(Graphics2D g, Box b, Color fill) {
        RoundRectangle2D.Float r = new RoundRectangle2D.Float(b.x, b.y, b.w, b.h, 18f, 18f);
        g.setPaint(new GradientPaint(b.x, b.y, fill, b.x + b.w, b.y + b.h,
            new Color(226, 239, 253, fill.getAlpha())));
        g.fill(r);
        g.setColor(BORDER);
        g.setStroke(new BasicStroke(1f));
        g.draw(r);
    }

    private void clipped(Graphics2D g, Box b, Runnable action) {
        java.awt.Shape old = g.getClip();
        g.clipRect(b.x, b.y, b.w, b.h);
        try {
            action.run();
        } finally {
            g.setClip(old);
        }
    }
}
