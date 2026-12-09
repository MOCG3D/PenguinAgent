package agent.spigot.inventory;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import org.bukkit.Material;
import org.bukkit.block.banner.Pattern;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BannerMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;

/**
 * 同一种材质按物品组件显示不同图标：旗帜按图案层实时合成，单附魔的附魔书换成对应附魔的图标。
 *
 * 移植自薄荷喵（MintCat）的 BannerIconCompositor 与 BukkitItemVariantTextureHints。
 * 插件按 Spigot 1.16.5 API 编译、运行在 1.18～26.x，读取旗帜图案键时按新到旧逐个反射尝试。
 */
public final class ItemVariantIcons {
    private static final String BANNER_ROOT = "inventory/faithful32x/runtime-composites/banner";
    private static final String BOOK_ROOT =
        "inventory/faithful32x/overrides/items/variants/minecraft/enchanted_book";
    /** 原版最多渲染 16 层图案，多出的层（命令加的）忽略。 */
    private static final int MAX_LAYERS = 16;
    private static final int CACHE_LIMIT = 256;

    /** 原版 DyeColor 的贴图漫反射色，客户端用它给旗帜各层染色。 */
    private static final Map<String, Integer> DYE_RGB = new HashMap<>();
    static {
        DYE_RGB.put("white", 0xF9FFFE); DYE_RGB.put("orange", 0xF9801D);
        DYE_RGB.put("magenta", 0xC74EBD); DYE_RGB.put("light_blue", 0x3AB3DA);
        DYE_RGB.put("yellow", 0xFED83D); DYE_RGB.put("lime", 0x80C71F);
        DYE_RGB.put("pink", 0xF38BAA); DYE_RGB.put("gray", 0x474F52);
        DYE_RGB.put("light_gray", 0x9D9D97); DYE_RGB.put("cyan", 0x169C9C);
        DYE_RGB.put("purple", 0x8932B8); DYE_RGB.put("blue", 0x3C44AA);
        DYE_RGB.put("brown", 0x835432); DYE_RGB.put("green", 0x5E7C16);
        DYE_RGB.put("red", 0xB02E26); DYE_RGB.put("black", 0x1D1D21);
    }

    /** 1.20.5 之前 PatternType 是枚举，名字与现在的图案键不完全一致。 */
    private static final Map<String, String> LEGACY_PATTERN_NAMES = new HashMap<>();
    static {
        LEGACY_PATTERN_NAMES.put("stripe_small", "small_stripes");
        LEGACY_PATTERN_NAMES.put("diagonal_left_mirror", "diagonal_up_left");
        LEGACY_PATTERN_NAMES.put("diagonal_right_mirror", "diagonal_up_right");
        LEGACY_PATTERN_NAMES.put("circle_middle", "circle");
        LEGACY_PATTERN_NAMES.put("rhombus_middle", "rhombus");
        LEGACY_PATTERN_NAMES.put("half_vertical_mirror", "half_vertical_right");
        LEGACY_PATTERN_NAMES.put("half_horizontal_mirror", "half_horizontal_bottom");
    }

