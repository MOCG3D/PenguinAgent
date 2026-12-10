package agent.spigot.inventory;

import agent.render.ArmorEquipmentSet;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** Detached inventory data; Bukkit player state is copied only on the server thread. */
public class InventorySnapshot {
    private final String playerName;
    private final UUID playerUuid;
    private final long capturedAt;
    private final List<ItemStack> storage;
    private final List<ItemStack> armor;
    private final ItemStack offhand;
    private final List<ItemStack> enderChest;
    private final ServerSkinProfile skinProfile;
    private final ArmorEquipmentSet armorVisuals;

    /** 测试/调用方便捷重载（无皮肤档案）。 */
    public InventorySnapshot(String playerName, UUID playerUuid, long capturedAt,
                             List<ItemStack> storage, List<ItemStack> armor, ItemStack offhand,
                             List<ItemStack> enderChest) {
        this(playerName, playerUuid, capturedAt, storage, armor, offhand, enderChest, null);
    }

    public InventorySnapshot(String playerName, UUID playerUuid, long capturedAt,
                             List<ItemStack> storage, List<ItemStack> armor, ItemStack offhand,
                             List<ItemStack> enderChest, ServerSkinProfile skinProfile) {
        this.playerName = playerName;
        this.playerUuid = playerUuid;
        this.capturedAt = capturedAt;
        this.storage = storage;
        this.armor = armor;
        this.offhand = offhand;
        this.enderChest = enderChest;
        this.skinProfile = skinProfile;
        this.armorVisuals = ArmorVisualBukkit.armorEquipmentSetFromItems(armor);
    }

    public String getPlayerName() { return playerName; }
    public UUID getPlayerUuid() { return playerUuid; }
    public long getCapturedAt() { return capturedAt; }
    public List<ItemStack> getStorage() { return storage; }
    public List<ItemStack> getArmor() { return armor; }
    public ItemStack getOffhand() { return offhand; }
    public List<ItemStack> getEnderChest() { return enderChest; }
    public ServerSkinProfile getSkinProfile() { return skinProfile; }
    public ArmorEquipmentSet getArmorVisuals() { return armorVisuals; }

    public static InventorySnapshot capture(Player player) {
        org.bukkit.inventory.PlayerInventory inventory = player.getInventory();
        List<ItemStack> storage = new ArrayList<>();
        for (ItemStack item : inventory.getStorageContents()) {
            if (storage.size() >= 36) break;
            storage.add(item != null ? item.clone() : null);
        }
        List<ItemStack> armor = new ArrayList<>();
        for (ItemStack item : new ItemStack[]{
                inventory.getHelmet(), inventory.getChestplate(),
                inventory.getLeggings(), inventory.getBoots()}) {
            armor.add(item != null ? item.clone() : null);
        }
        ItemStack offhand = inventory.getItemInOffHand() != null
            ? inventory.getItemInOffHand().clone() : null;
        List<ItemStack> ender = new ArrayList<>();
        for (ItemStack item : player.getEnderChest().getContents()) {
            if (ender.size() >= 27) break;
            ender.add(item != null ? item.clone() : null);
        }
        return new InventorySnapshot(player.getName(), player.getUniqueId(),
            System.currentTimeMillis(), storage, armor, offhand, ender,
            ServerSkinProfile.capture(player));
    }
}
