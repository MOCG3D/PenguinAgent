package agent.spigot.remote;

import agent.remote.RemoteDenied;
import agent.spigot.inventory.InventorySnapshot;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;

/** Queries return detached snapshots. Never writes vanilla playerdata or inventories（原 KT object）。 */
public final class RemoteSpigotSupport {
    private RemoteSpigotSupport() { }

    /** 物品信息回调（原 KT (ItemStack,Int,Boolean)->String）。 */
    public interface ItemInfo extends java.io.Serializable {
        String apply(ItemStack item, int slot, boolean ender);
    }

    /** 物品名单回调（原 KT (ItemStack)->String）。 */
    public interface ItemName extends java.io.Serializable {
        String apply(ItemStack item);
    }

    /** 背包快照回调（原 KT (String)->InventorySnapshot?）。 */
    public interface SnapshotLookup extends java.io.Serializable {
        InventorySnapshot apply(String playerName);
    }

    public static JSONObject read(agent.spigot.HuHoBotSpigot plugin, String operation, JSONObject args,
                                  SnapshotLookup snapshot, ItemName name, ItemInfo info) {
        switch (operation) {
            case "status.read": {
                JSONObject out = new JSONObject();
                out.put("online", Bukkit.getOnlinePlayers().size());
                out.put("max", Bukkit.getMaxPlayers());
                try {
                    Object tps = Bukkit.getServer().getClass().getMethod("getTPS").invoke(Bukkit.getServer());
                    if (tps instanceof double[] && ((double[]) tps).length > 0) {
                        out.put("tps", ((double[]) tps)[0]);
                    }
                } catch (Throwable ignored) { }
                try {
                    Object mspt = Bukkit.getServer().getClass().getMethod("getAverageTickTime").invoke(Bukkit.getServer());
                    if (mspt instanceof Number) out.put("mspt", ((Number) mspt).doubleValue());
                } catch (Throwable ignored) { }
                return out;
            }
            case "players.read": {
                String query = args.getString("query") != null ? args.getString("query").toLowerCase() : "";
                query = query.length() > 80 ? query.substring(0, 80) : query;
                int offset = Math.min(Math.max(args.getIntValue("offset"), 0), 1_000_000);
                int limitRaw = args.getIntValue("limit");
                int limit = Math.min(limitRaw > 0 ? limitRaw : 30, 50);
                // Enumerate identities only. NBT and item snapshots are read only when opening one player.
                List<OfflinePlayer> matches = new ArrayList<>();
                for (OfflinePlayer player : Bukkit.getOfflinePlayers()) {
                    String pName = player.getName() != null ? player.getName() : "";
                    if (pName.toLowerCase().contains(query)
                        || player.getUniqueId().toString().contains(query)) {
                        matches.add(player);
                    }
                }
                matches.sort(Comparator
                    .comparing((OfflinePlayer p) -> !p.isOnline())
                    .thenComparing(p -> p.getName() != null
                        ? p.getName().toLowerCase() : p.getUniqueId().toString()));
                JSONArray players = new JSONArray();
                for (OfflinePlayer p : matches.subList(
                    Math.min(offset, matches.size()),
                    Math.min(offset + limit, matches.size()))) {
                    JSONObject data = new JSONObject();
                    data.put("name", p.getName() != null ? p.getName() : p.getUniqueId().toString());
                    data.put("uuid", p.getUniqueId().toString());
                    data.put("online", p.isOnline());
                    String group = permissionGroup(p.getUniqueId());
                    data.put("group", !group.isBlank() ? group : (p.isOp() ? "OP" : ""));
                    data.put("lastPlayed", p.getLastPlayed());
                    OfflinePlayer finalP = p;
                    if (p.getPlayer() != null) {
                        try {
                            agent.spigot.manager.FoliaScheduler
                                .<Void>entityFuture(plugin, p.getPlayer(), () -> {
                                    data.put("displayName", p.getPlayer().getDisplayName());
                                    try {
                                        Object ping = p.getPlayer().getClass()
                                            .getMethod("getPing").invoke(p.getPlayer());
                                        if (ping instanceof Number) data.put("ping", ((Number) ping).intValue());
                                    } catch (Throwable ignored) { }
                                    return null;
                                }).get(2, java.util.concurrent.TimeUnit.SECONDS);
                        } catch (Throwable ignored) { }
                    }
                    players.add(data);
                }
                JSONObject out = new JSONObject();
                out.put("players", players);
                out.put("total", matches.size());
                out.put("next", offset + limit < matches.size() ? offset + limit : null);
                out.put("scope", "all-known");
                return out;
            }
            case "inventory.read": {
                String raw = args.getString("player") != null ? args.getString("player") : "";
                String player;
                try {
                    String resolved = Bukkit.getOfflinePlayer(UUID.fromString(raw)).getName();
                    player = resolved != null ? resolved : raw;
                } catch (Throwable ignored) {
                    player = raw;
                }
                if (!player.matches("[A-Za-z0-9_]{1,16}")) {
                    throw new RemoteDenied(400, "请输入可解析的玩家名称");
                }
                InventorySnapshot data = snapshot.apply(player);
                if (data == null) throw new RemoteDenied(404, "没有此玩家可读取的背包记录");
                boolean ender = "ender".equals(args.getString("box"));
                List<Integer> path = new ArrayList<>();
                if (args.getJSONArray("path") != null) {
                    for (Object item : args.getJSONArray("path")) {
                        if (!(item instanceof Number)) throw new RemoteDenied(400, "物品路径无效");
                        path.add(((Number) item).intValue());
                    }
                }
                if (path.size() > 8) throw new RemoteDenied(400, "物品路径超过安全范围");
                for (Integer slot : path) {
                    if (slot == null || slot < 0 || slot > 63) throw new RemoteDenied(400, "物品路径超过安全范围");
                }
                if (path.isEmpty()) {
                    JSONObject out = new JSONObject();
                    out.put("player", data.getPlayerName());
                    out.put("capturedAt", data.getCapturedAt());
                    List<Map<String, Object>> groups = new ArrayList<>();
                    if (ender) {
                        groups.add(group("末影箱", data.getEnderChest(), 0, name));
                    } else {
                        List<ItemStack> reversedArmor = new ArrayList<>(data.getArmor());
                        java.util.Collections.reverse(reversedArmor);
                        groups.add(group("护甲（靴子 → 头盔）", reversedArmor, 36, name));
                        groups.add(group("副手", List.of(data.getOffhand()), 40, name));
                        groups.add(group("背包", data.getStorage().subList(
                            Math.min(9, data.getStorage().size()), data.getStorage().size()), 9, name));
                        groups.add(group("快捷栏", data.getStorage().subList(
                            0, Math.min(9, data.getStorage().size())), 0, name));
                    }
                    out.put("groups", groups);
                    return out;
                }
                ItemStack current;
                int first = path.get(0);
                if (ender) {
                    current = first < data.getEnderChest().size() ? data.getEnderChest().get(first) : null;
                } else if (first >= 0 && first <= 35) {
                    current = first < data.getStorage().size() ? data.getStorage().get(first) : null;
                } else if (first >= 36 && first <= 39) {
                    int armorIndex = 39 - first;
                    current = armorIndex < data.getArmor().size() ? data.getArmor().get(armorIndex) : null;
                } else if (first == 40) {
                    current = data.getOffhand();
                } else {
                    current = null;
                }
                for (int i = 1; i < path.size() && current != null; i++) {
                    List<ItemStack> contents = contents(current);
                    current = path.get(i) < contents.size() ? contents.get(path.get(i)) : null;
                }
                if (current == null) throw new RemoteDenied(404, "该槽位没有物品");
                JSONObject itemJson = (JSONObject) item(current, path.get(path.size() - 1), name);
                itemJson.put("info", info.apply(current, first, ender));
                JSONObject out = new JSONObject();
                out.put("item", itemJson);
                JSONArray inner = new JSONArray();
                List<ItemStack> innerContents = contents(current);
                for (int i = 0; i < innerContents.size(); i++) {
                    inner.add(item(innerContents.get(i), i, name));
                }
                out.put("items", inner);
                return out;
            }
            case "chat.read": {
                String filter = args.getString("player");
                if (filter != null) filter = filter.trim();
                if (filter != null && filter.isEmpty()) filter = null;
                if (filter != null && filter.length() > 16) filter = filter.substring(0, 16);
                int limitRaw = args.getIntValue("limit");
                int limit = Math.min(limitRaw > 0 ? limitRaw : 50, 100);
                agent.chatlog.ChatLogStore.Result result =
                    agent.chatlog.ChatLogStore.page(filter, 1, limit, 500);
                JSONObject out = new JSONObject();
                out.put("entries", result.entries);
                out.put("total", result.totalEntries);
                out.put("source", "bounded-memory-history");
                return out;
            }
            case "public-chat.write": {
                String text = args.getString("message") != null ? args.getString("message").trim() : "";
                if (text.isBlank() || text.length() > 256
                    || text.indexOf('\r') >= 0 || text.indexOf('\n') >= 0 || text.indexOf('\0') >= 0) {
                    throw new RemoteDenied(400, "消息需为 1–256 字的单行文本");
                }
                String cleaned = text.replaceAll("§.", "");
                plugin.submit((Runnable) () -> plugin.broadcastMessage("[网页] " + cleaned));
                JSONObject out = new JSONObject();
                out.put("accepted", true);
                return out;
            }
            case "backup.changes": {
                org.bukkit.configuration.file.YamlConfiguration yaml =
                    new org.bukkit.configuration.file.YamlConfiguration();
                try { yaml.loadFromString(args.getString("content")); } catch (Exception ignored) { }
                JSONObject out = new JSONObject();
                for (Map.Entry<String, Object> entry : yaml.getValues(true).entrySet()) {
                    if (!(entry.getValue() instanceof org.bukkit.configuration.ConfigurationSection)) {
                        out.put(entry.getKey(), entry.getValue());
                    }
                }
                return out;
            }
            default:
                return null;
        }
    }

