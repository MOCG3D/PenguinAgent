package agent.spigot.onlinelist;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * 有界 LRU 皮肤头像缓存；并发下载皮肤后裁出 Minecraft 头部与帽子层。
 */
public class AvatarCache {
    private static final int ICON_SIZE = 128;

    private final Executor downloadExecutor;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final int cacheCapacity;
    private final boolean enabled;
    /** 内置默认头像（Steve / Alex），网络或皮肤不可用时兜底。 */
    private final List<BufferedImage> defaultHeads;
    private final SkinSources provider;
    private final Function<String, byte[]> fetcher;
    private final Map<String, BufferedImage> cache;
    private final ConcurrentHashMap<String, Long> failed = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CompletableFuture<byte[]>> inflight = new ConcurrentHashMap<>();

    public AvatarCache(Executor downloadExecutor, int connectTimeoutMs, int readTimeoutMs,
                       int cacheCapacity, boolean enabled, List<BufferedImage> defaultHeads,
                       List<Map<String, String>> sources, Function<String, byte[]> fetcher) {
        this.downloadExecutor = downloadExecutor;
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
        this.cacheCapacity = cacheCapacity;
        this.enabled = enabled;
        this.defaultHeads = defaultHeads != null ? defaultHeads : Collections.emptyList();
        this.fetcher = fetcher;
        this.provider = new SkinSources(sources, connectTimeoutMs, readTimeoutMs);
        this.cache = Collections.synchronizedMap(new LinkedHashMap<String, BufferedImage>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, BufferedImage> eldest) {
                return size() > cacheCapacity;
            }
        });
    }

    public AvatarCache(Executor downloadExecutor, int connectTimeoutMs, int readTimeoutMs,
                       int cacheCapacity, boolean enabled) {
        this(downloadExecutor, connectTimeoutMs, readTimeoutMs, cacheCapacity, enabled,
            Collections.emptyList(), SkinSources.Companion.defaults(), null);
    }

    public AvatarCache(Executor downloadExecutor, int connectTimeoutMs, int readTimeoutMs,
                       int cacheCapacity, boolean enabled, List<BufferedImage> defaultHeads) {
        this(downloadExecutor, connectTimeoutMs, readTimeoutMs, cacheCapacity, enabled,
            defaultHeads, SkinSources.Companion.defaults(), null);
    }

    public void close() { provider.close(); }

    /**
     * 并发下载所有玩家的皮肤，返回 uuid → 头像图的映射。
     * 不成功的玩家（无皮肤 / 下载失败）不在结果中，渲染时走回退占位。
     */
    public Map<String, BufferedImage> loadAll(List<OnlineListPlayer> players) {
        Map<String, BufferedImage> result = new LinkedHashMap<>();
        List<CompletableFuture<Map.Entry<String, BufferedImage>>> futures = new java.util.ArrayList<>();
        for (OnlineListPlayer player : players) {
            // 有 skinUrl（皮肤图）或 headUrl（头像直链）才下载；否则用内置默认头像
            if (enabled) {
                OnlineListPlayer p = player;
                futures.add(CompletableFuture.supplyAsync(
                    () -> new java.util.AbstractMap.SimpleEntry<>(p.getUuid(), load(p)),
                    downloadExecutor));
            }
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
        for (CompletableFuture<Map.Entry<String, BufferedImage>> future : futures) {
            try {
                Map.Entry<String, BufferedImage> entry =
                    future.get(Math.max(1L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                if (entry.getValue() != null) result.put(entry.getKey(), entry.getValue());
            } catch (Throwable error) {
                future.cancel(true); // 单条失败/超时跳过，不阻塞整张图片
            }
        }
        return result;
    }

    private BufferedImage load(OnlineListPlayer player) {
        String key = player.getUuid() + ":" + (player.getSkinUrl() != null ? player.getSkinUrl() : "")
            + ":" + player.getHeadUrl();
        BufferedImage cached = cache.get(key);
        if (cached != null) return cached;
        Long failedAt = failed.get(key);
        if (Thread.currentThread().isInterrupted()
            || (failedAt != null && failedAt > System.currentTimeMillis())) return null;
        BufferedImage exact = skin(player.getSkinUrl());
        if (exact == null) {
            try {
                exact = skin(SkinResolver.pluginTexture(
                    java.util.UUID.fromString(player.getUuid()), player.getName()));
            } catch (Throwable ignored) { }
        }
        BufferedImage fromSites = null;
        if (exact == null) {
            fromSites = findFromSites(player);
        }
        BufferedImage headUrlResult = null;
        if (exact == null && fromSites == null && player.getHeadUrl() != null && !player.getHeadUrl().isEmpty()) {
            headUrlResult = download(player.getHeadUrl());
        }
        BufferedImage result = exact != null ? exact
            : fromSites != null ? fromSites
            : headUrlResult;
        if (result != null) cache.put(key, result);
        else failed.put(key, System.currentTimeMillis() + 60000L);
        if (failed.size() > 1000) {
            failed.entrySet().removeIf(entry -> entry.getValue() < System.currentTimeMillis());
        }
        return result;
    }

    /** find 返回 Pair(first=图, second=是否已是头像)；false 时需裁头。 */
    private BufferedImage findFromSites(OnlineListPlayer player) {
        kotlin.jvm.functions.Function1<String, byte[]> callback = fetcher != null
            ? url -> fetcher.apply(url)
            : url -> provider.fetchUrl(url, 4 * 1024 * 1024);
        kotlin.Pair<BufferedImage, Boolean> pair = provider.find(player, callback);
        if (pair == null) return null;
        return Boolean.TRUE.equals(pair.getSecond()) ? pair.getFirst() : cropHead(pair.getFirst());
    }

    private BufferedImage skin(String url) {
        if (url == null || url.trim().isEmpty()) return null;
        BufferedImage image = download(url);
        if (image == null || image.getWidth() < 64 || image.getWidth() % 64 != 0) return null;
        return cropHead(image);
    }

    /** 内置默认头像（Steve/Alex 按 uuid 哈希选择），保证任何情况都有头像。 */
    public BufferedImage defaultHead(OnlineListPlayer player) {
        if (defaultHeads.isEmpty()) return new BufferedImage(ICON_SIZE, ICON_SIZE, BufferedImage.TYPE_INT_ARGB);
        int index = (int) ((player.getUuid().hashCode() & 0x7fffffffL)
            % defaultHeads.size());
        return defaultHeads.get(index);
    }

    /** 某玩家最终展示的头像（永不为 null：失败时返回内置默认）。 */
    public BufferedImage headFor(OnlineListPlayer player, Map<String, BufferedImage> downloaded) {
        BufferedImage downloadedHead = downloaded.get(player.getUuid());
        return downloadedHead != null ? downloadedHead : defaultHead(player);
    }

    private BufferedImage download(String url) {
        byte[] cached = SkinDiskCache.get(url);
        if (cached != null) {
            BufferedImage image = SkinSources.Companion.image(cached);
            if (image != null) return image;
        }
        CompletableFuture<byte[]> future = inflight.computeIfAbsent(url, key -> {
            CompletableFuture<byte[]> target = new CompletableFuture<>();
            CompletableFuture.runAsync(() -> {
                try {
                    target.complete(fetcher != null ? fetcher.apply(key)
                        : provider.fetchUrl(key, 4 * 1024 * 1024));
                } catch (Throwable error) {
                    target.completeExceptionally(error);
                } finally {
                    inflight.remove(key);
                }
            });
            return target;
        });
        byte[] bytes;
        try {
            bytes = future.get(8, TimeUnit.SECONDS);
        } catch (Throwable ignored) {
            return null;
        }
        if (bytes == null) return null;
        SkinDiskCache.put(url, bytes);
        return SkinSources.Companion.image(bytes);
    }

    /**
     * 裁出 Minecraft 皮肤的头部（含帽子层），输出 128×128 图标。
     */
    public BufferedImage cropHead(BufferedImage skin) {
        BufferedImage icon = new BufferedImage(ICON_SIZE, ICON_SIZE, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = icon.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            int unit = skin.getWidth() / 64;
            graphics.drawImage(skin, 0, 0, ICON_SIZE, ICON_SIZE,
                8 * unit, 8 * unit, 16 * unit, 16 * unit, null);
            if (skin.getWidth() >= 64) {
                graphics.setComposite(AlphaComposite.SrcOver);
                graphics.drawImage(skin, 0, 0, ICON_SIZE, ICON_SIZE,
                    40 * unit, 8 * unit, 48 * unit, 16 * unit, null);
            }
        } finally {
            graphics.dispose();
        }
        return icon;
    }
}
