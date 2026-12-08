package agent.events.commands;

import agent.HuHoBot;
import agent.NicknameManager;
import agent.QClient;
import agent.addon.AddonManager;
import agent.onlinelist.OnlineListBridge;
import agent.onlinelist.OnlineListImageReply;
import agent.state.CommandRepositories;
import io.github.kloping.qqbot.api.v2.GroupMessageEvent;
import io.github.kloping.qqbot.entities.ex.Keyboard;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 普通群成员可使用的命令（Java 手写版）。 */
public class PublicCommands extends CommandSupport {
    private static final Pattern COLOUR = Pattern.compile("&([0-9a-fk-orA-FK-OR])");

    /**
     * 帮助列表的优先顺序：按日常使用频率估计，高频命令排在最前。
     * 未列出的命令按名称排序，排在后面。
     */
    private static final List<String> POPULAR_ORDER = Arrays.asList(
        "查在线", "绑定", "我的绑定", "motd", "执行命令", "agent", "我的背包", "聊天记录", "帮助",
        "玩家聊天", "我的末影箱", "版本", "执行", "查信息", "发信息",
        "MC显示名称", "QQ显示名称", "在线服务器", "解除绑定", "锁定", "解除锁定",
        "addons",
        "踢人", "撤回", "背包查看", "查管理", "加管理",
        "删管理", "强制解绑", "全量", "聊天状态", "聊天清空", "聊天压缩",
        "末影箱查看", "管理员执行", "添加白名单", "删除白名单", "查白名单",
        "背包物品查询", "末影箱物品查询", "添加免验证", "取消免验证",
        "newsession", "stop", "压缩", "压缩token", "压缩保留", "删除信息",
        "管理方式", "blockMotd", "unblockMotd");

    public PublicCommands() { }

    private static final class HelpRow {
        final String name;
        final String description;
        final boolean onlyAdmin;

        HelpRow(String name, String description, boolean onlyAdmin) {
            this.name = name;
            this.description = description;
            this.onlyAdmin = onlyAdmin;
        }
    }

    @Commands(command = "查信息", describe = "查询 OpenId 信息")
    public void queryInfo(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (params.trim().isEmpty()) {
            reply(plugin, event, "你的OpenId:" + userId(event) + "\n群的OpenId:" + groupId(event));
            return;
        }
        if (!requireAdmin(plugin, event)) return;
        // 认证命令已移除：这里只保留管理员查询 OpenId 的用途。
    }

    @Commands(command = "发信息", describe = "发送消息到游戏服务器")
    public void sendGameMessage(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (params.trim().isEmpty()) return;
        String filtered = plugin.auditText(params);
        if (plugin.getChatFormat().getPostChat()) {
            // 绑定：如果发送者绑定了角色，使用游戏ID作为发送者名
            String senderId = userId(event);
            agent.datapack.BindingInfo binding = CommandRepositories.bindings.getBinding(senderId);
            String senderName;
            if (binding != null) {
                if ("MC".equals(binding.getMcDisplayNameMode())) {
                    senderName = binding.getPlayerNames().get(0);
                } else {
                    String qqName = binding.getQqUsername();
                    if (qqName == null || qqName.isEmpty()) qqName = NicknameManager.getNickname(senderId);
                    senderName = qqName != null ? qqName : senderId;
                }
            } else {
                String nick = NicknameManager.getNickname(senderId);
                senderName = nick != null ? nick : senderId;
            }
            String formatted = plugin.formatGroupMessage(senderName, filtered);
            Matcher m = COLOUR.matcher(formatted);
            StringBuffer colored = new StringBuffer();
            while (m.find()) {
                m.appendReplacement(colored, "§" + m.group(1).toLowerCase());
            }
            m.appendTail(colored);
            plugin.broadcastMessage(colored.toString());
        } else {
            sendMessage(event, "群聊转发功能已关闭");
        }
    }

