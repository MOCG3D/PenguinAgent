package agent.render;

import java.util.EnumMap;
import java.util.Map;

/** 一套盔甲的各槽位视觉描述集合。 */
public final class ArmorEquipmentSet {
    private final EnumMap<ArmorSlot, ArmorVisualDescriptor> equipment;

    private ArmorEquipmentSet(EnumMap<ArmorSlot, ArmorVisualDescriptor> equipment) {
        this.equipment = equipment;
    }

    public static ArmorEquipmentSet empty() {
        return new ArmorEquipmentSet(new EnumMap<>(ArmorSlot.class));
    }

    /** 从各槽位描述符构建（平台无关）；Bukkit ItemStack 的解析见平台侧扩展。 */
    public static ArmorEquipmentSet fromDescriptors(Map<ArmorSlot, ArmorVisualDescriptor> descriptors) {
        EnumMap<ArmorSlot, ArmorVisualDescriptor> map = new EnumMap<>(ArmorSlot.class);
        if (descriptors != null) map.putAll(descriptors);
        return new ArmorEquipmentSet(map);
    }

    /** 供 Kotlin 扩展函数（ArmorEquipmentSet.Companion.fromItems）挂载。 */
    public static final class Companion {
        private Companion() { }
    }

    public ArmorVisualDescriptor get(ArmorSlot slot) { return equipment.get(slot); }
    public boolean isEmpty() { return equipment.isEmpty(); }
}
