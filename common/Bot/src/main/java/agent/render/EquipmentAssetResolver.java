package agent.render;

import com.alibaba.fastjson.JSONObject;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;

/** 从插件资源包解析盔甲/物品贴图（染色、纹饰调色板、附魔光泽）。 */
public class EquipmentAssetResolver {
    private final String root = "inventory/armor-assets/";
    private static final Set<String> LEATHER_ITEM_KEYS = new HashSet<>(Arrays.asList(
        "leather_helmet", "leather_chestplate", "leather_leggings", "leather_boots"));
    private final Map<String, BufferedImage> images = new ConcurrentHashMap<>();
    private final Map<String, List<BufferedImage>> layers = new ConcurrentHashMap<>();
    private final Map<String, BufferedImage> trims = new ConcurrentHashMap<>();
    private final Map<String, BufferedImage> leatherItems = new ConcurrentHashMap<>();

    public EquipmentAssetResolver() { }

    public BufferedImage resolveLeatherItemTexture(String itemKey, int color) {
        if (!LEATHER_ITEM_KEYS.contains(itemKey)) throw new IllegalArgumentException(itemKey);
        String cacheKey = itemKey + "|" + (color & 0xffffff);
        BufferedImage cached = leatherItems.get(cacheKey);
        if (cached != null) return cached;
        BufferedImage tinted = tint(image("textures/item/" + itemKey + ".png"), color);
        BufferedImage overlay = image("textures/item/" + itemKey + "_overlay.png");
        java.awt.Graphics2D graphics = tinted.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            graphics.drawImage(overlay, 0, 0, tinted.getWidth(), tinted.getHeight(), null);
        } finally {
            graphics.dispose();
        }
        leatherItems.put(cacheKey, tinted);
        return tinted;
    }

    public List<BufferedImage> resolveArmorLayers(ArmorVisualDescriptor descriptor, boolean leggings) {
        String layerType = leggings ? "humanoid_leggings" : "humanoid";
        String cacheKey = layerType + "|" + descriptor.equipmentModelKey + "|" + descriptor.leatherColor;
        List<BufferedImage> cached = layers.get(cacheKey);
        if (cached != null) return cached;
        String model = keyPath(descriptor.equipmentModelKey);
        JSONObject rootJson = json("equipment/" + model + ".json");
        JSONObject layersJson = rootJson.getJSONObject("layers");
        JSONArraySafe entries = layersJson != null ? JSONArraySafe.of(layersJson.getJSONArray(layerType)) : null;
        List<BufferedImage> out = new ArrayList<>();
        if (entries != null) {
            for (int index = 0; index < entries.size(); index++) {
                JSONObject entry = entries.getJSONObject(index);
                BufferedImage texture = image("textures/entity/equipment/" + layerType + "/"
                    + keyPath(entry.getString("texture")) + ".png");
                JSONObject dye = entry.getJSONObject("dyeable");
                if (dye == null) {
                    out.add(texture);
                } else {
                    int color = descriptor.leatherColor != null
                        ? descriptor.leatherColor
                        : (dye.getIntValue("color_when_undyed") & 0xffffff);
                    out.add(tint(texture, color));
                }
            }
        }
        layers.put(cacheKey, out);
        return out;
    }

    public BufferedImage resolveArmorTrimTexture(ArmorVisualDescriptor descriptor, boolean leggings) {
        if (!descriptor.hasTrim()) return null;
        String layerType = leggings ? "humanoid_leggings" : "humanoid";
        String cacheKey = layerType + "|" + descriptor.equipmentModelKey + "|"
            + descriptor.trimPatternKey + "|" + descriptor.trimMaterialKey;
        BufferedImage cached = trims.get(cacheKey);
        if (cached != null) return cached;
        try {
            JSONObject patternJson = json("data/trim_pattern/" + keyPath(descriptor.trimPatternKey) + ".json");
            String pattern = keyPath(patternJson.getString("asset_id"));
            JSONObject material = json("data/trim_material/" + keyPath(descriptor.trimMaterialKey) + ".json");
            JSONObject overrides = material.getJSONObject("override_armor_assets");
            String palette = overrides != null && overrides.getString(descriptor.equipmentModelKey) != null
                ? overrides.getString(descriptor.equipmentModelKey)
                : material.getString("asset_name");
            if (!palette.matches("[a-z0-9._-]+")) throw new IllegalArgumentException(palette);
            BufferedImage result = applyPalette(
                image("textures/trims/entity/" + layerType + "/" + pattern + ".png"),
                image("textures/trims/color_palettes/" + palette + ".png"));
            trims.put(cacheKey, result);
            return result;
        } catch (Throwable error) {
            return null;
        }
    }

    public BufferedImage resolveArmorGlintTexture() {
        return image("textures/misc/enchanted_glint_armor.png");
    }

    private JSONObject json(String path) {
        try (BufferedReader reader = new BufferedReader(
            new InputStreamReader(resource(path).getStream(), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) sb.append(line).append('\n');
            JSONObject parsed = JSONObject.parseObject(sb.toString());
            if (parsed == null) throw new IllegalStateException("Invalid equipment data: " + path);
            return parsed;
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Invalid equipment data: " + path, e);
        }
    }

    private BufferedImage image(String path) {
        BufferedImage cached = images.get(path);
        if (cached != null) return cached;
        try (InputStream input = resource(path).getStream()) {
            BufferedImage read = ImageIO.read(input);
            if (read == null) throw new IllegalStateException("Invalid equipment image: " + path);
            images.put(path, read);
            return read;
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Invalid equipment image: " + path, e);
        }
    }

    private Resource resource(String path) {
        if (!path.matches("[a-zA-Z0-9._/-]+") || path.contains("..")) {
            throw new IllegalArgumentException(path);
        }
        InputStream stream = getClass().getClassLoader().getResourceAsStream(root + path);
        if (stream == null) throw new IllegalStateException("Missing equipment resource: " + path);
        return new Resource(stream);
    }

    private static final class Resource {
        private final InputStream stream;

        Resource(InputStream stream) { this.stream = stream; }

        InputStream getStream() { return stream; }
    }

    /** 简化 JSONArray 访问（原 KT 直接下标迭代）。 */
    private static final class JSONArraySafe {
        private final com.alibaba.fastjson.JSONArray array;

        private JSONArraySafe(com.alibaba.fastjson.JSONArray array) { this.array = array; }

        static JSONArraySafe of(com.alibaba.fastjson.JSONArray array) {
            return array != null ? new JSONArraySafe(array) : null;
        }

        int size() { return array.size(); }

        JSONObject getJSONObject(int index) { return array.getJSONObject(index); }
    }

    private String keyPath(String key) {
        if (key == null || !key.matches("[a-z0-9._-]+:[a-z0-9._/-]+") || key.contains("..")) {
            throw new IllegalArgumentException(String.valueOf(key));
        }
        int colon = key.indexOf(':');
        return colon >= 0 && colon < key.length() - 1 ? key.substring(colon + 1) : key;
    }

    private BufferedImage tint(BufferedImage source, int color) {
        BufferedImage output = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < source.getHeight(); y++) {
            for (int x = 0; x < source.getWidth(); x++) {
                int pixel = source.getRGB(x, y);
                int red = ((pixel >>> 16) & 0xff) * ((color >>> 16) & 0xff) / 255;
                int green = ((pixel >>> 8) & 0xff) * ((color >>> 8) & 0xff) / 255;
                int blue = (pixel & 0xff) * (color & 0xff) / 255;
                output.setRGB(x, y, (pixel & 0xff000000) | (red << 16) | (green << 8) | blue);
            }
        }
        return output;
    }

    private BufferedImage applyPalette(BufferedImage source, BufferedImage targetPalette) {
        BufferedImage sourcePalette = image("textures/trims/color_palettes/trim_palette.png");
        Map<Integer, Integer> colors = new HashMap<>();
        int count = Math.min(sourcePalette.getWidth() * sourcePalette.getHeight(),
            targetPalette.getWidth() * targetPalette.getHeight());
        for (int index = 0; index < count; index++) {
            int x = index % sourcePalette.getWidth();
            int y = index / sourcePalette.getWidth();
            int sourceColor;
            if (sourcePalette.getRaster().getNumBands() == 1) {
                int sample = sourcePalette.getRaster().getSample(x, y, 0);
                sourceColor = (sample << 16) | (sample << 8) | sample;
            } else {
                sourceColor = sourcePalette.getRGB(x, y) & 0xffffff;
            }
            int mapped = targetPalette.getRGB(index % targetPalette.getWidth(),
                index / targetPalette.getWidth()) & 0xffffff;
            colors.put(sourceColor, mapped);
        }
        BufferedImage output = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < source.getHeight(); y++) {
            for (int x = 0; x < source.getWidth(); x++) {
                int pixel = source.getRGB(x, y);
                Integer mapped = colors.get(pixel & 0xffffff);
                output.setRGB(x, y, (pixel & 0xff000000) | (mapped != null ? mapped : (pixel & 0xffffff)));
            }
        }
        return output;
    }
}
