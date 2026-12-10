package agent.spigot.inventory;

import agent.render.DefaultPlayerSkinProvider;
import agent.render.PlayerSkin;
import agent.render.EquipmentAssetResolver;
import agent.render.PlayerModelRenderer;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * Agent 内置背包渲染管线。
 *
 * Faithful 只负责物品纹理；背景、圆角遮罩、格子卡片和人物预览均由程序独立合成。
 * 用户壁纸始终位于最底层，不会影响物品格子和人物模型的可读性。
 */
public final class InventoryRenderer {
    private static final String RESOURCE_ROOT = "inventory/faithful32x";
    private static final long MAX_BACKGROUND_BYTES = 16L * 1024L * 1024L;
    private static final long MAX_BACKGROUND_PIXELS = 32L * 1024L * 1024L;

    private static final int INVENTORY_WIDTH = 1359;
    private static final int INVENTORY_HEIGHT = 1017;
    private static final int SLOT_SIZE = 104;
    private static final int ITEM_SIZE = 96;
    private static final int STORAGE_X = 151;
    private static final int STORAGE_Y = 485;
    private static final int STORAGE_STEP_X = 119;
    private static final int STORAGE_STEP_Y = 114;
    private static final int HOTBAR_Y = 861;
    private static final int PREVIEW_X = 537;
    private static final int PREVIEW_Y = 80;
    private static final int PREVIEW_WIDTH = 272;
    private static final int PREVIEW_HEIGHT = 373;

    private static final int ENDER_WIDTH = 1620;
    private static final int ENDER_HEIGHT = 694;
    private static final int ENDER_SLOT_SIZE = 128;
    private static final int ENDER_ITEM_SIZE = 112;
    private static final int ENDER_X = 175;
    private static final int ENDER_Y = 138;
    private static final int ENDER_STEP_X = 143;
    private static final int ENDER_STEP_Y = 149;

    private static final Map<String, Rectangle> ARMOR_POSITIONS = new HashMap<>();
    static {
        ARMOR_POSITIONS.put("head", new Rectangle(399, 143, SLOT_SIZE, SLOT_SIZE));
        ARMOR_POSITIONS.put("chest", new Rectangle(399, 286, SLOT_SIZE, SLOT_SIZE));
        ARMOR_POSITIONS.put("legs", new Rectangle(844, 143, SLOT_SIZE, SLOT_SIZE));
        ARMOR_POSITIONS.put("feet", new Rectangle(844, 286, SLOT_SIZE, SLOT_SIZE));
    }
    private static final Rectangle OFFHAND_POSITION = new Rectangle(210, 221, SLOT_SIZE, SLOT_SIZE);

    private static final Color CARD_FILL = new Color(244, 247, 249, 42);
    private static final Color PLAYER_FILL = new Color(244, 247, 249, 48);
    private static final Color CARD_EDGE = new Color(255, 255, 255, 78);
    private static final Color CARD_INNER_EDGE = new Color(35, 51, 64, 26);

    private static final Logger LOGGER = Logger.getLogger("InventoryRenderer");

    private static volatile BufferedImage inventoryBackground;
    private static volatile BufferedImage enderChestBackground;
    private static volatile List<Object> backgroundSignature;
    public static final java.util.concurrent.atomic.AtomicInteger BACKGROUND_PREPARATIONS =
        new java.util.concurrent.atomic.AtomicInteger();

    private static final ConcurrentHashMap<String, BufferedImage> TEXTURE_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, BufferedImage> PLAYER_HEAD_CACHE = new ConcurrentHashMap<>();
    private static volatile BufferedImage fallbackTexture;
    private static volatile PlayerModelRenderer playerModelRenderer;
    private static volatile EquipmentAssetResolver equipmentAssets;

    private static final ConcurrentHashMap<String, String> MANAGEMENT_ICONS = new ConcurrentHashMap<>();
    /** 服主自定义纹理目录：data/inventory-textures；init 时赋值。 */
    private static volatile File customTextureDir;
    /** 自定义纹理缓存（文件以最后修改时间参与缓存键，改图即时生效）。 */
    private static final ConcurrentHashMap<String, long[]> CUSTOM_TEXTURE_STAMPS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, BufferedImage> CUSTOM_TEXTURE_CACHE = new ConcurrentHashMap<>();
    /** 材质包缓存：包名 → 贴图键 → 图。键形如 minecraft:diamond_sword 或 diamond_sword。 */
    private static volatile Map<String, BufferedImage> packTextures;
    private static volatile long packStamp = -1;
    private static volatile String selectedPack = "";
    /** 外部变量解析器（如 PlaceholderAPI）；由平台在启动时注入，null = 无。 */
    public static volatile java.util.function.BiFunction<String, String, String> externalVariableResolver;

    private InventoryRenderer() { }

    /** 统一走 FontManager：内置字体优先，无系统中文时也能正确渲染（issue #37）。 */
    private static String uiFontFamily() {
        return agent.spigot.manager.FontManager.chooseFont("");
    }

    /**
     * 需要生物群系染色的贴图（键为资源文件名，不含扩展名，值为 0xRRGGBB）。
     */
    private static final Map<String, Integer> TEXTURE_TINTS = new HashMap<>();
    private static final Map<String, Integer> GENERATED_ICON_TINTS = new HashMap<>();
    static {
        TEXTURE_TINTS.put("grass_block_top", 0x91BD59);
        TEXTURE_TINTS.put("oak_leaves", 0x77AB2F);
        TEXTURE_TINTS.put("jungle_leaves", 0x77AB2F);
        TEXTURE_TINTS.put("acacia_leaves", 0x77AB2F);
        TEXTURE_TINTS.put("dark_oak_leaves", 0x77AB2F);
        TEXTURE_TINTS.put("mangrove_leaves", 0x77AB2F);
        TEXTURE_TINTS.put("birch_leaves", 0x80A755);
        TEXTURE_TINTS.put("spruce_leaves", 0x619961);
        TEXTURE_TINTS.put("short_grass", 0x91BD59);
        TEXTURE_TINTS.put("fern", 0x91BD59);
        TEXTURE_TINTS.put("tall_grass_top", 0x91BD59);
        TEXTURE_TINTS.put("tall_grass_bottom", 0x91BD59);
        TEXTURE_TINTS.put("large_fern_top", 0x91BD59);
        TEXTURE_TINTS.put("large_fern_bottom", 0x91BD59);
        TEXTURE_TINTS.put("vine", 0x77AB2F);
        TEXTURE_TINTS.put("lily_pad", 0x71C35C);
        GENERATED_ICON_TINTS.put("short_grass", 0x91BD59);
        GENERATED_ICON_TINTS.put("fern", 0x91BD59);
        GENERATED_ICON_TINTS.put("tall_grass", 0x91BD59);
        GENERATED_ICON_TINTS.put("large_fern", 0x91BD59);
        GENERATED_ICON_TINTS.put("vine", 0x77AB2F);
        GENERATED_ICON_TINTS.put("lily_pad", 0x71C35C);
    }

