package agent.render;

/** 盔甲视觉描述（原 KT data class）。 */
public final class ArmorVisualDescriptor {
    public final ArmorSlot slot;
    public final String equipmentModelKey;
    public final String trimPatternKey;
    public final String trimMaterialKey;
    public final Integer leatherColor;
    public final boolean glint;

    public ArmorVisualDescriptor(ArmorSlot slot, String equipmentModelKey, String trimPatternKey,
                                 String trimMaterialKey, Integer leatherColor, boolean glint) {
        this.slot = slot;
        this.equipmentModelKey = equipmentModelKey;
        this.trimPatternKey = trimPatternKey;
        this.trimMaterialKey = trimMaterialKey;
        this.leatherColor = leatherColor;
        this.glint = glint;
    }

    public boolean hasTrim() { return trimPatternKey != null && trimMaterialKey != null; }
    public boolean hasGlint() { return glint; }

    public ArmorSlot getSlot() { return slot; }
    public String getEquipmentModelKey() { return equipmentModelKey; }
    public String getTrimPatternKey() { return trimPatternKey; }
    public String getTrimMaterialKey() { return trimMaterialKey; }
    public Integer getLeatherColor() { return leatherColor; }
    public boolean getGlint() { return glint; }
}
