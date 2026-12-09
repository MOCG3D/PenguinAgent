package agent.spigot.inventory;

import agent.render.ArmorEquipmentSet;
import agent.render.ArmorSlot;
import agent.render.ArmorVisualDescriptor;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Set;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.LeatherArmorMeta;

/** Bukkit ItemStack → 盔甲视觉描述符（平台侧桥接，供渲染链路使用）。 */
public final class ArmorVisualBukkit {
    private static final Set<String> SUPPORTED = Set.of(
        "leather", "chainmail", "iron", "gold", "diamond", "netherite", "turtle_scute", "copper");

    private ArmorVisualBukkit() { }

    public static ArmorVisualDescriptor resolve(ItemStack item, ArmorSlot slot) {
        if (item == null || item.getType().isAir()) return null;
        String name = item.getType().name().toLowerCase(Locale.ROOT);
        boolean expected;
        switch (slot) {
            case HEAD: expected = name.endsWith("_helmet"); break;
            case CHEST: expected = name.endsWith("_chestplate"); break;
            case LEGS: expected = name.endsWith("_leggings"); break;
            case FEET: expected = name.endsWith("_boots"); break;
            default: return null;
        }
        if (!expected) return null;
        String family;
        if (name.equals("turtle_helmet")) family = "turtle_scute";
        else if (name.startsWith("golden_")) family = "gold";
        else family = name.contains("_") ? name.substring(0, name.indexOf('_')) : name;
        org.bukkit.inventory.meta.ItemMeta meta = item.getItemMeta();
        if (meta == null) return null;
        String model = equippableModel(meta);
        model = model != null && model.contains(":") ? model.substring(model.indexOf(':') + 1) : model;
        if (model == null) model = family;
        if (!SUPPORTED.contains(model)) return null;
        String[] trim = trimKeys(meta);
        Boolean glintOverride = null;
        try {
            Object value = meta.getClass().getMethod("getEnchantmentGlintOverride").invoke(meta);
            if (value instanceof Boolean) glintOverride = (Boolean) value;
        } catch (Throwable ignored) { }
        Integer leatherColor = null;
        if (meta instanceof LeatherArmorMeta) {
            leatherColor = ((LeatherArmorMeta) meta).getColor().asRGB();
        }
        return new ArmorVisualDescriptor(slot, "minecraft:" + model,
            trim != null ? trim[0] : null, trim != null ? trim[1] : null,
            leatherColor, glintOverride != null ? glintOverride : !item.getEnchantments().isEmpty());
    }

    private static String equippableModel(Object meta) {
        try {
            Object component = meta.getClass().getMethod("getEquippable").invoke(meta);
            if (component == null) return null;
            Object model = component.getClass().getMethod("getModel").invoke(component);
            return model != null ? model.toString().toLowerCase(Locale.ROOT) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** {patternKey, materialKey}，无 trim 返回 null。 */
    private static String[] trimKeys(Object meta) {
        try {
            Object trim = meta.getClass().getMethod("getTrim").invoke(meta);
            if (trim == null) return null;
            Object pattern = trim.getClass().getMethod("getPattern").invoke(trim);
            Object material = trim.getClass().getMethod("getMaterial").invoke(trim);
            String patternKey = pattern.getClass().getMethod("getKey").invoke(pattern).toString();
            String materialKey = material.getClass().getMethod("getKey").invoke(material).toString();
            return new String[]{patternKey, materialKey};
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 原 KT 顶层函数。 */
    public static ArmorEquipmentSet armorEquipmentSetFromItems(java.util.List<ItemStack> items) {
        EnumMap<ArmorSlot, ArmorVisualDescriptor> equipment = new EnumMap<>(ArmorSlot.class);
        ArmorSlot[] slots = {ArmorSlot.HEAD, ArmorSlot.CHEST, ArmorSlot.LEGS, ArmorSlot.FEET};
        for (int index = 0; index < slots.length; index++) {
            ItemStack item = index < items.size() ? items.get(index) : null;
            ArmorVisualDescriptor descriptor = resolve(item, slots[index]);
            if (descriptor != null) equipment.put(slots[index], descriptor);
        }
        return ArmorEquipmentSet.fromDescriptors(equipment);
    }
}