    private static final Map<String, String> ENCHANT_CN = new HashMap<>();
    static {
        ENCHANT_CN.put("protection", "保护"); ENCHANT_CN.put("fire_protection", "火焰保护");
        ENCHANT_CN.put("feather_falling", "摔落保护"); ENCHANT_CN.put("blast_protection", "爆炸保护");
        ENCHANT_CN.put("projectile_protection", "弹射物保护"); ENCHANT_CN.put("respiration", "水下呼吸");
        ENCHANT_CN.put("aqua_affinity", "水下速掘"); ENCHANT_CN.put("thorns", "荆棘");
        ENCHANT_CN.put("depth_strider", "深海探索者"); ENCHANT_CN.put("frost_walker", "冰霜行者");
        ENCHANT_CN.put("soul_speed", "灵魂疾行"); ENCHANT_CN.put("swift_sneak", "迅捷潜行");
        ENCHANT_CN.put("sharpness", "锋利"); ENCHANT_CN.put("smite", "亡灵杀手");
        ENCHANT_CN.put("bane_of_arthropods", "节肢杀手"); ENCHANT_CN.put("knockback", "击退");
        ENCHANT_CN.put("fire_aspect", "火焰附加"); ENCHANT_CN.put("looting", "抢夺");
        ENCHANT_CN.put("sweeping", "横扫之刃"); ENCHANT_CN.put("efficiency", "效率");
        ENCHANT_CN.put("silk_touch", "精准采集"); ENCHANT_CN.put("unbreaking", "耐久");
        ENCHANT_CN.put("fortune", "时运"); ENCHANT_CN.put("power", "力量");
        ENCHANT_CN.put("punch", "冲击"); ENCHANT_CN.put("flame", "火矢");
        ENCHANT_CN.put("infinity", "无限"); ENCHANT_CN.put("luck_of_the_sea", "海之眷顾");
        ENCHANT_CN.put("lure", "饵钓"); ENCHANT_CN.put("loyalty", "忠诚");
        ENCHANT_CN.put("impaling", "穿刺"); ENCHANT_CN.put("riptide", "激流");
        ENCHANT_CN.put("channeling", "引雷"); ENCHANT_CN.put("multishot", "多重射击");
        ENCHANT_CN.put("quick_charge", "快速装填"); ENCHANT_CN.put("piercing", "穿透");
        ENCHANT_CN.put("mending", "经验修补"); ENCHANT_CN.put("vanishing_curse", "绑定诅咒");
        ENCHANT_CN.put("binding_curse", "消失诅咒");
    }

    private static final Map<Character, Color> MC_PALETTE = new HashMap<>();
    static {
        MC_PALETTE.put('0', new Color(0x00, 0x00, 0x00)); MC_PALETTE.put('1', new Color(0x00, 0x00, 0xAA));
        MC_PALETTE.put('2', new Color(0x00, 0xAA, 0x00)); MC_PALETTE.put('3', new Color(0x00, 0xAA, 0xAA));
        MC_PALETTE.put('4', new Color(0xAA, 0x00, 0x00)); MC_PALETTE.put('5', new Color(0xAA, 0x00, 0xAA));
        MC_PALETTE.put('6', new Color(0xFF, 0xAA, 0x00)); MC_PALETTE.put('7', new Color(0xAA, 0xAA, 0xAA));
        MC_PALETTE.put('8', new Color(0x55, 0x55, 0x55)); MC_PALETTE.put('9', new Color(0x55, 0x55, 0xFF));
        MC_PALETTE.put('a', new Color(0x55, 0xFF, 0x55)); MC_PALETTE.put('b', new Color(0x55, 0xFF, 0xFF));
        MC_PALETTE.put('c', new Color(0xFF, 0x55, 0x55)); MC_PALETTE.put('d', new Color(0xFF, 0x55, 0xFF));
        MC_PALETTE.put('e', new Color(0xFF, 0xFF, 0x55)); MC_PALETTE.put('f', new Color(0xFF, 0xFF, 0xFF));
    }

    private static final Map<String, Character> NAMED_MC_COLORS = new HashMap<>();
    static {
        NAMED_MC_COLORS.put("black", '0'); NAMED_MC_COLORS.put("dark_blue", '1');
        NAMED_MC_COLORS.put("dark_green", '2'); NAMED_MC_COLORS.put("dark_aqua", '3');
        NAMED_MC_COLORS.put("dark_red", '4'); NAMED_MC_COLORS.put("dark_purple", '5');
        NAMED_MC_COLORS.put("gold", '6'); NAMED_MC_COLORS.put("gray", '7');
        NAMED_MC_COLORS.put("dark_gray", '8'); NAMED_MC_COLORS.put("blue", '9');
        NAMED_MC_COLORS.put("green", 'a'); NAMED_MC_COLORS.put("aqua", 'b');
        NAMED_MC_COLORS.put("red", 'c'); NAMED_MC_COLORS.put("light_purple", 'd');
        NAMED_MC_COLORS.put("yellow", 'e'); NAMED_MC_COLORS.put("white", 'f');
    }

    /** 初始化默认壁纸或用户壁纸，并预先合成所有强制遮罩。 */
    /** 背景准备计数（测试/诊断用：重复 init 命中签名缓存时不增长）。 */
    public static final java.util.concurrent.atomic.AtomicInteger backgroundPreparations =
        new java.util.concurrent.atomic.AtomicInteger();

    public static synchronized void init(File dataFolder, boolean customEnabled, String inventoryFile,
                                         String enderChestFile, String fit, String texturePack) {
        List<Object> signature = new ArrayList<>();
        signature.add(dataFolder.getAbsolutePath());
        signature.add(customEnabled);
        signature.add(fit != null ? fit.trim().toLowerCase() : "");
        if (customEnabled) {
            for (String name : new String[]{inventoryFile, enderChestFile}) {
                File file = new File(new File(dataFolder, "inventory/backgrounds"),
                    name != null ? name : "");
                signature.add(name);
                signature.add(file.lastModified());
                signature.add(file.length());
            }
        }
        List<Object> immutable = java.util.Collections.unmodifiableList(signature);
        if (immutable.equals(backgroundSignature) && inventoryBackground != null
            && enderChestBackground != null) return;
        backgroundPreparations.incrementAndGet();
        if (System.getProperty("java.awt.headless") == null) {
            System.setProperty("java.awt.headless", "true");
        }
        customTextureDir = new File(dataFolder, "inventory-textures");
        selectedPack = texturePack != null ? texturePack : "";
        packStamp = -1;
        packTextures = null;
        TEXTURE_CACHE.clear();
        CUSTOM_TEXTURE_CACHE.clear();
        CUSTOM_TEXTURE_STAMPS.clear();
        PLAYER_HEAD_CACHE.clear();
        ItemVariantIcons.clearCache();
        fallbackTexture = loadResource(RESOURCE_ROOT + "/fallback/unknown.png");

        String normalizedFit = fit != null && (fit.trim().equalsIgnoreCase("cover")
            || fit.trim().equalsIgnoreCase("stretch")) ? fit.trim().toLowerCase() : null;
        if (normalizedFit == null) {
            LOGGER.warning("inventory.render.custom-background.fit 只能是 cover 或 stretch，已使用 cover");
            normalizedFit = "cover";
        }
        BufferedImage defaultInventory = loadResource(RESOURCE_ROOT + "/default-wallpaper.png");
        if (defaultInventory == null) defaultInventory = solidWallpaper();

        BufferedImage inventoryWallpaper = defaultInventory;
        BufferedImage enderWallpaper = defaultInventory;
        if (customEnabled) {
            File directory = new File(dataFolder, "inventory/backgrounds");
            if (!directory.exists() && !directory.mkdirs()) {
                LOGGER.warning("无法创建自定义背包底图目录: " + directory.getAbsolutePath());
            }
            BufferedImage customInventory = loadCustomWallpaper(directory,
                inventoryFile != null ? inventoryFile : "inventory.png");
            inventoryWallpaper = customInventory != null ? customInventory : defaultInventory;
            if (enderChestFile == null || enderChestFile.trim().isEmpty()) {
                enderWallpaper = inventoryWallpaper;
            } else {
                BufferedImage customEnder = loadCustomWallpaper(directory, enderChestFile);
                enderWallpaper = customEnder != null ? customEnder : defaultInventory;
            }
        }

        inventoryBackground = composeInventoryBackground(inventoryWallpaper, normalizedFit);
        enderChestBackground = composeEnderChestBackground(enderWallpaper, normalizedFit);
        backgroundSignature = immutable;
        BACKGROUND_PREPARATIONS.incrementAndGet();
    }

