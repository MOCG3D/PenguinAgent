package agent.render;

import java.awt.image.BufferedImage;
import java.util.Locale;
import java.util.regex.Pattern;

/** 验证后的本地皮肤像素 + 不可变的内容派生缓存键（原 KT data class）。 */
public final class PlayerSkin {
    private static final Pattern SAFE_KEY = Pattern.compile("[a-z0-9._\\-]{1,128}");

    public final BufferedImage image;
    public final String cacheKey;
    public final String source;
    public final boolean slim;

    public PlayerSkin(BufferedImage image, String cacheKey, String source, boolean slim) {
        if (image.getWidth() != 64 || (image.getHeight() != 64 && image.getHeight() != 32)) {
            throw new IllegalArgumentException("Minecraft 皮肤必须是 64x64 或 64x32");
        }
        this.image = image;
        this.cacheKey = cacheKey == null ? "" : cacheKey;
        this.source = source == null ? "" : source;
        this.slim = slim;
    }

    public BufferedImage getImage() { return image; }
    public String getCacheKey() { return cacheKey; }
    public String getSource() { return source; }
    public boolean getSlim() { return slim; }
    public boolean isSlim() { return slim; }

    /** 规范化并校验缓存键。 */
    public static String safeKey(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (!SAFE_KEY.matcher(normalized).matches()) {
            throw new IllegalArgumentException("不安全的缓存键");
        }
        return normalized;
    }
}
