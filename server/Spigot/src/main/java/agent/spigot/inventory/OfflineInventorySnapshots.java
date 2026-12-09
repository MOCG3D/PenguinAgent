package agent.spigot.inventory;

import agent.spigot.manager.FoliaScheduler;
import agent.tools.Cancelable;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/** Read-only offline queries from plugin-owned snapshots; never modifies vanilla playerdata. */
public class OfflineInventorySnapshots implements Listener {
    private static final int SCHEMA_VERSION = 1;
    private static final long MAX_FILE_BYTES = 4L * 1024L * 1024L;

    private final JavaPlugin plugin;
    private final File directory;
    private final ConcurrentHashMap<String, UUID> names = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, InventorySnapshot> current = new ConcurrentHashMap<>();
    private final java.util.concurrent.ExecutorService writer = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "PenguinAgent-InventorySnapshots");
        thread.setDaemon(true);
        return thread;
    });
    private Cancelable periodicTask;

    public OfflineInventorySnapshots(JavaPlugin plugin) {
        this.plugin = plugin;
        this.directory = new File(plugin.getDataFolder(), "data/inventory/snapshots");
    }

    public void start() {
        if (!directory.exists() && !directory.mkdirs()) {
            plugin.getLogger().warning("无法创建离线背包快照目录: " + directory.getAbsolutePath());
        }
        File[] files = directory.listFiles((file) -> file.isFile() && file.getName().toLowerCase().endsWith(".yml"));
        if (files != null) {
            for (File file : files) {
                try {
                    if (file.length() > MAX_FILE_BYTES) continue;
                    YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
                    if (yaml.getInt("schema-version") != SCHEMA_VERSION) continue;
                    String name = yaml.getString("player.name");
                    if (name == null) continue;
                    String uuidText = yaml.getString("player.uuid");
                    if (uuidText == null) continue;
                    UUID uuid = UUID.fromString(uuidText);
                    String base = file.getName();
                    if (base.toLowerCase().endsWith(".yml")) base = base.substring(0, base.length() - 4);
                    if (base.equalsIgnoreCase(uuid.toString()) && validName(name)) {
                        names.put(name.toLowerCase(), uuid);
                    }
                } catch (Exception error) {
                    plugin.getLogger().warning("跳过无效背包快照 " + file.getName() + ": " + error.getMessage());
                }
            }
        }
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        periodicTask = FoliaScheduler.runTimer(plugin, 6000L, 6000L, (Runnable) this::captureAllOnline);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) { save(event.getPlayer()); }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) { save(event.getPlayer()); }

    /** Must run on the server thread. */
    public InventorySnapshot find(String playerName) {
        if (!validName(playerName)) return null;
        Player online = plugin.getServer().getPlayerExact(playerName);
        if (online != null && online.isOnline()) {
            if (FoliaScheduler.owns(online)) return InventorySnapshot.capture(online);
            if (!FoliaScheduler.isTickThread()) {
                try {
                    return FoliaScheduler.entityFuture(plugin, online,
                        () -> InventorySnapshot.capture(online)).get(5, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    return null;
                }
            }
            return current.get(online.getUniqueId());
        }
        UUID uuid = names.get(playerName.toLowerCase());
        if (uuid == null) uuid = resolvePlayedUuid(playerName);
        if (uuid == null) return null;
        InventorySnapshot cached = current.get(uuid);
        if (cached != null && cached.getPlayerName().equalsIgnoreCase(playerName)) return cached;
        File file = new File(directory, uuid + ".yml");
        if (!file.isFile() || file.length() > MAX_FILE_BYTES) {
            // The plugin may have been installed after the player last joined. In that case
            // the vanilla playerdata is the authoritative read-only source; never write it.
            InventorySnapshot vanilla = readVanillaSnapshot(playerName, uuid);
            if (vanilla != null) current.put(uuid, vanilla);
            return vanilla;
        }
        try {
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
            if (yaml.getInt("schema-version") != SCHEMA_VERSION
                || !uuid.toString().equals(yaml.getString("player.uuid"))
                || yaml.getString("player.name") == null
                || !yaml.getString("player.name").equalsIgnoreCase(playerName)) return null;
            InventorySnapshot snapshot = new InventorySnapshot(
                yaml.getString("player.name"),
                uuid,
                yaml.getLong("captured-at"),
                readItems(yaml, "storage", 36),
                readItems(yaml, "armor", 4),
                yaml.getItemStack("offhand"),
                readItems(yaml, "ender-chest", 27),
                ServerSkinProfile.fromUrl(
                    yaml.getString("skin.texture-url"), yaml.getBoolean("skin.slim"))
            );
            current.put(uuid, snapshot);
            return snapshot;
        } catch (Exception error) {
            plugin.getLogger().warning("读取离线背包快照失败 " + file.getName() + ": " + error.getMessage());
            return null;
        }
    }

    /** Bukkit's hasPlayedBefore prevents generated OfflinePlayer UUIDs from becoming fake inventories. */
    private UUID resolvePlayedUuid(String playerName) {
        try {
            org.bukkit.OfflinePlayer offline = plugin.getServer().getOfflinePlayer(playerName);
            return offline.hasPlayedBefore() ? offline.getUniqueId() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Read a vanilla playerdata file through reflection so the plugin remains compilable against
     * the 1.16 API while working with Mojang-mapped NBT on 1.18–1.21. The entire path is read-only.
     */
    private InventorySnapshot readVanillaSnapshot(String playerName, UUID uuid) {
        try {
            List<File> candidates = new ArrayList<>();
            for (org.bukkit.World world : plugin.getServer().getWorlds()) {
                candidates.add(new File(world.getWorldFolder(), "playerdata/" + uuid + ".dat"));
            }
            candidates.add(new File(plugin.getServer().getWorldContainer(), "world/playerdata/" + uuid + ".dat"));
            File file = null;
            for (File candidate : candidates) {
                if (candidate.isFile() && candidate.length() >= 1 && candidate.length() <= MAX_FILE_BYTES) {
                    file = candidate;
                    break;
                }
            }
            if (file == null) return null;
            Object root = readNbt(file);
            if (root == null) return null;
            List<ItemStack> storage = new ArrayList<>();
            List<ItemStack> armor = new ArrayList<>();
            List<ItemStack> ender = new ArrayList<>();
            for (int i = 0; i < 36; i++) storage.add(null);
            for (int i = 0; i < 4; i++) armor.add(null);
            for (int i = 0; i < 27; i++) ender.add(null);
            ItemStack[] offhand = {null};
            Object inventory = compoundList(root, "Inventory");
            int size = inventorySize(inventory);
            for (int index = 0; index < size; index++) {
                Object item = inventoryCompound(inventory, index);
                if (item == null) continue;
                int slot = compoundByte(item, "Slot", (byte) -127) & 255;
                if (slot == 128 + 100) slot = -100 + 256; // signed -106? handled below via raw byte
                // getByteOr 返回有符号 byte，直接取原始值判断
                int raw = compoundByte(item, "Slot", (byte) -127);
                ItemStack converted = deserializeItem(item);
                if (converted == null) continue;
                if (raw >= 0 && raw <= 35) {
                    storage.set(raw, converted);
                } else if (raw == 100) armor.set(3, converted); // feet
                else if (raw == 101) armor.set(2, converted); // legs
                else if (raw == 102) armor.set(1, converted); // chest
                else if (raw == 103) armor.set(0, converted); // head
                else if (raw == -106) offhand[0] = converted;
            }
            Object enderItems = compoundList(root, "EnderItems");
            int enderSize = inventorySize(enderItems);
            for (int index = 0; index < enderSize; index++) {
                Object item = inventoryCompound(enderItems, index);
                if (item == null) continue;
                int raw = compoundByte(item, "Slot", (byte) -1);
                if (raw < 0 || raw > 26) continue;
                ender.set(raw, deserializeItem(item));
            }
            return new InventorySnapshot(playerName, uuid, file.lastModified(),
                storage, armor, offhand[0], ender, null);
        } catch (Throwable error) {
            plugin.getLogger().fine("读取原版玩家数据失败（" + playerName + "）："
                + error.getClass().getSimpleName());
            return null;
        }
    }

    private Object readNbt(File file) throws Exception {
        Class<?> nbtIo = Class.forName("net.minecraft.nbt.NbtIo");
        Class<?> accounterClass = Class.forName("net.minecraft.nbt.NbtAccounter");
        Object accounter;
        try {
            accounter = accounterClass.getMethod("unlimitedHeap").invoke(null);
        } catch (Throwable ignored) {
            accounter = accounterClass.getMethod("create", long.class)
                .invoke(null, 16L * 1024L * 1024L);
        }
        for (Method method : nbtIo.getMethods()) {
            if (method.getName().equals("readCompressed") && method.getParameterCount() == 2
                && method.getParameterTypes()[0] == Path.class) {
                return method.invoke(null, file.toPath(), accounter);
            }
        }
        try (FileInputStream input = new FileInputStream(file)) {
            for (Method method : nbtIo.getMethods()) {
                if (method.getName().equals("readCompressed") && method.getParameterCount() == 2
                    && java.io.InputStream.class.isAssignableFrom(method.getParameterTypes()[0])) {
                    return method.invoke(null, input, accounter);
                }
            }
            throw new NoSuchMethodException("readCompressed");
        }
    }

    private static Object compoundList(Object root, String key) {
        for (Method method : root.getClass().getMethods()) {
            if (method.getName().equals("getListOrEmpty") && method.getParameterCount() == 1) {
                try {
                    return method.invoke(root, key);
                } catch (Throwable ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static int inventorySize(Object list) {
        if (list == null) return 0;
        try {
            return (Integer) list.getClass().getMethod("size").invoke(list);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static Object inventoryCompound(Object list, int index) {
        if (list == null) return null;
        for (Method method : list.getClass().getMethods()) {
            if (method.getName().equals("getCompoundOrEmpty") && method.getParameterCount() == 1) {
                try {
                    return method.invoke(list, index);
                } catch (Throwable ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    private static byte compoundByte(Object compound, String key, byte fallback) {
        for (Method method : compound.getClass().getMethods()) {
            if (method.getName().equals("getByteOr") && method.getParameterCount() == 2) {
                try {
                    return (Byte) method.invoke(compound, key, fallback);
                } catch (Throwable ignored) {
                    return fallback;
                }
            }
        }
        return fallback;
    }

    private static ItemStack deserializeItem(Object compound) {
        try {
            Object copy = null;
            for (Method method : compound.getClass().getMethods()) {
                if (method.getName().equals("copy") && method.getParameterCount() == 0) {
                    copy = method.invoke(compound);
                    break;
                }
            }
            copy.getClass().getMethod("remove", String.class).invoke(copy, "Slot");
            Class<?> magic = Class.forName("org.bukkit.craftbukkit.util.CraftMagicNumbers");
            Object instance = magic.getField("INSTANCE").get(null);
            for (Method method : magic.getDeclaredMethods()) {
                if (method.getName().equals("deserializeItem") && method.getParameterCount() == 1
                    && method.getParameterTypes()[0].getName().endsWith("CompoundTag")) {
                    method.setAccessible(true);
                    Object result = method.invoke(instance, copy);
                    return result instanceof ItemStack ? (ItemStack) result : null;
                }
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public void close() {
        if (periodicTask != null) {
            periodicTask.cancel();
            periodicTask = null;
        }
        if (!FoliaScheduler.isFolia()) captureAllOnline();
        org.bukkit.event.HandlerList.unregisterAll(this);
        writer.shutdown();
        try {
            if (!writer.awaitTermination(3, TimeUnit.SECONDS)) {
                plugin.getLogger().warning("等待离线背包快照写入超时");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            plugin.getLogger().warning("等待离线背包快照写入被中断");
        }
    }

    private void captureAllOnline() {
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (FoliaScheduler.owns(player)) save(player);
            else FoliaScheduler.runForEntity(plugin, player, (Runnable) () -> save(player));
        }
    }

    private void save(Player player) {
        try {
            InventorySnapshot snapshot = InventorySnapshot.capture(player);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("schema-version", SCHEMA_VERSION);
            yaml.set("player.name", snapshot.getPlayerName());
            yaml.set("player.uuid", snapshot.getPlayerUuid().toString());
            yaml.set("captured-at", snapshot.getCapturedAt());
            writeItems(yaml, "storage", snapshot.getStorage());
            writeItems(yaml, "armor", snapshot.getArmor());
            yaml.set("offhand", snapshot.getOffhand());
            writeItems(yaml, "ender-chest", snapshot.getEnderChest());
            yaml.set("skin.texture-url", snapshot.getSkinProfile() != null
                ? snapshot.getSkinProfile().getTextureUrl() : null);
            yaml.set("skin.slim", snapshot.getSkinProfile() != null && snapshot.getSkinProfile().getSlim());
            names.put(snapshot.getPlayerName().toLowerCase(), snapshot.getPlayerUuid());
            current.put(snapshot.getPlayerUuid(), snapshot);
            writer.execute(() -> writeAtomically(snapshot.getPlayerUuid(), yaml));
        } catch (Exception error) {
            plugin.getLogger().warning("保存 " + player.getName() + " 的背包快照失败: " + error.getMessage());
        }
    }

    private void writeAtomically(UUID uuid, YamlConfiguration yaml) {
        File temporary = null;
        try {
            byte[] bytes = yaml.saveToString().getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_FILE_BYTES) {
                plugin.getLogger().warning("背包快照过大，跳过 "
                    + (yaml.getString("player.name") != null ? yaml.getString("player.name") : uuid));
                return;
            }
            if (!directory.exists()) directory.mkdirs();
            temporary = Files.createTempFile(directory.toPath(), uuid + "-", ".tmp").toFile();
            Files.write(temporary.toPath(), bytes);
            Path destination = new File(directory, uuid + ".yml").toPath();
            try {
                Files.move(temporary.toPath(), destination,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary.toPath(), destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception error) {
            plugin.getLogger().warning("写入背包快照 " + uuid + " 失败: " + error.getMessage());
        } finally {
            if (temporary != null) temporary.delete();
        }
    }

    private static void writeItems(YamlConfiguration yaml, String path, List<ItemStack> items) {
        for (int index = 0; index < items.size(); index++) {
            yaml.set(path + "." + index, items.get(index));
        }
    }

    private static List<ItemStack> readItems(YamlConfiguration yaml, String path, int size) {
        List<ItemStack> items = new ArrayList<>();
        for (int index = 0; index < size; index++) {
            items.add(yaml.getItemStack(path + "." + index));
        }
        return items;
    }

    private static boolean validName(String name) {
        return name.matches("[A-Za-z0-9_]{1,16}");
    }
}