    public static byte[] render(InventorySnapshot snapshot) {
        BufferedImage background = inventoryBackground;
        if (background == null) return null;
        BufferedImage canvas = copyImage(background);
        Graphics2D graphics = canvas.createGraphics();
        try {
            configureItemGraphics(graphics);
            drawPlayerPreview(graphics, snapshot);

            List<ItemStack> armor = snapshot.getArmor();
            drawSlot(graphics, armor.size() > 0 ? armor.get(0) : null, ARMOR_POSITIONS.get("head"), ITEM_SIZE);
            drawSlot(graphics, armor.size() > 1 ? armor.get(1) : null, ARMOR_POSITIONS.get("chest"), ITEM_SIZE);
            drawSlot(graphics, armor.size() > 2 ? armor.get(2) : null, ARMOR_POSITIONS.get("legs"), ITEM_SIZE);
            drawSlot(graphics, armor.size() > 3 ? armor.get(3) : null, ARMOR_POSITIONS.get("feet"), ITEM_SIZE);
            drawSlot(graphics, snapshot.getOffhand(), OFFHAND_POSITION, ITEM_SIZE);

            List<ItemStack> storage = snapshot.getStorage();
            for (int index = 9; index < 36; index++) {
                int normalized = index - 9;
                Rectangle bounds = new Rectangle(
                    STORAGE_X + normalized % 9 * STORAGE_STEP_X,
                    STORAGE_Y + normalized / 9 * STORAGE_STEP_Y,
                    SLOT_SIZE, SLOT_SIZE);
                drawSlot(graphics, index < storage.size() ? storage.get(index) : null, bounds, ITEM_SIZE);
            }
            for (int index = 0; index < 9; index++) {
                Rectangle bounds = new Rectangle(STORAGE_X + index * STORAGE_STEP_X, HOTBAR_Y,
                    SLOT_SIZE, SLOT_SIZE);
                drawSlot(graphics, index < storage.size() ? storage.get(index) : null, bounds, ITEM_SIZE);
            }
        } finally {
            graphics.dispose();
        }
        return encode(canvas);
    }

    /** 读取潜影盒与收纳袋内的物品；其它物品返回空列表。 */
    private static List<ItemStack> containerContents(org.bukkit.inventory.meta.ItemMeta meta) {
        if (meta == null) return new ArrayList<>();
        try {
            if (meta instanceof org.bukkit.inventory.meta.BlockStateMeta) {
                org.bukkit.block.BlockState state = ((org.bukkit.inventory.meta.BlockStateMeta) meta).getBlockState();
                if (state instanceof org.bukkit.block.ShulkerBox) {
                    List<ItemStack> out = new ArrayList<>();
                    for (ItemStack item : ((org.bukkit.block.ShulkerBox) state).getInventory().getContents()) {
                        if (item != null && !item.getType().isAir()) out.add(item);
                    }
                    return out;
                }
            }
            // 收纳袋在较新版本才有 BundleMeta，用反射兼容旧 API。
            for (java.lang.reflect.Method method : meta.getClass().getMethods()) {
                if (method.getName().equals("isBundle") && method.getParameterCount() == 0) {
                    Object isBundle = method.invoke(meta);
                    if (Boolean.TRUE.equals(isBundle)) {
                        List<ItemStack> out = new ArrayList<>();
                        for (java.lang.reflect.Method getItems : meta.getClass().getMethods()) {
                            if (getItems.getName().equals("getItems") && getItems.getParameterCount() == 0) {
                                Object items = getItems.invoke(meta);
                                if (items instanceof Object[]) {
                                    for (Object item : (Object[]) items) {
                                        if (item instanceof ItemStack
                                            && !((ItemStack) item).getType().isAir()) {
                                            out.add((ItemStack) item);
                                        }
                                    }
                                }
                                break;
                            }
                        }
                        return out;
                    }
                    break;
                }
            }
            return new ArrayList<>();
        } catch (Throwable ignored) {
            return new ArrayList<>();
        }
    }

    private static String roman(int level) {
        switch (level) {
            case 1: return "I"; case 2: return "II"; case 3: return "III";
            case 4: return "IV"; case 5: return "V"; case 6: return "VI";
            case 7: return "VII"; case 8: return "VIII"; case 9: return "IX"; case 10: return "X";
            default: return String.valueOf(level);
        }
    }

    private static String durabilityText(ItemStack item) {
        int max = item.getType().getMaxDurability();
        if (max <= 0) return "无";
        int damage = 0;
        if (item.getItemMeta() instanceof org.bukkit.inventory.meta.Damageable) {
            damage = ((org.bukkit.inventory.meta.Damageable) item.getItemMeta()).getDamage();
        }
        return (max - damage) + "/" + max;
    }

