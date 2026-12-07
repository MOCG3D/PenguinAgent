package agent.events.commands;

import agent.HuHoBot;
import agent.QClient;
import agent.state.CommandRepositories;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import java.util.List;
import java.util.regex.Pattern;

/** Agent 内置背包与末影箱查询；一个 QQ 用户可绑定多个游戏账户。 */
public class InventoryCommands extends CommandSupport {
    private static final Pattern PLAYER_PATTERN = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    public InventoryCommands() { }

    @Commands(command = "我的背包", describe = "查看绑定账户的背包")
    public void myInventory(HuHoBot plugin, GroupMessageEvent event, String params) {
        String playerName = boundPlayer(plugin, event, params);
        if (playerName == null) return;
        sendInventory(plugin, event, playerName);
    }

    @Commands(command = "我的末影箱", describe = "查看绑定账户的末影箱")
    public void myEnderChest(HuHoBot plugin, GroupMessageEvent event, String params) {
        String playerName = boundPlayer(plugin, event, params);
        if (playerName == null) return;
        sendEnderChest(plugin, event, playerName);
    }

    @Commands(command = "背包查看", describe = "查看指定玩家的背包", onlyAdmin = true)
    public void viewInventory(HuHoBot plugin, GroupMessageEvent event, String params) {
        String playerName = requestedPlayer(plugin, event, params, "/背包查看 <玩家名>");
        if (playerName == null) return;
        sendInventory(plugin, event, playerName);
    }

    @Commands(command = "末影箱查看", describe = "查看指定玩家的末影箱", onlyAdmin = true)
    public void viewEnderChest(HuHoBot plugin, GroupMessageEvent event, String params) {
        String playerName = requestedPlayer(plugin, event, params, "/末影箱查看 <玩家名>");
        if (playerName == null) return;
        sendEnderChest(plugin, event, playerName);
    }

    @Commands(command = "背包物品查询", describe = "查看玩家背包指定原版槽位的物品", onlyAdmin = true)
    public void viewInventoryItem(HuHoBot plugin, GroupMessageEvent event, String params) {
        sendSingleItem(plugin, event, params, false);
    }

    @Commands(command = "末影箱物品查询", describe = "查看玩家末影箱指定槽位的物品", onlyAdmin = true)
    public void viewEnderItem(HuHoBot plugin, GroupMessageEvent event, String params) {
        sendSingleItem(plugin, event, params, true);
    }

    private void sendSingleItem(HuHoBot plugin, GroupMessageEvent event, String params, boolean ender) {
        String[] pieces = WHITESPACE.split(params.trim(), 3);
        if (pieces.length < 2) {
            reply(plugin, event, ender
                ? "用法：/末影箱物品查询 <玩家名> <0-26> [容器内槽位]"
                : "用法：/背包物品查询 <玩家名> <0-40> [容器内槽位]");
            return;
        }
        String playerName = pieces[0];
        Integer slot = parseIntOrNull(pieces[1]);
        int max = ender ? 26 : 40;
        int innerSlot = pieces.length > 2 && parseIntOrNull(pieces[2]) != null ? parseIntOrNull(pieces[2]) : -1;
        if (innerSlot >= 0 && innerSlot > 26) {
            reply(plugin, event, "参数错误：容器内槽位只能是 0-26");
            return;
        }
        if (!PLAYER_PATTERN.matcher(playerName).matches() || slot == null || slot < 0 || slot > max) {
            reply(plugin, event, ender ? "参数错误：末影箱槽位只能是 0-26" : "参数错误：背包槽位只能是 0-40");
            return;
        }
        byte[] image = plugin.getPlayerInventoryItemImage(playerName, slot, ender, innerSlot);
        String info = plugin.getPlayerInventoryItemInfo(playerName, slot, ender, innerSlot);
        if (image == null || info == null) {
            reply(plugin, event, "找不到该玩家、槽位为空，或玩家从未在本服产生可读的存档数据。");
            return;
        }
        // 只发图片：物品信息已完整渲染在图中，再发 NBT 文本会刷屏且没有额外价值
        String firstLine = info.contains("\n") ? info.substring(0, info.indexOf('\n')) : info;
        replyWithImgBytes(plugin, event, firstLine, image);
    }