    @Commands(command = "查在线", describe = "查询在线玩家列表")
    public void queryOnline(HuHoBot plugin, GroupMessageEvent event, String params) {
        String requested = params.trim();
        // 本地渲染支持分页：/查在线 [页码]，缺省为第 1 页
        Integer requestedPage = null;
        if (requested.isEmpty()) {
            requestedPage = 1;
        } else {
            try { requestedPage = Integer.parseInt(requested); } catch (NumberFormatException ignored) { }
        }
        if (requestedPage == null || requestedPage < 1) {
            reply(plugin, event, "用法: /查在线 [页码]\n示例: /查在线 1");
            return;
        }
        final HuHoBot pl = plugin;
        final GroupMessageEvent ev = event;
        // 平台支持本地渲染时（Spigot/Paper），优先发送本地渲染的在线列表图片
        boolean handled = OnlineListBridge.handle(groupId(event), requestedPage, new OnlineListImageReply() {
            @Override
            public void image(byte[] png) {
                replyWithImgBytes(pl, ev, " ", png);
            }

            @Override
            public void text(String message) {
                reply(pl, ev, message);
            }

            @Override
            public void busy() {
                reply(pl, ev, "在线列表正在生成，请稍候再试。");
            }

            @Override
            public void outOfRange(int page, int totalPages) {
                reply(pl, ev, "没有第 " + page + " 页，当前共 " + totalPages + " 页。");
            }

            @Override
            public void failed(String message) {
                pl.log_warning("查在线图片发送失败: " + message);
                reply(pl, ev, "在线列表生成或发送失败，请稍后再试。");
            }
        });
        if (handled) return;

        List<String> onlineList = plugin.getOnlineList();
        agent.provider.Motd motd = plugin.getMotd();
        long timestampSeconds = System.currentTimeMillis() / 1000;
        String imgUrl = motd.getApi()
            .replace("{ip}", motd.getServerIP())
            .replace("{port}", String.valueOf(motd.getServerPort())) + "&" + timestampSeconds;

        if (!motd.getUseMarkdown()) {
            StringBuilder formattedPlayerList = new StringBuilder();
            for (int i = 0; i < onlineList.size(); i++) {
                if (i > 0) formattedPlayerList.append('\n');
                formattedPlayerList.append(onlineList.get(i));
            }
            String formatedText = plugin.applyPlaceholders(null,
                motd.getText()
                    .replace("{online}", String.valueOf(onlineList.size()))
                    .replace("{players}", formattedPlayerList.toString()));
            if (motd.getPostImg()) {
                replyWithImg(plugin, event, formatedText, imgUrl);
            } else {
                reply(plugin, event, formatedText);
            }
            return;
        }
        // 开启 Markdown
        String markdown = plugin.getMarkdown("queryOnline");
        if (markdown == null) {
            sendMessage(event, "未找到 Markdown 模板：queryOnline");
            return;
        }
        StringBuilder formattedPlayerList = new StringBuilder();
        for (int index = 0; index < onlineList.size(); index++) {
            if (index > 0) formattedPlayerList.append('\n');
            formattedPlayerList.append(index + 1).append(". **")
                .append(QClient.escapeMarkdown(onlineList.get(index))).append("**");
        }
        markdown = plugin.applyPlaceholders(null,
            markdown
                .replace("{{.server}}", plugin.getServerName())
                .replace("{{.img_url}}", imgUrl)
                .replace("{{.player}}", formattedPlayerList.toString())
                .replace("{{.online_num}}", String.valueOf(onlineList.size())));
        plugin.replyMarkdown(event, markdown, null);
    }

    @Commands(command = "在线服务器", describe = "查看已连接服务器")
    public void queryServers(HuHoBot plugin, GroupMessageEvent event, String params) {
        reply(plugin, event, "当前已连接服务器：" + plugin.getBotName());
    }

    @Commands(command = "我的绑定", describe = "查看我的绑定角色卡片")
    public void myBindingCard(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (!plugin.isBindingCardEnabled()) {
            reply(plugin, event, "绑定卡片功能未开启：请在 config.yml 将 binding.card.enabled 设为 true");
            return;
        }
        String userId = getSenderOpenId(event);
        if (userId.trim().isEmpty()) {
            reply(plugin, event, "无法识别发送者。");
            return;
        }
        byte[] png = plugin.getBindingCardImage(userId);
        if (png == null) {
            reply(plugin, event, "你还没有绑定角色，先发「绑定 <游戏ID>」完成绑定。");
            return;
        }
        replyWithImgBytes(plugin, event, "我的绑定", png);
    }

