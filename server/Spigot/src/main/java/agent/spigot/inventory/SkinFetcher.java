package agent.spigot.inventory;

import agent.render.PlayerSkin;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/**
 * 从服务端已有的皮肤资料获取贴图；没有可用资料时由渲染器使用内置皮肤。
 */
public final class SkinFetcher {
    private static final int MAX_SKIN_BYTES = 1024 * 1024;
    private static final long FAILURE_CACHE_TTL_MS = 60_000L;
    private static final Pattern SLIM_MODEL = Pattern.compile("\"model\"\\s*:\\s*\"slim\"");

    private static final class Cached {
        final PlayerSkin skin;
        final long at;
        Cached(PlayerSkin skin, long at) { this.skin = skin; this.at = at; }
    }

    private static final Map<String, Cached> SKIN_CACHE = java.util.Collections
        .synchronizedMap(new LinkedHashMap<String, Cached>(16, 0.75f, true));
    private static final ConcurrentHashMap<String, Long> FAILURE_CACHE = new ConcurrentHashMap<>();
    private static volatile agent.spigot.onlinelist.SkinSources provider =
        new agent.spigot.onlinelist.SkinSources();
    private static volatile boolean networkEnabled = true;
    private static volatile int cacheCapacity = 200;
    private static volatile List<Object> configuration;
    private static final AtomicLong EPOCH = new AtomicLong();

    /** SkinsRestorer 可用性：null=未检测, true=可用, false=不可用 */
    private static volatile Boolean srAvailable;
    private static volatile Object srApi;

    private SkinFetcher() { }

    /** Shares configured sources, SSRF checks and timeouts with online-list lookup; no network here. */
    public static synchronized void configure(List<Map<String, String>> sources, int timeoutMs,
                                              boolean enabled, int capacity) {
        List<Object> signature = java.util.Arrays.asList(sources, timeoutMs, enabled, capacity);
        if (signature.equals(configuration)) return;
        agent.spigot.onlinelist.SkinSources old = provider;
        provider = new agent.spigot.onlinelist.SkinSources(sources, timeoutMs, timeoutMs);
        networkEnabled = enabled;
        cacheCapacity = Math.min(Math.max(capacity, 8), 1024);
        configuration = signature;
        EPOCH.incrementAndGet();
        SKIN_CACHE.clear();
        FAILURE_CACHE.clear();
        old.close();
    }

    public static synchronized void close() {
        EPOCH.incrementAndGet();
        provider.close();
        SKIN_CACHE.clear();
        FAILURE_CACHE.clear();
        configuration = null;
    }