    public static byte[] renderSingleItem(InventorySnapshot snapshot, ItemStack item, int slot, boolean enderChest) {
        if (item.getType().isAir() || item.getAmount() <= 0) return null;
        BufferedImage image = new BufferedImage(960, 620, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setPaint(new GradientPaint(0f, 0f, new Color(244, 249, 253), 960f, 620f, new Color(233, 240, 252)));
            g.fillRect(0, 0, 960, 620);
            g.setColor(new Color(38, 54, 76));
            g.setFont(agent.spigot.manager.FontManager.font(uiFontFamily(), Font.BOLD, 30));
            g.drawString(enderChest ? "末影箱槽位 " + slot : "背包槽位 " + slot, 44, 54);
            BufferedImage texture = getTexture(item);
            if (texture == null) texture = fallbackTexture;
            if (texture != null) {
                g.drawImage(texture, 54, 104, 240, 240, null);
                if (!item.getEnchantments().isEmpty()) {
                    g.setColor(new Color(154, 111, 255, 190));
                    g.setStroke(new BasicStroke(6f));
                    g.drawRoundRect(54, 104, 240, 240, 24, 24);
                }
            }
            g.setColor(new Color(38, 54, 76));
            g.setFont(agent.spigot.manager.FontManager.font(uiFontFamily(), Font.BOLD, 28));
            org.bukkit.inventory.meta.ItemMeta meta = item.getItemMeta();
            String name = meta != null && meta.hasDisplayName() && meta.getDisplayName() != null
                ? meta.getDisplayName()
                : item.getType().name().toLowerCase().replace('_', ' ');
            // 名称与 lore 保留 Minecraft 颜色（§ 码/§x 十六进制/新版 JSON 组件），并展开变量
            boolean offlinePlayer = Bukkit.getPlayerExact(snapshot.getPlayerName()) == null;
            drawColored(g, expandVariables(flattenComponent(name), snapshot, offlinePlayer),
                350, 136, agent.spigot.manager.FontManager.font(uiFontFamily(), Font.BOLD, 28),
                new Color(38, 54, 76));
            g.setFont(agent.spigot.manager.FontManager.font(uiFontFamily(), Font.PLAIN, 22));
            g.setColor(new Color(38, 54, 76));
            g.drawString("数量：" + item.getAmount() + "    耐久：" + durabilityText(item), 350, 178);
            int y = 222;
            if (meta != null && meta.getLore() != null) {
                List<String> lore = meta.getLore();
                int limit = Math.min(8, lore.size());
                for (int i = 0; i < limit; i++) {
                    String line = expandVariables(flattenComponent(lore.get(i)), snapshot, offlinePlayer);
                    drawColored(g, line.length() > 60 ? line.substring(0, 60) : line, 350, y,
                        agent.spigot.manager.FontManager.font(uiFontFamily(), Font.PLAIN, 22),
                        new Color(58, 74, 96));
                    y += 28;
                }
            }
            if (meta != null && meta.hasEnchants()) {
                y += 8;
                g.drawString("附魔：", 350, y);
                y += 28;
                int count = 0;
                for (Map.Entry<org.bukkit.enchantments.Enchantment, Integer> entry
                        : meta.getEnchants().entrySet()) {
                    if (count >= 8) break;
                    String key = entry.getKey().getKey().getKey();
                    String label = ENCHANT_CN.containsKey(key) ? ENCHANT_CN.get(key) : key;
                    g.drawString("• " + label + " " + roman(entry.getValue()), 370, y);
                    y += 26;
                    count++;
                }
            }
            List<ItemStack> contents = containerContents(meta);
            if (!contents.isEmpty()) {
                y += 6;
                g.drawString("内容物（" + contents.size() + " 件）：", 350, y);
                y += 26;
                int limit = Math.min(6, contents.size());
                for (int i = 0; i < limit; i++) {
                    ItemStack inside = contents.get(i);
                    String insideName = inside.getItemMeta() != null && inside.getItemMeta().hasDisplayName()
                        ? inside.getItemMeta().getDisplayName()
                        : inside.getType().name().toLowerCase().replace('_', ' ');
                    String cleaned = insideName.replaceAll("§.", "");
                    g.drawString("• " + (cleaned.length() > 24 ? cleaned.substring(0, 24) : cleaned)
                        + " ×" + inside.getAmount(), 370, Math.min(590, y));
                    y += 24;
                }
                if (contents.size() > 6) {
                    g.drawString("… 还有 " + (contents.size() - 6) + " 件", 370, Math.min(590, y));
                }
            }
            int damage = meta instanceof org.bukkit.inventory.meta.Damageable
                ? ((org.bukkit.inventory.meta.Damageable) meta).getDamage() : 0;
            if (item.getType().getMaxDurability() > 0) {
                g.drawString("耐久：" + (item.getType().getMaxDurability() - damage) + "/"
                    + item.getType().getMaxDurability(), 350, Math.min(570, y + 8));
            }
        } finally {
            g.dispose();
        }
        return encode(image);
    }

    public static byte[] renderEnderChest(InventorySnapshot snapshot) {
        BufferedImage background = enderChestBackground;
        if (background == null) return null;
        BufferedImage canvas = copyImage(background);
        Graphics2D graphics = canvas.createGraphics();
        try {
            configureItemGraphics(graphics);
            List<ItemStack> contents = snapshot.getEnderChest();
            for (int index = 0; index < 27; index++) {
                Rectangle bounds = new Rectangle(
                    ENDER_X + index % 9 * ENDER_STEP_X,
                    ENDER_Y + index / 9 * ENDER_STEP_Y,
                    ENDER_SLOT_SIZE, ENDER_SLOT_SIZE);
                drawSlot(graphics, index < contents.size() ? contents.get(index) : null, bounds, ENDER_ITEM_SIZE);
            }
        } finally {
            graphics.dispose();
        }
        return encode(canvas);
    }

    private static void drawPlayerPreview(Graphics2D graphics, InventorySnapshot snapshot) {
        PlayerSkin skin = SkinFetcher.fetchSkin(snapshot.getPlayerName(), snapshot.getPlayerUuid(),
            snapshot.getSkinProfile());
        if (skin == null) {
            skin = DefaultPlayerSkinProvider.defaultSkin(snapshot.getPlayerUuid(), Bukkit.getBukkitVersion());
        }
        if (playerModelRenderer == null) {
            synchronized (InventoryRenderer.class) {
                if (playerModelRenderer == null) playerModelRenderer = new PlayerModelRenderer(PREVIEW_WIDTH, PREVIEW_HEIGHT);
                if (equipmentAssets == null) equipmentAssets = new EquipmentAssetResolver();
            }
        }
        try {
            graphics.drawImage(playerModelRenderer.render(skin, snapshot.getArmorVisuals(), equipmentAssets),
                PREVIEW_X, PREVIEW_Y, null);
        } catch (Exception error) {
            LOGGER.log(Level.WARNING, "盔甲模型渲染失败，改用普通模型: " + snapshot.getPlayerName(), error);
            graphics.drawImage(playerModelRenderer.render(skin), PREVIEW_X, PREVIEW_Y, null);
        }
    }

    private static void drawSlot(Graphics2D graphics, ItemStack item, Rectangle bounds, int itemSize) {
        if (item == null || item.getType().isAir() || item.getAmount() <= 0) return;
        BufferedImage texture = getTexture(item);
        if (texture == null) texture = fallbackTexture;
        if (texture == null) return;
        int itemX = bounds.x + (bounds.width - itemSize) / 2;
        int itemY = bounds.y + (bounds.height - itemSize) / 2;
        graphics.setComposite(AlphaComposite.SrcOver);
        graphics.drawImage(texture, itemX, itemY, itemSize, itemSize, null);

        if (!item.getEnchantments().isEmpty()) {
            graphics.setColor(new Color(130, 95, 255, 150));
            graphics.setStroke(new BasicStroke(3f));
            graphics.drawRoundRect(itemX + 1, itemY + 1, itemSize - 2, itemSize - 2, 8, 8);
        }
        if (item.getAmount() > 1) drawAmount(graphics, bounds, item.getAmount());
        int maxDamage = item.getType().getMaxDurability();
        int damage = item.getItemMeta() instanceof org.bukkit.inventory.meta.Damageable
            ? ((org.bukkit.inventory.meta.Damageable) item.getItemMeta()).getDamage() : 0;
        if (maxDamage > 0 && damage > 0) drawDurability(graphics, bounds, maxDamage, damage);
    }

    private static void drawAmount(Graphics2D graphics, Rectangle bounds, int amount) {
        String text = String.valueOf(amount);
        graphics.setFont(agent.spigot.manager.FontManager.font(uiFontFamily(), Font.BOLD, 26));
        java.awt.FontMetrics metrics = graphics.getFontMetrics();
        int x = bounds.x + bounds.width - 4 - metrics.stringWidth(text);
        int y = bounds.y + bounds.height - 4;
        graphics.setColor(new Color(0, 0, 0, 210));
        graphics.drawString(text, x + 2, y + 2);
        graphics.setColor(Color.WHITE);
        graphics.drawString(text, x, y);
    }

    private static void drawDurability(Graphics2D graphics, Rectangle bounds, int maxDamage, int damage) {
        double remaining = Math.min(Math.max(1.0 - (double) damage / (double) maxDamage, 0.0), 1.0);
        int x = bounds.x + 12;
        int y = bounds.y + 96;
        int width = 80;
        graphics.setColor(new Color(18, 18, 18, 230));
        graphics.fillRect(x, y, width, 6);
        graphics.setColor(remaining > 0.5 ? new Color(73, 214, 112) : new Color(238, 177, 47));
        graphics.fillRect(x, y, (int) (width * remaining), 6);
    }