    @Commands(command = "玩家信息", describe = "查看指定玩家的战斗与在线统计卡片，用法：玩家信息 <玩家名>")
    public void playerInfo(HuHoBot plugin, GroupMessageEvent event, String params) {
        String name = params.trim();
        if (name.isEmpty() || name.contains(" ")) {
            reply(plugin, event, "用法：玩家信息 <我的世界玩家名>");
            return;
        }
        byte[] png = plugin.getPlayerInfoCardImage(name);
        if (png == null) {
            reply(plugin, event, "未找到玩家 " + name + " 的记录（该玩家需至少进服一次，且服务器已开启统计）。");
            return;
        }
        replyWithImgBytes(plugin, event, "玩家信息 · " + name, png);
    }

    @Commands(command = "帮助", describe = "查看所有命令帮助（点按钮自动填入命令）")
    public void help(HuHoBot plugin, GroupMessageEvent event, String params) {
        int requestedPage = 1;
        try {
            requestedPage = Math.max(Integer.parseInt(params.trim()), 1);
        } catch (NumberFormatException ignored) { }

        // 收集三处命令，按 key 去重并保留优先级最高的来源
        Map<String, kotlin.Pair<RegisteredCommand, String>> addonCmdMap = new LinkedHashMap<>();
        for (agent.addon.Addon addon : AddonManager.allAddons()) {
            for (RegisteredCommand cmd : AddonManager.commandsOf(addon.name)) {
                if (!addonCmdMap.containsKey(cmd.command)) {
                    addonCmdMap.put(cmd.command, new kotlin.Pair<>(cmd, addon.name));
                }
            }
        }
        Map<String, agent.provider.CustomCommandDetail> customCmdMap = new LinkedHashMap<>();
        for (agent.provider.CustomCommandDetail detail : CustomCommandRegistry.snapshot()) {
            customCmdMap.put(detail.getKey(), detail);
        }
        Map<String, RegisteredCommand> builtInCmdMap = new LinkedHashMap<>();
        for (RegisteredCommand cmd : BaseCommand.allCommands()) {
            builtInCmdMap.put(cmd.command, cmd);
        }

        // 优先级：扩展 > 内置 > 自定义
        Set<String> addonKeys = addonCmdMap.keySet();
        Set<String> builtInKeys = new HashSet<>();
        for (String key : builtInCmdMap.keySet()) {
            if (!addonKeys.contains(key)) builtInKeys.add(key);
        }
        Set<String> customKeys = new HashSet<>();
        for (String key : customCmdMap.keySet()) {
            if (!addonKeys.contains(key) && !builtInKeys.contains(key)) customKeys.add(key);
        }

        List<HelpRow> rows = new ArrayList<>();
        for (String key : builtInKeys) {
            RegisteredCommand cmd = builtInCmdMap.get(key);
            rows.add(new HelpRow(cmd.command, cmd.describe, cmd.onlyAdmin));
        }
        for (String key : customKeys) {
            agent.provider.CustomCommandDetail cmd = customCmdMap.get(key);
            rows.add(new HelpRow(cmd.getKey(), cmd.getCommand() + "（自定义）", cmd.getPermission() > 0));
        }
        for (kotlin.Pair<RegisteredCommand, String> pair : addonCmdMap.values()) {
            RegisteredCommand cmd = pair.getFirst();
            String addonName = pair.getSecond();
            rows.add(new HelpRow(cmd.command, cmd.describe + "（扩展：" + addonName + "）", cmd.onlyAdmin));
        }

        // 管理员命令只展示给管理员；非管理员连按钮也看不到
        boolean admin = isAdmin(plugin, event);
        List<HelpRow> visible = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (HelpRow row : rows) {
            if (row.onlyAdmin && !admin) continue;
            if (!seen.add(row.name)) continue;
            visible.add(row);
        }
        final Map<String, Integer> rankIndex = new LinkedHashMap<>();
        for (int i = 0; i < POPULAR_ORDER.size(); i++) rankIndex.put(POPULAR_ORDER.get(i), i);
        visible.sort(Comparator
            .comparingInt((HelpRow row) -> rankIndex.containsKey(row.name) ? rankIndex.get(row.name) : Integer.MAX_VALUE)
            .thenComparing(row -> row.name));
        if (visible.isEmpty()) {
            reply(plugin, event, "当前没有可用命令。");
            return;
        }

        // 每页 12 个命令（3 行 × 4 按钮），再占一行翻页按钮
        int pageSize = 12;
        int totalPages = (visible.size() + pageSize - 1) / pageSize;
        int page = Math.min(requestedPage, totalPages);
        int fromIndex = (page - 1) * pageSize;
        int toIndex = Math.min(fromIndex + pageSize, visible.size());
        List<HelpRow> slice = visible.subList(fromIndex, toIndex);

        StringBuilder md = new StringBuilder();
        md.append("# HuHoBot 命令帮助（第 ").append(page).append('/').append(totalPages).append(" 页）\n\n");
        md.append("点下方按钮会把命令填进输入框，确认后发送即可。\n\n");
        for (HelpRow row : slice) {
            String permission = row.onlyAdmin ? "管理员" : "公开";
            md.append("- **/").append(row.name).append("** — ").append(row.description)
                .append("（").append(permission).append("）\n");
        }

        // 指令按钮（type=2）：客户端自动把 @机器人 + data 插入输入框，用户确认后发送。
        Keyboard.KeyboardBuilder builder = Keyboard.KeyboardBuilder.create();
        Keyboard.RowBuilder rowBuilder = builder.addRow();
        for (int index = 0; index < slice.size(); index++) {
            HelpRow row = slice.get(index);
            if (index > 0 && index % 4 == 0) {
                rowBuilder.build();
                rowBuilder = builder.addRow();
            }
            String label = row.name.length() <= 10 ? row.name : row.name.substring(0, 9) + "…";
            rowBuilder.addButton()
                .setLabel(label)
                .setStyle(1)
                .setActionType(2)
                .setActionData("/" + row.name)
                .setActionEnter(false)
                .setPermissionType(2)
                .setUnSupportTips("请升级QQ客户端后再操作")
                .build();
        }
        rowBuilder.build();

        if (totalPages > 1) {
            Keyboard.RowBuilder nav = builder.addRow();
            if (page > 1) {
                nav.addButton()
                    .setLabel("上一页")
                    .setStyle(0)
                    .setActionType(2)
                    .setActionData("/帮助 " + (page - 1))
                    .setActionEnter(false)
                    .setPermissionType(2)
                    .build();
            }
            if (page < totalPages) {
                nav.addButton()
                    .setLabel("下一页")
                    .setStyle(0)
                    .setActionType(2)
                    .setActionData("/帮助 " + (page + 1))
                    .setActionEnter(false)
                    .setPermissionType(2)
                    .build();
            }
            nav.build();
        }

        String text = md.toString().replaceAll("\\s+$", "");
        plugin.replyMarkdownPersistent(event, text, builder.build());
    }