    public static PlayerSkin fetchSkin(String playerName, UUID uuid, ServerSkinProfile serverProfile) {
        if (!networkEnabled) return null;
        long generation = EPOCH.get();
        String key = playerName.toLowerCase(Locale.ROOT) + "|" + uuid + "|"
            + (serverProfile != null && serverProfile.getTextureUrl() != null
                ? serverProfile.getTextureUrl() : "");
        long now = System.currentTimeMillis();
        Cached cached = SKIN_CACHE.get(key);
        if (cached != null && now - cached.at < 300_000L) return cached.skin;
        Long failedAt = FAILURE_CACHE.get(key);
        if (failedAt != null && now - failedAt < FAILURE_CACHE_TTL_MS) return null;

        PlayerSkin skin = null;
        try {
            if (serverProfile != null) {
                skin = fetchFromServerProfile(serverProfile);
            }
            if (skin == null && uuid != null) {
                String address = agent.spigot.onlinelist.SkinResolver.pluginTexture(uuid, playerName);
                if (address != null) {
                    BufferedImage image = downloadImage(address);
                    if (image != null) {
                        skin = new PlayerSkin(image, sha256(address), "SERVER_PLUGIN", false);
                    }
                }
            }
            if (skin == null) {
                skin = fetchViaSkinsRestorer(playerName, uuid);
            }
            if (skin == null) {
                String resolvedUuid = uuid != null ? uuid.toString()
                    : UUID.nameUUIDFromBytes(("OfflinePlayer:" + playerName).getBytes(StandardCharsets.UTF_8)).toString();
                agent.spigot.onlinelist.OnlineListPlayer lookup = new agent.spigot.onlinelist.OnlineListPlayer(
                    playerName, resolvedUuid,
                    serverProfile != null ? serverProfile.getTextureUrl() : null, false);
                agent.spigot.onlinelist.SkinSources.FullSkin full =
                    provider.findFullSkin(lookup, address -> provider.fetchUrl(address, 4 * 1024 * 1024));
                if (full != null) {
                    skin = new PlayerSkin(full.getImage(), sha256(full.getAddress()),
                        "SHARED_SKIN_SOURCES", full.getSlim());
                }
            }
        } catch (Exception ignored) {
            skin = null;
        }

        if (generation != EPOCH.get()) return null;
        if (skin != null) {
            // Content-derived keys also invalidate cached heads/models when a provider updates the same URL.
            byte[] bytes;
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                ImageIO.write(skin.getImage(), "png", out);
                bytes = out.toByteArray();
            } catch (Exception ignored) {
                bytes = new byte[0];
            }
            String contentKey = sha256(bytes.length > 0
                ? java.util.Base64.getEncoder().encodeToString(bytes) : String.valueOf(skin.getImage().hashCode()));
            PlayerSkin result = new PlayerSkin(skin.getImage(), contentKey, skin.getSource(), skin.getSlim());
            synchronized (SKIN_CACHE) {
                SKIN_CACHE.put(key, new Cached(result, now));
                while (SKIN_CACHE.size() > cacheCapacity) {
                    String eldest = SKIN_CACHE.keySet().iterator().next();
                    SKIN_CACHE.remove(eldest);
                }
            }
            FAILURE_CACHE.remove(key);
            return result;
        }
        FAILURE_CACHE.put(key, now);
        if (FAILURE_CACHE.size() > 2048) {
            FAILURE_CACHE.entrySet().removeIf(entry -> now - entry.getValue() > FAILURE_CACHE_TTL_MS);
            if (FAILURE_CACHE.size() > 2048) FAILURE_CACHE.clear();
        }
        return null;
    }

    /** 兼容 KT 默认参数调用（uuid/profile 均可空）。 */
    public static PlayerSkin fetchSkin(String playerName) {
        return fetchSkin(playerName, null, null);
    }

    public static PlayerSkin fetchSkin(String playerName, UUID uuid) {
        return fetchSkin(playerName, uuid, null);
    }

    private static PlayerSkin fetchFromServerProfile(ServerSkinProfile profile) {
        BufferedImage image = downloadImage(profile.getTextureUrl());
        if (image == null) return null;
        return new PlayerSkin(image, PlayerSkin.safeKey(sha256(profile.getTextureUrl())),
            "SERVER_PROFILE", profile.getSlim());
    }

    // ==================== SkinsRestorer (纯反射) ====================

    private static PlayerSkin fetchViaSkinsRestorer(String playerName, UUID uuid) {
        if (Boolean.FALSE.equals(srAvailable)) return null;
        try {
            if (srApi == null) {
                // SkinsRestorerProvider.get()
                Class<?> providerClass = Class.forName("net.skinsrestorer.api.SkinsRestorerProvider");
                srApi = providerClass.getMethod("get").invoke(null);
                srAvailable = true;
            }
            Object api = srApi;
            if (api == null) return null;

            // api.getPlayerStorage().getSkinForPlayer(uuid, name)
            Object storage = api.getClass().getMethod("getPlayerStorage").invoke(api);

            Object skinProperty;
            if (uuid != null) {
                java.lang.reflect.Method method = storage.getClass()
                    .getMethod("getSkinForPlayer", UUID.class, String.class);
                Object optional = method.invoke(storage, uuid, playerName);
                if (!(optional instanceof Optional)) return null;
                skinProperty = ((Optional<?>) optional).orElse(null);
            } else {
                java.lang.reflect.Method method = storage.getClass()
                    .getMethod("getSkinForPlayer", String.class);
                Object optional = method.invoke(storage, playerName);
                if (!(optional instanceof Optional)) return null;
                skinProperty = ((Optional<?>) optional).orElse(null);
            }
            if (skinProperty == null) return null;

            Class<?> propertyUtilsClass = Class.forName("net.skinsrestorer.api.PropertyUtils");
            String textureUrl = (String) propertyUtilsClass
                .getMethod("getSkinTextureUrl", skinProperty.getClass())
                .invoke(null, skinProperty);
            if (textureUrl == null) return null;

            // 下载皮肤
            BufferedImage image = downloadImage(textureUrl);
            if (image == null) return null;

            boolean isSlim = false;
            try {
                Object value = skinProperty.getClass().getMethod("getValue").invoke(skinProperty);
                if (value instanceof String) {
                    isSlim = SLIM_MODEL.matcher((String) value).find();
                }
            } catch (Exception ignored) { }

            String cacheKey = PlayerSkin.safeKey(uuid != null
                ? uuid.toString().replace("-", "") : sha256(playerName));
            return new PlayerSkin(image, cacheKey, "SKINSRESTORER", isSlim);
        } catch (NoClassDefFoundError ignored) {
            srAvailable = false;
            return null;
        } catch (ClassNotFoundException ignored) {
            srAvailable = false;
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    // ==================== 公共下载 ====================

    private static BufferedImage downloadImage(String address) {
        byte[] cached = agent.spigot.onlinelist.SkinDiskCache.get(address);
        if (cached != null) {
            BufferedImage image = agent.spigot.onlinelist.SkinSources.Companion.image(cached);
            if (image != null) {
                BufferedImage normalised = agent.spigot.onlinelist.SkinSources.Companion.normaliseFullSkin(image);
                if (normalised != null) return normalised;
            }
        }
        byte[] bytes = provider.fetchUrl(address, MAX_SKIN_BYTES);
        if (bytes == null) return null;
        agent.spigot.onlinelist.SkinDiskCache.put(address, bytes);
        BufferedImage image = agent.spigot.onlinelist.SkinSources.Companion.image(bytes);
        return image != null ? agent.spigot.onlinelist.SkinSources.Companion.normaliseFullSkin(image) : null;
    }

    private static String sha256(String value) {
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "digest-error";
        }
    }
}
