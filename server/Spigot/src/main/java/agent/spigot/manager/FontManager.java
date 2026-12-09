package agent.spigot.manager;

import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Shared font cascade. Parsing/registering fonts is worker-only; rendering chooses a face per grapheme（原 KT object）。 */
public final class FontManager {
    public static final String BUNDLED_FAMILY = "HuHo CJK";
    private static volatile List<Font> faces = new ArrayList<>();
    private static volatile boolean ready = false;
    private static volatile boolean stopped = false;
    private static volatile CompletableFuture<Boolean> warming;
    private static ExecutorService executor;
    private static final Map<String, Font> derived = new ConcurrentHashMap<>();
    private static final Map<String, Font> glyphs = new ConcurrentHashMap<>();

    private FontManager() { }

    private static boolean primaryThread() {
        try {
            return org.bukkit.Bukkit.getServer() != null && FoliaScheduler.isTickThread();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static synchronized CompletableFuture<Boolean> initializeAsync(File dataFolder,
                                                                          Consumer<String> logInfo,
                                                                          Consumer<String> logWarning) {
        if (warming != null && !warming.isDone()) return warming;
        stopped = false;
        if (executor == null || executor.isShutdown()) {
            executor = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "HuHoBot-Fonts");
                thread.setDaemon(true);
                return thread;
            });
        }
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        warming = future;
        executor.execute(() -> {
            try {
                initialize(dataFolder, logInfo, logWarning);
                future.complete(ready);
            } catch (Throwable e) {
                future.completeExceptionally(e);
            }
        });
        return future;
    }

    public static CompletableFuture<Boolean> initializeAsync(File dataFolder) {
        return initializeAsync(dataFolder, msg -> { }, msg -> { });
    }

    public static void initialize(File dataFolder, Consumer<String> logInfo, Consumer<String> logWarning) {
        if (primaryThread()) {
            initializeAsync(dataFolder, logInfo, logWarning);
            return;
        }
        try {
            agent.spigot.scripting.ModuleDownloads.applyPending(dataFolder,
                message -> { if (!stopped) logWarning.accept(message); });
        } catch (Throwable ignored) { }
        List<Font> loaded = new ArrayList<>();
        for (String name : BundledFonts.getNames()) {
            if (stopped || Thread.currentThread().isInterrupted()) return;
            try (InputStream ignored = BundledFonts.open(name)) {
                if (ignored == null) continue;
                try (InputStream input = ignored) {
                    remember(Font.createFont(Font.TRUETYPE_FONT, input), loaded);
                }
            } catch (Throwable e) {
                if (!stopped) logWarning.accept("字体 " + name + " 未就绪，保留其它回退字体: " + e.getMessage());
            }
        }
        // Only explicitly installed local font modules are loaded; startup never initiates a network request.
        File[] fontFiles = new File(dataFolder, "fonts").listFiles();
        if (fontFiles != null) {
            List<File> candidates = new ArrayList<>();
            for (File file : fontFiles) {
                String lower = file.getName().toLowerCase();
                if (file.isFile() && (lower.endsWith(".ttf") || lower.endsWith(".otf") || lower.endsWith(".ttc"))) {
                    candidates.add(file);
                }
            }
            candidates.sort(Comparator.comparing(File::getName));
            int limit = Math.min(candidates.size(), 24);
            for (int i = 0; i < limit; i++) {
                File file = candidates.get(i);
                if (stopped || Thread.currentThread().isInterrupted()) return;
                try {
                    if (file.length() > 48L * 1024 * 1024) continue;
                    List<Font> fonts;
                    try {
                        Font[] created = (Font[]) Font.class.getMethod("createFonts", File.class)
                            .invoke(null, file);
                        fonts = new ArrayList<>(Arrays.asList(created));
                    } catch (Throwable ignored) {
                        fonts = List.of(Font.createFont(Font.TRUETYPE_FONT, file));
                    }
                    for (Font font : fonts) remember(font, loaded);
                } catch (Throwable e) {
                    if (!stopped) logWarning.accept("本地字体 " + file.getName()
                        + " 加载失败，使用回退字体: " + e.getMessage());
                }
            }
        }
        if (stopped) return;
        List<Font> distinct = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (Font font : loaded) {
            if (seen.add(font.getFamily(Locale.ROOT))) distinct.add(font);
        }
        faces = distinct;
        ready = faces.stream().anyMatch(font -> font.getFamily(Locale.ROOT).equals(BUNDLED_FAMILY));
        derived.clear();
        glyphs.clear();
        logInfo.accept("字体后台准备完成：" + faces.size()
            + " 个字体，中文/日韩/拉丁/符号/单色 Emoji 分字素回退");
    }

    private static void remember(Font font, List<Font> loaded) {
        GraphicsEnvironment.getLocalGraphicsEnvironment().registerFont(font);
        loaded.add(font);
    }

    private static void awaitWorkerFonts() {
        if (!ready && !primaryThread()) {
            try { if (warming != null) warming.get(30, TimeUnit.SECONDS); } catch (Throwable ignored) { }
        }
    }

    public static boolean isBundledReady() { return ready; }

    public static String chooseFont(String configured) {
        awaitWorkerFonts();
        String trimmed = configured != null ? configured.trim() : "";
        if (!trimmed.isEmpty()) return trimmed;
        return ready ? BUNDLED_FAMILY : Font.SANS_SERIF;
    }

    public static Font font(String family, int style, int size) {
        awaitWorkerFonts();
        int sz = Math.min(Math.max(size, 1), 200);
        Font base = null;
        if (family != null && !family.isBlank() && !family.equals(Font.SANS_SERIF)
            && !"WenQuanYi Micro Hei".equals(family)) {
            for (Font face : faces) {
                if (face.getFamily(Locale.ROOT).equalsIgnoreCase(family)) { base = face; break; }
            }
        } else if (!faces.isEmpty()) {
            base = faces.get(0);
        }
        String key = (base != null ? base.getFamily(Locale.ROOT) : family) + "|" + style + "|" + sz;
        Font cached = derived.get(key);
        if (cached != null) return cached;
        Font created = base != null
            ? base.deriveFont(style, (float) sz)
            : new Font(family != null && !family.isBlank() ? family : Font.SANS_SERIF, style, sz);
        derived.put(key, created);
        return created;
    }

    /** Variation selectors/ZWJ are formatting codepoints, not missing visible glyphs. */
    private static boolean supports(Font font, String text) {
        return text.codePoints().allMatch(cp ->
            cp == 0x200d || (cp >= 0xfe00 && cp <= 0xfe0f)
                || (cp >= 0xe0100 && cp <= 0xe01ef) || font.canDisplay(cp));
    }

    public static Font fontFor(String text, String family, int style, int size) {
        String key = family + "|" + style + "|" + size + "|" + text;
        Font cached = glyphs.get(key);
        if (cached != null) return cached;
        Font base = font(family, style, size);
        boolean emoji = text.codePoints().anyMatch(cp -> cp >= 0x1f000 || cp == 0xfe0f);
        List<Font> candidates = faces;
        if (emoji) {
            candidates = new ArrayList<>(faces);
            candidates.sort(Comparator.comparingInt(font ->
                font.getFamily(Locale.ROOT).contains("Emoji") ? 0 : 1));
        }
        Font chosen;
        if (supports(base, text) && !emoji) {
            chosen = base;
        } else {
            chosen = null;
            for (Font candidate : candidates) {
                if (supports(candidate, text)) {
                    chosen = candidate.deriveFont(style, (float) size);
                    break;
                }
            }
            if (chosen == null && supports(base, text)) chosen = base;
            if (chosen == null) chosen = new Font("Dialog", style, size);
        }
        if (glyphs.size() > 8192) glyphs.clear();
        glyphs.put(key, chosen);
        return chosen;
    }

    public static synchronized void shutdown() {
        stopped = true;
        if (warming != null) warming.cancel(true);
        if (executor != null) executor.shutdownNow();
    }
}