    private static final ConcurrentHashMap<String, Optional<BufferedImage>> TEXTURES = new ConcurrentHashMap<>();
    private static final Map<String, BufferedImage> BANNER_CACHE =
        Collections.synchronizedMap(new LinkedHashMap<String, BufferedImage>(64, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, BufferedImage> eldest) {
                return size() > CACHE_LIMIT;
            }
        });

    private ItemVariantIcons() { }

    /** 返回该物品的变体图标；不是旗帜/附魔书，或没有对应素材时返回 null，交回常规查找。 */
    public static BufferedImage resolve(ItemStack item) {
        try {
            if (item.getType() == Material.ENCHANTED_BOOK) return enchantedBook(item);
            String name = item.getType().name();
            if (name.endsWith("_BANNER") && !name.endsWith("_WALL_BANNER")) return banner(item);
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void clearCache() {
        synchronized (BANNER_CACHE) { BANNER_CACHE.clear(); }
        TEXTURES.clear();
    }

    // ---------------------------------------------------------------- 附魔书

    /** 与附加包的组件选择规则一致：只有恰好一种存储附魔、且等级在原版范围内才换图标。 */
    private static BufferedImage enchantedBook(ItemStack item) {
        if (!(item.getItemMeta() instanceof EnchantmentStorageMeta)) return null;
        EnchantmentStorageMeta meta = (EnchantmentStorageMeta) item.getItemMeta();
        Map<org.bukkit.enchantments.Enchantment, Integer> stored = meta.getStoredEnchants();
        if (stored.size() != 1) return null;
        Map.Entry<org.bukkit.enchantments.Enchantment, Integer> entry = stored.entrySet().iterator().next();
        String key = enchantmentKey(entry.getKey());
        if (key == null) return null;
        String fileName = enchantedBookFile(key, entry.getValue());
        if (fileName == null) return null;
        return texture(BOOK_ROOT + "/" + fileName + ".png");
    }

    /** 原 KT internal fun → public static（跨包自检调用）。 */
    public static String enchantedBookFile(String rawKey, int level) {
        String key = rawKey.trim().toLowerCase(Locale.ROOT);
        int maxLevel = bookMaxLevel(key);
        if (level < 1 || level > maxLevel) return null;
        String fileName;
        switch (key) {
            case "minecraft:binding_curse": fileName = "curse_of_binding"; break;
            case "minecraft:vanishing_curse": fileName = "curse_of_vanishing"; break;
            default:
                fileName = key.startsWith("minecraft:") ? key.substring("minecraft:".length()) : key;
                break;
        }
        if (maxLevel > 1) fileName += level;
        return fileName;
    }

    private static String enchantmentKey(org.bukkit.enchantments.Enchantment enchantment) {
        try {
            return enchantment.getKey().toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int bookMaxLevel(String key) {
        switch (key) {
            case "minecraft:aqua_affinity": case "minecraft:binding_curse": case "minecraft:channeling":
            case "minecraft:flame": case "minecraft:infinity": case "minecraft:mending":
            case "minecraft:multishot": case "minecraft:silk_touch": case "minecraft:vanishing_curse":
                return 1;
            case "minecraft:fire_aspect": case "minecraft:frost_walker": case "minecraft:knockback":
            case "minecraft:punch":
                return 2;
            case "minecraft:depth_strider": case "minecraft:fortune": case "minecraft:looting":
            case "minecraft:loyalty": case "minecraft:luck_of_the_sea": case "minecraft:lunge":
            case "minecraft:lure": case "minecraft:quick_charge": case "minecraft:respiration":
            case "minecraft:riptide": case "minecraft:soul_speed": case "minecraft:sweeping_edge":
            case "minecraft:swift_sneak": case "minecraft:thorns": case "minecraft:unbreaking":
            case "minecraft:wind_burst":
                return 3;
            case "minecraft:blast_protection": case "minecraft:breach": case "minecraft:feather_falling":
            case "minecraft:fire_protection": case "minecraft:piercing": case "minecraft:projectile_protection":
            case "minecraft:protection":
                return 4;
            case "minecraft:bane_of_arthropods": case "minecraft:density": case "minecraft:efficiency":
            case "minecraft:impaling": case "minecraft:power": case "minecraft:sharpness":
            case "minecraft:smite":
                return 5;
            default: return 0;
        }
    }

    // ---------------------------------------------------------------- 旗帜

    private static BufferedImage banner(ItemStack item) {
        String typeName = item.getType().name().toLowerCase(Locale.ROOT);
        String baseColor = typeName.endsWith("_banner") ? typeName.substring(0, typeName.length() - 7) : typeName;
        if (!DYE_RGB.containsKey(baseColor)) return null;
        List<String[]> layers = new java.util.ArrayList<>();
        if (item.getItemMeta() instanceof BannerMeta) {
            BannerMeta meta = (BannerMeta) item.getItemMeta();
            List<Pattern> patterns;
            try {
                patterns = meta.getPatterns();
            } catch (Throwable ignored) {
                patterns = java.util.Collections.emptyList();
            }
            int count = 0;
            for (Pattern pattern : patterns) {
                if (count >= MAX_LAYERS) break;
                String[] layer = layer(pattern);
                if (layer != null) layers.add(layer);
                count++;
            }
        }
        return composeBanner(baseColor, layers);
    }

    /** {patternKey, color}，无效返回 null。 */
    private static String[] layer(Pattern pattern) {
        try {
            String color = pattern.getColor().name().toLowerCase(Locale.ROOT);
            String key = patternKey(pattern.getPattern());
            if (key == null) return null;
            if (DYE_RGB.containsKey(color)) return new String[]{key, color};
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 图案键（不带命名空间）：注册表 getKey（新版推荐）→ Keyed.getKey（1.20.5 起，已标记待删除）→
     * 1.20.5 之前的枚举名。反射只走公开的 org.bukkit.Registry 接口，避免访问实现类的非公开方法。
     */
    private static String patternKey(Object type) {
        try {
            Class<?> registryType = Class.forName("org.bukkit.Registry");
            Object registry = registryType.getField("BANNER_PATTERN").get(null);
            for (java.lang.reflect.Method method : registryType.getMethods()) {
                if (method.getName().equals("getKey") && method.getParameterCount() == 1) {
                    Object key = method.invoke(registry, type);
                    if (key != null) {
                        String path = vanillaPath(key.toString());
                        if (path != null) return path;
                    }
                }
            }
        } catch (Throwable ignored) { }
        if (!(type instanceof Enum<?>)) {
            try {
                if (type instanceof org.bukkit.Keyed) {
                    String path = vanillaPath(((org.bukkit.Keyed) type).getKey().toString());
                    if (path != null) return path;
                }
            } catch (Throwable ignored) { }
        }
        if (type instanceof Enum<?>) {
            String name = ((Enum<?>) type).name().toLowerCase(Locale.ROOT);
            return LEGACY_PATTERN_NAMES.containsKey(name) ? LEGACY_PATTERN_NAMES.get(name) : name;
        }
        return null;
    }

    /** 只接受原版命名空间；数据包自定义图案没有内置贴图，跳过该层。 */
    private static String vanillaPath(String key) {
        String normalized = key.trim().toLowerCase(Locale.ROOT);
        if (!normalized.startsWith("minecraft:")) return null;
        String path = normalized.substring("minecraft:".length());
        if (!path.matches("[a-z0-9_]+") || path.equals("banner_base")) return null;
        return path;
    }

    private static BufferedImage composeBanner(String baseColor, List<String[]> layers) {
        StringBuilder cacheKey = new StringBuilder(baseColor);
        for (String[] layer : layers) {
            cacheKey.append('|').append(layer[0]).append('=').append(layer[1]);
        }
        String key = cacheKey.toString();
        synchronized (BANNER_CACHE) {
            BufferedImage cached = BANNER_CACHE.get(key);
            if (cached != null) return cached;
        }
        BufferedImage cloth = texture(BANNER_ROOT + "/banner_base.png");
        if (cloth == null) return null;
        BufferedImage basePattern = texture(BANNER_ROOT + "/base.png");
        if (basePattern == null) return null;
        if (cloth.getWidth() != cloth.getHeight() || cloth.getWidth() % 64 != 0) return null;
        int s = cloth.getWidth() / 64;

        // 原版 64×64 旗帜贴图里正面的 UV（按贴图分辨率放大）：旗面、横杆、旗杆。
        BufferedImage flag = crop(cloth, 1 * s, 1 * s, 20 * s, 40 * s);
        Graphics2D flagGraphics = flag.createGraphics();
        try {
            flagGraphics.setComposite(AlphaComposite.SrcOver);
            flagGraphics.drawImage(tint(crop(basePattern, 1 * s, 1 * s, 20 * s, 40 * s),
                DYE_RGB.get(baseColor)), 0, 0, null);
            for (String[] layer : layers) {
                BufferedImage patternTexture = texture(BANNER_ROOT + "/" + layer[0] + ".png");
                if (patternTexture == null) continue;
                if (patternTexture.getWidth() != cloth.getWidth()
                    || patternTexture.getHeight() != cloth.getHeight()) continue;
                flagGraphics.drawImage(tint(crop(patternTexture, 1 * s, 1 * s, 20 * s, 40 * s),
                    DYE_RGB.get(layer[1])), 0, 0, null);
            }
        } finally {
            flagGraphics.dispose();
        }
        BufferedImage result = new BufferedImage(48 * s, 48 * s, BufferedImage.TYPE_INT_ARGB);
        Graphics2D resultGraphics = result.createGraphics();
        try {
            resultGraphics.setComposite(AlphaComposite.SrcOver);
            resultGraphics.drawImage(crop(cloth, 46 * s, 2 * s, 2 * s, 42 * s), 23 * s, 6 * s, null);
            resultGraphics.drawImage(crop(cloth, 2 * s, 44 * s, 20 * s, 2 * s), 14 * s, 4 * s, null);
            resultGraphics.drawImage(flag, 14 * s, 6 * s, null);
        } finally {
            resultGraphics.dispose();
        }
        synchronized (BANNER_CACHE) { BANNER_CACHE.put(key, result); }
        return result;
    }

    // ---------------------------------------------------------------- 工具

    private static BufferedImage texture(String path) {
        return TEXTURES.computeIfAbsent(path, p -> {
            try (java.io.InputStream in = ItemVariantIcons.class.getClassLoader().getResourceAsStream(p)) {
                return in != null ? Optional.ofNullable(ImageIO.read(in)) : Optional.empty();
            } catch (Throwable ignored) {
                return Optional.empty();
            }
        }).orElse(null);
    }

    private static BufferedImage crop(BufferedImage source, int x, int y, int width, int height) {
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int row = 0; row < height; row++) {
            for (int column = 0; column < width; column++) {
                result.setRGB(column, row, source.getRGB(x + column, y + row));
            }
        }
        return result;
    }

    private static BufferedImage tint(BufferedImage source, int rgb) {
        int red = (rgb >>> 16) & 0xFF;
        int green = (rgb >>> 8) & 0xFF;
        int blue = rgb & 0xFF;
        BufferedImage result = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < source.getHeight(); y++) {
            for (int x = 0; x < source.getWidth(); x++) {
                int argb = source.getRGB(x, y);
                int alpha = argb >>> 24;
                if (alpha == 0) continue;
                int r = ((argb >>> 16) & 0xFF) * red / 255;
                int g = ((argb >>> 8) & 0xFF) * green / 255;
                int b = (argb & 0xFF) * blue / 255;
                result.setRGB(x, y, (alpha << 24) | (r << 16) | (g << 8) | b);
            }
        }
        return result;
    }
}