    @Commands(command = "执行", describe = "执行自定义命令")
    public void runCustomCommand(HuHoBot plugin, GroupMessageEvent event, String params) {
        if (params.trim().isEmpty()) {
            sendMessage(event, "参数不正确");
            return;
        }
        executeCustomCommand(plugin, event, params, isAdmin(plugin, event));
    }

    @Commands(command = "addons", describe = "查看已安装的扩展")
    public void listAddons(HuHoBot plugin, GroupMessageEvent event, String params) {
        List<agent.addon.Addon> addons = AddonManager.allAddons();
        if (addons.isEmpty()) {
            reply(plugin, event, "当前没有已安装的扩展。");
            return;
        }
        StringBuilder md = new StringBuilder();
        md.append("# 已安装的扩展\n\n");
        md.append("| 名称 | 版本 | 说明 | 作者 | 命令数 |\n");
        md.append("| --- | --- | --- | --- | --- |\n");
        for (agent.addon.Addon addon : addons) {
            int cmdCount = AddonManager.commandsOf(addon.name).size();
            String desc = addon.description.isEmpty() ? "-" : addon.description;
            String author = addon.author.isEmpty() ? "-" : addon.author;
            md.append("| ").append(addon.name).append(" | ").append(addon.version)
                .append(" | ").append(desc).append(" | ").append(author)
                .append(" | ").append(cmdCount).append(" |\n");
        }
        plugin.replyMarkdown(event, md.toString().replaceAll("\\s+$", ""), null);
    }

    private static String getSenderOpenId(GroupMessageEvent event) {
        try {
            if (event.getSender() != null) {
                String openid = event.getSender().getOpenid();
                if (openid != null && !openid.isEmpty()) return openid;
                String id = event.getSender().getId();
                if (id != null) return id;
            }
        } catch (Throwable ignored) { }
        return "";
    }
}