    /** 解析要查看的绑定账户；不填参数时使用主账号，绑定多个账号时可显式指定。 */
    private String boundPlayer(HuHoBot plugin, GroupMessageEvent event, String params) {
        agent.datapack.BindingInfo binding = CommandRepositories.bindings.getBinding(userId(event));
        if (binding == null) {
            reply(plugin, event, "你还没有绑定 Minecraft 账户，请先使用 /绑定 <游戏ID>");
            return null;
        }
        String requested = params.trim();
        if (requested.isEmpty()) return binding.getPlayerNames().get(0);
        String target = null;
        for (String name : binding.getPlayerNames()) {
            if (name.equalsIgnoreCase(requested)) { target = name; break; }
        }
        if (target == null) {
            String list = String.join("、", binding.getPlayerNames());
            reply(plugin, event, "你未绑定角色「" + requested + "」\n当前绑定：" + list);
            return null;
        }
        return target;
    }

    private String requestedPlayer(HuHoBot plugin, GroupMessageEvent event, String input, String usage) {
        String requested = input.trim();
        if (requested.isEmpty()) {
            reply(plugin, event, "用法：" + usage);
            return null;
        }
        if (!PLAYER_PATTERN.matcher(requested).matches()) {
            reply(plugin, event, "玩家名格式不正确");
            return null;
        }
        return requested;
    }

    private void sendInventory(HuHoBot plugin, GroupMessageEvent event, String playerName) {
        String resolvedName = resolveOnline(plugin, playerName);
        boolean online = isOnline(plugin, resolvedName);
        byte[] image = plugin.getPlayerInventoryImage(resolvedName);
        if (image != null) {
            replyWithImgBytes(plugin, event, resolvedName + " 的背包" + (online ? "" : "（离线快照）"), image);
            return;
        }
        String inventory = plugin.getPlayerInventory(resolvedName);
        if (inventory == null || inventory.trim().isEmpty()) {
            reply(plugin, event, missingSnapshotMessage(resolvedName));
        } else {
            reply(plugin, event, "=== " + QClient.escapeMarkdown(resolvedName) + " 的背包"
                + (online ? "" : "（离线快照）") + " ===\n" + inventory);
        }
    }

    private void sendEnderChest(HuHoBot plugin, GroupMessageEvent event, String playerName) {
        String resolvedName = resolveOnline(plugin, playerName);
        boolean online = isOnline(plugin, resolvedName);
        byte[] image;
        try {
            image = plugin.getPlayerEnderChestImage(resolvedName);
        } catch (Exception error) {
            plugin.log_error("末影箱渲染失败: " + error.getMessage());
            image = null;
        }
        if (image == null) {
            if (online) {
                reply(plugin, event, "渲染失败：无法生成 " + QClient.escapeMarkdown(resolvedName)
                    + " 的末影箱图片，请稍后重试");
            } else {
                reply(plugin, event, missingSnapshotMessage(resolvedName));
            }
            return;
        }
        replyWithImgBytes(plugin, event, resolvedName + " 的末影箱" + (online ? "" : "（离线快照）"), image);
    }

    private String resolveOnline(HuHoBot plugin, String playerName) {
        List<String> online = plugin.getOnlineList();
        for (String name : online) {
            if (name.equalsIgnoreCase(playerName)) return name;
        }
        return playerName;
    }

    private boolean isOnline(HuHoBot plugin, String resolvedName) {
        for (String name : plugin.getOnlineList()) {
            if (name.equalsIgnoreCase(resolvedName)) return true;
        }
        return false;
    }

    private String missingSnapshotMessage(String playerName) {
        return "暂无 " + QClient.escapeMarkdown(playerName)
            + " 的离线背包快照；玩家需在安装此版本后至少登录并退出一次";
    }

    private static Integer parseIntOrNull(String s) {
        if (s == null || s.isEmpty()) return null;
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return null; }
    }
}