    /** Native bundled icons only; management queries do not download arbitrary head textures. */
    public static String managementIcon(ItemStack item) {
        try {
            String key = item.getType().getKey().toString();
            String cached = MANAGEMENT_ICONS.get(key);
            if (cached != null) return cached;
            BufferedImage image = loadTexture(item.getType());
            if (image == null) return null;
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            ImageIO.write(image, "png", bytes);
            String value = "data:image/png;base64,"
                + java.util.Base64.getEncoder().encodeToString(bytes.toByteArray());
            if (MANAGEMENT_ICONS.size() >= 256) MANAGEMENT_ICONS.clear();
            MANAGEMENT_ICONS.put(key, value);
            return value;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static File texturesDir() {
        File dir = customTextureDir;
        if (dir == null || dir.getParentFile() == null || dir.getParentFile().getParentFile() == null) return null;
        return new File(dir.getParentFile().getParentFile(), "inventory-textures");
    }

    /**
     * 扫描 data/inventory-textures/ 下的材质包：*.zip 直接按资源包结构读取
     * （assets/<命名空间>/textures/{item,block}/<路径>.png），子目录视为已解压的包。
     */
    private static Map<String, BufferedImage> packTexturesFor(String selected) {
        File dir = texturesDir();
        if (dir == null || !dir.isDirectory()) return new HashMap<>();
        File[] children = dir.listFiles();
        long stamp = 0L;
        if (children != null) {
            for (File child : children) stamp = Math.max(stamp, child.lastModified());
        }
        Map<String, BufferedImage> cached = packTextures;
        if (cached != null && stamp == packStamp && selected.equals(selectedPack)) return cached;
        List<File> zips = new ArrayList<>();
        List<File> folders = new ArrayList<>();
        if (children != null) {
            for (File child : children) {
                if (child.isFile() && (child.getName().endsWith(".zip") || child.getName().endsWith(".jar"))) {
                    zips.add(child);
                } else if (child.isDirectory()) folders.add(child);
            }
        }
        zips.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        folders.sort((a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        List<File> chosenZips = new ArrayList<>();
        List<File> chosenFolders = new ArrayList<>();
        boolean filter = selected != null && !selected.trim().isEmpty();
        for (File zip : zips) {
            if (!filter || zip.getName().equalsIgnoreCase(selected)) chosenZips.add(zip);
        }
        for (File folder : folders) {
            if (!filter || folder.getName().equalsIgnoreCase(selected)) chosenFolders.add(folder);
        }
        Map<String, BufferedImage> map = new HashMap<>();
        java.util.regex.Pattern layout = java.util.regex.Pattern
            .compile("assets/([^/]+)/textures/(?:item|block)/(.+)\\.png$");
        for (File zip : chosenZips) {
            try (ZipFile zf = new ZipFile(zip)) {
                java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zf.entries();
                while (entries.hasMoreElements()) {
                    java.util.zip.ZipEntry entry = entries.nextElement();
                    if (entry.isDirectory()) continue;
                    java.util.regex.Matcher matcher = layout.matcher(entry.getName());
                    if (!matcher.find()) continue;
                    try (InputStream in = zf.getInputStream(entry)) {
                        putPackTexture(map, matcher.group(1) + ":"
                            + matcher.group(2).replaceAll("\\.png$", ""), in);
                    }
                }
            } catch (Throwable ignored) { }
        }
        for (File folder : chosenFolders) {
            List<File> pngs = new ArrayList<>();
            collectPngs(folder, folder, pngs);
            for (File f : pngs) {
                String relative = folder.toPath().relativize(f.toPath()).toString().replace('\\', '/');
                java.util.regex.Matcher matcher = layout.matcher(relative);
                if (!matcher.find()) continue;
                try (InputStream in = new java.io.FileInputStream(f)) {
                    putPackTexture(map, matcher.group(1) + ":"
                        + matcher.group(2).replaceAll("\\.png$", ""), in);
                } catch (Throwable ignored) { }
            }
        }
        packStamp = stamp;
        selectedPack = selected;
        packTextures = map;
        return map;
    }

    private static void collectPngs(File root, File dir, List<File> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory()) collectPngs(root, child, out);
            else if (child.isFile() && child.getName().endsWith(".png")) out.add(child);
        }
    }

    private static void putPackTexture(Map<String, BufferedImage> map, String key, InputStream in) {
        try {
            BufferedImage image = ImageIO.read(in);
            if (image != null) map.put(key.toLowerCase(), image);
        } catch (Throwable ignored) { }
    }

    /** 材质包查找：完整键 minecraft:diamond_sword → 短键 diamond_sword。 */
    private static BufferedImage packTexture(Material material) {
        Map<String, BufferedImage> packs = packTexturesFor(selectedPack);
        if (packs.isEmpty()) return null;
        String key = material.getKey().getKey();
        BufferedImage direct = packs.get(key);
        if (direct != null) return direct;
        BufferedImage namespaced = packs.get("minecraft:" + key);
        if (namespaced != null) return namespaced;
        return packs.get(key.contains(":") ? key.substring(key.indexOf(':') + 1) : key);
    }

    /** 读取服主放在 data/inventory-textures/ 里的物品贴图；无则返回 null。 */
    private static BufferedImage loadCustomTexture(Material material) {
        File dir = customTextureDir;
        if (dir == null || !dir.isDirectory()) return null;
        for (String name : new String[]{material.name() + ".png",
            material.name().toLowerCase() + ".png", material.getKey().getKey() + ".png"}) {
            File f = new File(dir, name);
            if (!f.isFile()) continue;
            long stamp = f.lastModified();
            long[] cachedStamp = CUSTOM_TEXTURE_STAMPS.get(name);
            BufferedImage cached = CUSTOM_TEXTURE_CACHE.get(name);
            if (cached != null && cachedStamp != null && cachedStamp.length > 0 && cachedStamp[0] == stamp) {
                return cached;
            }
            BufferedImage image = null;
            try {
                image = ImageIO.read(f);
            } catch (Throwable ignored) { }
            CUSTOM_TEXTURE_CACHE.put(name, image);
            CUSTOM_TEXTURE_STAMPS.put(name, new long[]{stamp});
            return image;
        }
        return null;
    }

    /** 彩色文本绘制：解析 § 颜色与样式码；先展平新版 JSON 组件。 */
    private static int drawColored(Graphics2D g, String text, int x, int y, Font base, Color defaultColor) {
        String flattened = flattenComponent(text);
        return drawLegacyColored(g, flattened, x, y, base, defaultColor);
    }

    /** 新版物品文本组件解析：统一转成 § 段后再走旧式绘制。 */
    private static String flattenComponent(String text) {
        String trimmed = text.trim();
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) return text;
        try {
            Object json = com.alibaba.fastjson.JSON.parse(trimmed);
            StringBuilder sb = new StringBuilder();
            appendComponent(sb, json);
            return sb.toString();
        } catch (Throwable ignored) {
            return text;
        }
    }

    private static void appendComponent(StringBuilder sb, Object node) {
        if (node instanceof com.alibaba.fastjson.JSONArray) {
            for (Object child : (com.alibaba.fastjson.JSONArray) node) appendComponent(sb, child);
        } else if (node instanceof String) {
            sb.append((String) node);
        } else if (node instanceof com.alibaba.fastjson.JSONObject) {
            com.alibaba.fastjson.JSONObject object = (com.alibaba.fastjson.JSONObject) node;
            String colour = object.getString("color");
            if (colour != null) {
                if (colour.startsWith("#") && colour.matches("#[0-9a-fA-F]{6}")) {
                    sb.append("§x");
                    for (char c : colour.substring(1).toLowerCase().toCharArray()) {
                        sb.append('§').append(c);
                    }
                } else if (NAMED_MC_COLORS.containsKey(colour.toLowerCase())) {
                    sb.append('§').append(NAMED_MC_COLORS.get(colour.toLowerCase()));
                }
            }
            Boolean bold = object.getBoolean("bold");
            if (bold != null) sb.append(bold ? "§l" : "§r");
            Boolean italic = object.getBoolean("italic");
            if (italic != null) sb.append(italic ? "§o" : "§r");
            String text = object.getString("text");
            if (text != null) sb.append(text);
            com.alibaba.fastjson.JSONArray extra = object.getJSONArray("extra");
            if (extra != null) {
                for (Object child : extra) appendComponent(sb, child);
            }
        }
    }

    /** 内置变量 + 外部解析器（PAPI 等）。offline=true 时跳过外部解析。 */
    private static String expandVariables(String text, InventorySnapshot snapshot, boolean offline) {
        String out = text
            .replace("{player}", snapshot != null ? snapshot.getPlayerName() : "")
            .replace("{server}", safe(() -> Bukkit.getServer().getName()))
            .replace("{online}", safe(() -> String.valueOf(Bukkit.getOnlinePlayers().size())))
            .replace("{time}", java.time.LocalTime.now().withNano(0).toString());
        if (!offline && externalVariableResolver != null) {
            String resolved = externalVariableResolver.apply(
                snapshot != null ? snapshot.getPlayerName() : "", out);
            if (resolved != null) out = resolved;
        }
        return out;
    }

    private interface SafeCall { String run(); }

    private static String safe(SafeCall call) {
        try {
            return call.run();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static int drawLegacyColored(Graphics2D g, String text, int x, int y, Font base, Color defaultColor) {
        int px = x;
        Color colour = defaultColor;
        boolean bold = false;
        boolean italic = false;
        String family = base.getFamily();
        int i = 0;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '§' && i + 1 < text.length()) {
                char code = Character.toLowerCase(text.charAt(i + 1));
                switch (code) {
                    case 'l': bold = true; break;
                    case 'o': italic = true; break;
                    case 'n': case 'm': break;
                    case 'r': colour = defaultColor; bold = false; italic = false; break;
                    case 'x':
                        if (i + 13 < text.length()) {
                            StringBuilder hex = new StringBuilder();
                            for (int k = 1; k <= 12; k += 2) hex.append(text.charAt(i + 1 + k));
                            boolean valid = true;
                            for (char h : hex.toString().toCharArray()) {
                                if (!Character.isDigit(h) && (h < 'a' || h > 'f') && (h < 'A' || h > 'F')) {
                                    valid = false;
                                    break;
                                }
                            }
                            if (valid) {
                                colour = new Color(Integer.parseInt(hex.toString(), 16));
                                i += 13;
                            }
                        }
                        break;
                    default:
                        if (MC_PALETTE.containsKey(code)) colour = MC_PALETTE.get(code);
                        break;
                }
                i += 2;
                continue;
            }
            int style = Font.PLAIN;
            if (bold) style |= Font.BOLD;
            if (italic) style |= Font.ITALIC;
            g.setFont(new Font(family, style, base.getSize()));
            g.setColor(colour);
            // 逐字符绘制以支持段内换色
            g.drawString(String.valueOf(c), px, y);
            px += g.getFontMetrics().charWidth(c);
            i++;
        }
        return px;
    }

    private static BufferedImage getTexture(ItemStack item) {
        BufferedImage head = dynamicPlayerHead(item);
        if (head != null) return head;
        // 旗帜图案、单附魔附魔书按物品组件取图，不能走下面按材质的缓存。
        BufferedImage variant = ItemVariantIcons.resolve(item);
        if (variant != null) return variant;
        if (item.getType() == Material.LEATHER_HELMET || item.getType() == Material.LEATHER_CHESTPLATE
            || item.getType() == Material.LEATHER_LEGGINGS || item.getType() == Material.LEATHER_BOOTS) {
            int colour = item.getItemMeta() instanceof org.bukkit.inventory.meta.LeatherArmorMeta
                ? ((org.bukkit.inventory.meta.LeatherArmorMeta) item.getItemMeta()).getColor().asRGB()
                : Bukkit.getItemFactory().getDefaultLeatherColor().asRGB();
            if (equipmentAssets == null) {
                synchronized (InventoryRenderer.class) {
                    if (equipmentAssets == null) equipmentAssets = new EquipmentAssetResolver();
                }
            }
            try {
                BufferedImage leather = equipmentAssets.resolveLeatherItemTexture(
                    item.getType().getKey().getKey(), colour);
                if (leather != null) return leather;
            } catch (Throwable error) {
                LOGGER.log(Level.WARNING, "皮革物品贴图渲染失败: " + item.getType(), error);
            }
        }
        String key = item.getType().getKey().toString();
        BufferedImage cached = TEXTURE_CACHE.get(key);
        if (cached != null) return cached;
        // 材质包优先；其次单文件自定义纹理；最后内置渲染
        BufferedImage pack = packTexture(item.getType());
        if (pack != null) {
            BufferedImage existing = TEXTURE_CACHE.putIfAbsent(key, pack);
            return existing != null ? existing : pack;
        }
        BufferedImage custom = null;
        try {
            custom = loadCustomTexture(item.getType());
        } catch (Throwable ignored) { }
        if (custom != null) {
            BufferedImage existing = TEXTURE_CACHE.putIfAbsent(key, custom);
            return existing != null ? existing : custom;
        }
        BufferedImage loaded = loadTexture(item.getType());
        if (loaded == null) loaded = fallbackTexture;
        if (loaded == null) return null;
        BufferedImage existing = TEXTURE_CACHE.putIfAbsent(key, loaded);
        return existing != null ? existing : loaded;
    }

    private static BufferedImage dynamicPlayerHead(ItemStack item) {
        if (item.getType() != Material.PLAYER_HEAD) return null;
        if (!(item.getItemMeta() instanceof org.bukkit.inventory.meta.SkullMeta)) return null;
        org.bukkit.inventory.meta.SkullMeta meta = (org.bukkit.inventory.meta.SkullMeta) item.getItemMeta();
        org.bukkit.OfflinePlayer owner = meta.getOwningPlayer();
        String ownerName = owner != null && owner.getName() != null ? owner.getName() : meta.getOwner();
        if (ownerName == null) return null;
        Object profile = null;
        for (String method : new String[]{"getOwnerProfile", "getPlayerProfile"}) {
            try {
                profile = meta.getClass().getMethod(method).invoke(meta);
                if (profile != null) break;
            } catch (Throwable ignored) { }
        }
        PlayerSkin skin = SkinFetcher.fetchSkin(ownerName,
            owner != null ? owner.getUniqueId() : null, ServerSkinProfile.fromProfile(profile));
        if (skin == null) return null;
        BufferedImage cached = PLAYER_HEAD_CACHE.get(skin.getCacheKey());
        if (cached != null) return cached;
        BufferedImage rendered = renderPlayerHead(skin.getImage());
        PLAYER_HEAD_CACHE.put(skin.getCacheKey(), rendered);
        return rendered;
    }

    private static BufferedImage loadTexture(Material material) {
        String name = material.getKey().getKey();
        BufferedImage special = loadResource(RESOURCE_ROOT + "/special-variants/minecraft/" + name + ".png");
        if (special != null) return applyTint(name, special);
        BufferedImage override = loadResource(RESOURCE_ROOT + "/overrides/items/minecraft/" + name + ".png");
        if (override != null) return applyTint(name, override);
        // 26.3 预烘焙物品图标：覆盖台阶、楼梯、栅栏、按钮、压力板、地毯、墙等原缺失物品。
        BufferedImage generated = loadResource(RESOURCE_ROOT + "/generated-icons/minecraft/" + name + ".png");
        if (generated != null) {
            Integer tint = GENERATED_ICON_TINTS.get(name);
            return tint != null ? tint(generated, tint) : generated;
        }

        BufferedImage direct = applyTint(name, loadResource(RESOURCE_ROOT + "/assets/minecraft/" + name + ".png"));
        if (material.isBlock() && material.isSolid()) {
            BufferedImage top = applyTint(name + "_top",
                loadResource(RESOURCE_ROOT + "/assets/minecraft/" + name + "_top.png"));
            if (top == null) top = direct;
            BufferedImage side = applyTint(name + "_side",
                loadResource(RESOURCE_ROOT + "/assets/minecraft/" + name + "_side.png"));
            if (side == null) {
                side = applyTint(name + "_front",
                    loadResource(RESOURCE_ROOT + "/assets/minecraft/" + name + "_front.png"));
            }
            if (side == null) side = direct;
            if (top != null && side != null) return renderIsometricBlock(top, side, side);
        }
        return direct != null ? direct : fallbackTexture;
    }

    /** 按 textureTints 做乘法染色，保留原贴图的明暗层次。 */
    private static BufferedImage applyTint(String name, BufferedImage image) {
        Integer rgb = TEXTURE_TINTS.get(name);
        if (rgb == null) return image;
        if (image == null) return null;
        return tint(image, rgb);
    }

    private static BufferedImage tint(BufferedImage image, int rgb) {
        int tintR = (rgb >> 16) & 0xFF;
        int tintG = (rgb >> 8) & 0xFF;
        int tintB = rgb & 0xFF;
        BufferedImage tinted = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                int argb = image.getRGB(x, y);
                int alpha = argb >>> 24;
                if (alpha == 0) continue;
                int r = (((argb >> 16) & 0xFF) * tintR) / 255;
                int g = (((argb >> 8) & 0xFF) * tintG) / 255;
                int b = ((argb & 0xFF) * tintB) / 255;
                tinted.setRGB(x, y, (alpha << 24) | (r << 16) | (g << 8) | b);
            }
        }
        return tinted;
    }

    private static BufferedImage renderPlayerHead(BufferedImage skin) {
        BufferedImage normalized = skin;
        if (skin.getHeight() != 64) {
            normalized = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = normalized.createGraphics();
            g.drawImage(skin, 0, 0, null);
            g.dispose();
        }
        BufferedImage top = headFace(normalized, 8, 0, 40, 0);
        BufferedImage front = headFace(normalized, 8, 8, 40, 8);
        BufferedImage side = headFace(normalized, 0, 8, 32, 8);
        return renderIsometricBlock(top, front, side);
    }

    private static BufferedImage headFace(BufferedImage skin, int baseX, int baseY,
                                          int overlayX, int overlayY) {
        BufferedImage face = new BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = face.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            g.drawImage(skin, 0, 0, 8, 8, baseX, baseY, baseX + 8, baseY + 8, null);
            if (skin.getHeight() >= overlayY + 8) {
                g.drawImage(skin, 0, 0, 8, 8, overlayX, overlayY, overlayX + 8, overlayY + 8, null);
            }
        } finally {
            g.dispose();
        }
        return face;
    }

    private static BufferedImage renderIsometricBlock(BufferedImage top, BufferedImage front,
                                                      BufferedImage right) {
        BufferedImage result = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = result.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int centerX = 32;
            int topY = 6;
            int halfWidth = 25;
            int halfHeight = 13;
            int sideHeight = 31;
            drawFace(graphics, top, new int[]{
                centerX, topY,
                centerX + halfWidth, topY + halfHeight,
                centerX, topY + halfHeight * 2,
                centerX - halfWidth, topY + halfHeight});
            drawFace(graphics, shade(front, 0.80), new int[]{
                centerX - halfWidth, topY + halfHeight,
                centerX, topY + halfHeight * 2,
                centerX, topY + halfHeight * 2 + sideHeight,
                centerX - halfWidth, topY + halfHeight + sideHeight});
            drawFace(graphics, shade(right, 0.68), new int[]{
                centerX, topY + halfHeight * 2,
                centerX + halfWidth, topY + halfHeight,
                centerX + halfWidth, topY + halfHeight + sideHeight,
                centerX, topY + halfHeight * 2 + sideHeight});
        } finally {
            graphics.dispose();
        }
        return result;
    }

    private static void drawFace(Graphics2D graphics, BufferedImage texture, int[] target) {
        double width = texture.getWidth();
        double height = texture.getHeight();
        AffineTransform transform = new AffineTransform(
            (target[2] - target[0]) / width,
            (target[3] - target[1]) / width,
            (target[6] - target[0]) / height,
            (target[7] - target[1]) / height,
            target[0], target[1]);
        Shape oldClip = graphics.getClip();
        graphics.setClip(new java.awt.Polygon(
            new int[]{target[0], target[2], target[4], target[6]},
            new int[]{target[1], target[3], target[5], target[7]}, 4));
        graphics.drawImage(texture, transform, null);
        graphics.setClip(oldClip);
    }

    private static BufferedImage shade(BufferedImage source, double factor) {
        BufferedImage result = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < source.getHeight(); y++) {
            for (int x = 0; x < source.getWidth(); x++) {
                int argb = source.getRGB(x, y);
                int alpha = argb >>> 24;
                int red = (int) Math.min(((argb >> 16) & 0xff) * factor, 255);
                int green = (int) Math.min(((argb >> 8) & 0xff) * factor, 255);
                int blue = (int) Math.min((argb & 0xff) * factor, 255);
                result.setRGB(x, y, (alpha << 24) | (red << 16) | (green << 8) | blue);
            }
        }
        return result;
    }

    private static BufferedImage composeInventoryBackground(BufferedImage wallpaper, String fit) {
        BufferedImage result = wallpaper(wallpaper, INVENTORY_WIDTH, INVENTORY_HEIGHT, fit);
        Graphics2D graphics = result.createGraphics();
        try {
            configureBackgroundGraphics(graphics);
            for (int index = 0; index < 27; index++) {
                drawSelectionCard(graphics, new Rectangle(
                    STORAGE_X + index % 9 * STORAGE_STEP_X + 2,
                    STORAGE_Y + index / 9 * STORAGE_STEP_Y + 2,
                    SLOT_SIZE - 4, SLOT_SIZE - 4), CARD_FILL, 10);
            }
            for (int index = 0; index < 9; index++) {
                drawSelectionCard(graphics, new Rectangle(
                    STORAGE_X + index * STORAGE_STEP_X + 2, HOTBAR_Y + 2,
                    SLOT_SIZE - 4, SLOT_SIZE - 4), CARD_FILL, 10);
            }
            for (Rectangle position : ARMOR_POSITIONS.values()) {
                drawSelectionCard(graphics, inset(position, 2), CARD_FILL, 10);
            }
            drawSelectionCard(graphics, inset(OFFHAND_POSITION, 2), CARD_FILL, 10);
            drawSelectionCard(graphics, new Rectangle(PREVIEW_X, PREVIEW_Y, PREVIEW_WIDTH, PREVIEW_HEIGHT),
                PLAYER_FILL, 14);
            drawOuterFrame(graphics, INVENTORY_WIDTH, INVENTORY_HEIGHT);
        } finally {
            graphics.dispose();
        }
        return result;
    }

    private static BufferedImage composeEnderChestBackground(BufferedImage wallpaper, String fit) {
        BufferedImage result = wallpaper(wallpaper, ENDER_WIDTH, ENDER_HEIGHT, fit);
        Graphics2D graphics = result.createGraphics();
        try {
            configureBackgroundGraphics(graphics);
            for (int index = 0; index < 27; index++) {
                drawSelectionCard(graphics, new Rectangle(
                    ENDER_X + index % 9 * ENDER_STEP_X + 2,
                    ENDER_Y + index / 9 * ENDER_STEP_Y + 2,
                    ENDER_SLOT_SIZE - 4, ENDER_SLOT_SIZE - 4), CARD_FILL, 10);
            }
            drawOuterFrame(graphics, ENDER_WIDTH, ENDER_HEIGHT);
        } finally {
            graphics.dispose();
        }
        return result;
    }

    private static BufferedImage wallpaper(BufferedImage source, int width, int height, String fit) {
        BufferedImage result = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = result.createGraphics();
        try {
            configureBackgroundGraphics(graphics);
            Shape clip = new RoundRectangle2D.Float(2f, 2f, width - 4f, height - 4f, 60f, 60f);
            graphics.setClip(clip);
            if ("stretch".equals(fit)) {
                graphics.drawImage(source, 0, 0, width, height, null);
            } else {
                double scale = Math.max((double) width / source.getWidth(),
                    (double) height / source.getHeight());
                int scaledWidth = Math.max(1, (int) Math.ceil(source.getWidth() * scale));
                int scaledHeight = Math.max(1, (int) Math.ceil(source.getHeight() * scale));
                graphics.drawImage(source, (width - scaledWidth) / 2, (height - scaledHeight) / 2,
                    scaledWidth, scaledHeight, null);
            }
        } finally {
            graphics.dispose();
        }
        return result;
    }

    private static void drawSelectionCard(Graphics2D graphics, Rectangle bounds, Color fill, int arc) {
        java.awt.Paint originalPaint = graphics.getPaint();
        graphics.setPaint(new GradientPaint(
            0f, (float) bounds.y, new Color(244, 247, 249, (int) (fill.getAlpha() * 1.15)),
            0f, (float) (bounds.y + bounds.height), new Color(214, 221, 226, (int) (fill.getAlpha() * 0.65))));
        graphics.fillRoundRect(bounds.x, bounds.y, bounds.width, bounds.height, arc, arc);
        graphics.setPaint(originalPaint);
        graphics.setStroke(new BasicStroke(1.2f));
        graphics.setColor(CARD_EDGE);
        graphics.drawRoundRect(bounds.x, bounds.y, bounds.width - 1, bounds.height - 1, arc, arc);
        graphics.setStroke(new BasicStroke(1f));
        graphics.setColor(CARD_INNER_EDGE);
        graphics.drawRoundRect(bounds.x + 2, bounds.y + 2, bounds.width - 5, bounds.height - 5, arc, arc);
    }

    private static void drawOuterFrame(Graphics2D graphics, int width, int height) {
        graphics.setStroke(new BasicStroke(4f));
        graphics.setColor(new Color(245, 252, 253, 210));
        graphics.draw(new RoundRectangle2D.Float(2f, 2f, width - 5f, height - 5f, 60f, 60f));
        graphics.setStroke(new BasicStroke(1f));
        graphics.setColor(new Color(20, 35, 47, 210));
        graphics.draw(new RoundRectangle2D.Float(0.5f, 0.5f, width - 2f, height - 2f, 62f, 62f));
    }

    private static BufferedImage loadCustomWallpaper(File directory, String fileName) {
        String safeName = fileName.trim();
        if (!safeName.matches("[A-Za-z0-9._-]+\\.png")) {
            LOGGER.warning("忽略不安全的自定义底图文件名: " + fileName);
            return null;
        }
        try {
            File root = directory.getCanonicalFile();
            File file = new File(root, safeName).getCanonicalFile();
            if (!file.getPath().startsWith(root.getPath() + File.separator) || !file.isFile()) {
                LOGGER.warning("找不到自定义背包底图: " + file.getAbsolutePath());
                return null;
            }
            if (file.length() > MAX_BACKGROUND_BYTES) {
                LOGGER.warning("自定义背包底图超过 16 MiB: " + file.getAbsolutePath());
                return null;
            }
            BufferedImage image = ImageIO.read(file);
            long pixels = image == null ? Long.MAX_VALUE : (long) image.getWidth() * image.getHeight();
            if (image == null || image.getWidth() < 1 || image.getHeight() < 1
                || pixels > MAX_BACKGROUND_PIXELS) {
                LOGGER.warning("自定义背包底图无法读取或尺寸不安全: " + file.getAbsolutePath());
                return null;
            }
            return image;
        } catch (Exception error) {
            LOGGER.log(Level.WARNING, "读取自定义背包底图失败: " + fileName, error);
            return null;
        }
    }

    private static BufferedImage loadResource(String path) {
        InputStream stream = InventoryRenderer.class.getClassLoader().getResourceAsStream(path);
        if (stream == null) return null;
        try (InputStream in = stream) {
            BufferedImage image = ImageIO.read(in);
            if (image == null) return null;
            if (image.getHeight() > image.getWidth() && image.getHeight() > 16) {
                return image.getSubimage(0, 0, image.getWidth(), image.getWidth());
            }
            return image;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static BufferedImage solidWallpaper() {
        BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, new Color(45, 58, 72).getRGB());
        return image;
    }

    private static BufferedImage copyImage(BufferedImage source) {
        BufferedImage target = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = target.createGraphics();
        g.drawImage(source, 0, 0, null);
        g.dispose();
        return target;
    }

    private static byte[] encode(BufferedImage image) {
        try {
            drawWatermark(image);
            ByteArrayOutputStream output = new ByteArrayOutputStream(256 * 1024);
            if (!ImageIO.write(image, "PNG", output)) return null;
            return output.toByteArray();
        } catch (Exception error) {
            LOGGER.log(Level.WARNING, "背包图片编码失败", error);
            return null;
        }
    }

    private static void drawWatermark(BufferedImage image) {
        String text = "Textures: faithfulpack.net";
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setFont(agent.spigot.manager.FontManager.font(uiFontFamily(), Font.PLAIN, 18));
            java.awt.FontMetrics metrics = graphics.getFontMetrics();
            int x = image.getWidth() - metrics.stringWidth(text) - 16;
            int y = image.getHeight() - 16;
            graphics.setComposite(AlphaComposite.SrcOver.derive(0.45f));
            graphics.setColor(Color.WHITE);
            graphics.drawString(text, x, y);
            graphics.setComposite(AlphaComposite.SrcOver);
        } finally {
            graphics.dispose();
        }
    }

    private static void configureItemGraphics(Graphics2D graphics) {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
            RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
    }

    private static void configureBackgroundGraphics(Graphics2D graphics) {
        graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
            RenderingHints.VALUE_INTERPOLATION_BILINEAR);
    }

    private static Rectangle inset(Rectangle bounds, int amount) {
        return new Rectangle(bounds.x + amount, bounds.y + amount,
            bounds.width - amount * 2, bounds.height - amount * 2);
    }
}