    private static Map<String, Object> group(String label, List<ItemStack> items, int offset, ItemName name) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("label", label);
        out.put("offset", offset);
        JSONArray list = new JSONArray();
        for (int i = 0; i < items.size(); i++) {
            list.add(item(items.get(i), offset + i, name));
        }
        out.put("items", list);
        return out;
    }

    private static Object item(ItemStack value, int slot, ItemName name) {
        if (value == null || value.getType().isAir() || value.getAmount() <= 0) return null;
        JSONObject out = new JSONObject();
        out.put("slot", slot);
        out.put("name", name.apply(value));
        out.put("material", value.getType().getKey().toString());
        out.put("amount", value.getAmount());
        out.put("icon", agent.spigot.inventory.InventoryRenderer.INSTANCE.managementIcon(value));
        out.put("container", !contents(value).isEmpty());
        return out;
    }

    private static List<ItemStack> contents(ItemStack item) {
        try {
            org.bukkit.inventory.meta.ItemMeta meta = item.getItemMeta();
            if (meta == null) return new ArrayList<>();
            if (meta instanceof BlockStateMeta) {
                org.bukkit.block.BlockState block = ((BlockStateMeta) meta).getBlockState();
                if (block instanceof org.bukkit.block.ShulkerBox) {
                    return new ArrayList<>(Arrays.asList(
                        ((org.bukkit.block.ShulkerBox) block).getInventory().getContents()));
                }
            }
            Class<?> type;
            try {
                type = Class.forName("org.bukkit.inventory.meta.BundleMeta");
            } catch (Throwable ignored) {
                return new ArrayList<>();
            }
            if (type.isInstance(meta)) {
                Object values = type.getMethod("getItems").invoke(meta);
                List<ItemStack> out = new ArrayList<>();
                if (values instanceof Iterable) {
                    for (Object value : (Iterable<?>) values) {
                        out.add(value instanceof ItemStack ? (ItemStack) value : null);
                    }
                }
                return out;
            }
            return new ArrayList<>();
        } catch (Throwable ignored) {
            return new ArrayList<>();
        }
    }

    private static String permissionGroup(UUID uuid) {
        try {
            Object provider = Class.forName("net.luckperms.api.LuckPermsProvider").getMethod("get").invoke(null);
            Object manager = provider.getClass().getMethod("getUserManager").invoke(provider);
            Object user = manager.getClass().getMethod("getUser", UUID.class).invoke(manager, uuid);
            if (user == null) return "";
            return String.valueOf(user.getClass().getMethod("getPrimaryGroup").invoke(user));
        } catch (Throwable ignored) {
            return "";
        }
    }
}
