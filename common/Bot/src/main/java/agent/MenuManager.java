package agent;

import agent.events.commands.RegisteredCommand;
import agent.provider.BotShared;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import io.github.kloping.qqbot.Start0;
import io.github.kloping.qqbot.Starter;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** QQ 群指令面板同步：支持按群独立配置，复用受管面板避免重复创建（Java 手写版）。 */
public final class MenuManager {
    private static final String API_BASE = "https://api.sgroup.qq.com";
    /** 受管面板 remark 前缀。QQ 官方对 remark 有长度限制，前缀务必保持精简。 */
    private static final String PANEL_REMARK = "HuHoBot 指令面板";
    /** v1.21.0 曾使用过更长前缀；同步时一并识别，避免升级后重复创建。 */
    private static final String LEGACY_PANEL_REMARK = "HuHoBot Penguin 指令面板";
    private static final int MAX_ITEMS = 20;
    private static final int MAX_NAME_DISPLAY_WIDTH = 14;
    private static final int MAX_DESCRIPTION_DISPLAY_WIDTH = 30;
    private static final int MAX_TARGETS_PER_REQUEST = 20;
    private static final int MAX_DUPLICATE_DELETES_PER_SYNC = 10;
    /** 官方文档：指令面板写操作限频 10 QPM。 */
    private static final long PANEL_UPDATE_RETRY_DELAY_MS = 1_000L;

    /** 自动同步与手动重建都会改写平台上的面板，必须串行。 */
    private static final Object PANEL_LOCK = new Object();

    private MenuManager() { }

    /** 面板档案。 */
    private static final class PanelProfile {
        final String signature;
        final String remark;
        final List<JSONObject> items;
        final List<String> groups = new ArrayList<>();
        /** true = QQ 全局面板（target_type=all），覆盖所有群。 */
        final boolean allTargets;

        PanelProfile(String signature, String remark, List<JSONObject> items, boolean allTargets) {
            this.signature = signature;
            this.remark = remark;
            this.items = items;
            this.allTargets = allTargets;
        }
    }

    /** rebuildGroupPanel 的结果。 */
    public static final class RebuildResult {
        public final boolean ok;
        public final String message;

        public RebuildResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }

        public boolean isOk() { return ok; }
        public String getMessage() { return message; }
    }

    public static void syncGroupPanels(Starter starter, List<String> groupOpenIds,
                                       Collection<RegisteredCommand> allBuiltInCommands,
                                       Collection<RegisteredCommand> customCommands) {
        synchronized (PANEL_LOCK) {
            HuHoBot plugin = BotShared.getPlugin();
            if (plugin == null) return;
            List<String> groups = new ArrayList<>();
            for (String id : groupOpenIds) {
                String trimmed = id.trim();
                if (!trimmed.isEmpty() && !groups.contains(trimmed)) groups.add(trimmed);
            }
            if (groups.isEmpty()) {
                plugin.log_warning("面板同步跳过: 未配置群 OpenId");
                return;
            }
            try {
                String authHeader = authHeader(starter);
                if (authHeader == null) {
                    plugin.log_warning("面板同步跳过: accessToken 为空");
                    return;
                }
                boolean allMode = true;
                for (String group : groups) {
                    if (agent.state.GroupCommandConfigStore.hasOverrides(group)) { allMode = false; break; }
                }
                if (allMode) {
                    plugin.log_info("所有配置群均无单独面板覆盖：使用 QQ 全局面板（target_type=all），"
                        + "未写进配置的群也会显示默认面板");
                }
                Map<String, PanelProfile> profiles = buildProfiles(plugin, groups, allBuiltInCommands, customCommands);

                if (profiles.isEmpty()) {
                    // 防御：绝不因为"这次算不出面板条目"而清理旧面板（issue #36）。
                    plugin.log_warning("面板同步跳过: 所有群都没有可推送的命令条目"
                        + "（请检查 commands.<命令>.pushMenu 与 enable 配置），保留现有面板不动");
                    return;
                }

                List<PanelRecord> allPanels = listPanels(authHeader, "group");
                List<PanelRecord> managed = new ArrayList<>();
                for (PanelRecord panel : allPanels) {
                    if (isManagedRemark(panel.remark)) managed.add(panel);
                }
                Map<String, PanelRecord> managedByRemark = new LinkedHashMap<>();
                for (PanelRecord panel : managed) managedByRemark.putIfAbsent(panel.remark, panel);
                Set<String> usedPanelIds = new HashSet<>();
                int[] succeededProfiles = { 0 };

                for (PanelProfile profile : profiles.values()) {
                    // 逐个 profile 隔离：一个失败不拖垮其余面板
                    try {
                        String expectedType = profile.allTargets ? "all" : "specific";
                        PanelRecord summary = managedByRemark.get(profile.remark);
                        PanelRecord existing = null;
                        if (summary != null && expectedType.equals(summary.targetType)) {
                            existing = getPanel(authHeader, summary.id) != null ? getPanel(authHeader, summary.id) : summary;
                        }
                        String panelId;
                        if (existing != null) {
                            updatePanelWithVersion(authHeader, existing, profile.items, null);
                            if (!"all".equals(existing.targetType)) {
                                syncPanelTargets(authHeader, existing, profile.groups);
                            }
                            panelId = existing.id;
                        } else {
                            panelId = createPanelForGroups(authHeader, profile.remark, profile.items,
                                profile.groups, profile.allTargets);
                        }
                        if (panelId != null) {
                            usedPanelIds.add(panelId);
                            succeededProfiles[0]++;
                            plugin.log_info("指令面板已同步 (" + profile.remark + ", panel_id=" + panelId
                                + ", commands=" + profile.items.size() + ", groups=" + profile.groups.size() + ")");
                        } else {
                            plugin.log_warning("指令面板注册失败（" + profile.remark + "）: 未获取到 panel_id");
                            if (reuseOrphanPanel(authHeader, managed, usedPanelIds, profile)) succeededProfiles[0]++;
                        }
                    } catch (Exception error) {
                        plugin.log_error("指令面板 " + profile.remark + " 同步失败: " + error.getMessage()
                            + "（保留现有面板）");
                        try {
                            if (reuseOrphanPanel(authHeader, managed, usedPanelIds, profile)) succeededProfiles[0]++;
                        } catch (Throwable retryError) {
                            plugin.log_error("指令面板 " + profile.remark + " 回退复用也失败: " + retryError.getMessage());
                        }
                    }
                    // QQ 写操作限频 10 QPM，多面板时主动留间隔
                    if (profiles.size() > 1) Thread.sleep(700);
                }

                if (succeededProfiles[0] == 0) {
                    // 全部 profile 都失败：保留旧面板
                    plugin.log_warning("指令面板同步全部失败，保留现有面板不变（可稍后手动重载重试）");
                    return;
                }

                // 清理不再使用的受管面板。只有本轮至少有一个面板成功落地时才清理。
                List<PanelRecord> stale = new ArrayList<>();
                for (PanelRecord panel : managed) {
                    if (!usedPanelIds.contains(panel.id)) stale.add(panel);
                }
                int deleted = 0;
                for (PanelRecord panel : stale) {
                    if (deleted >= MAX_DUPLICATE_DELETES_PER_SYNC) break;
                    try { deletePanel(authHeader, panel.id); } catch (Throwable ignored) { }
                    deleted++;
                    if (profiles.size() + stale.size() > 1) Thread.sleep(700);
                }
                if (stale.size() > MAX_DUPLICATE_DELETES_PER_SYNC) {
                    plugin.log_warning("检测到 " + stale.size() + " 个待清理的历史指令面板，本次已清理 "
                        + MAX_DUPLICATE_DELETES_PER_SYNC + " 个；下次同步会继续清理");
                }
            } catch (Exception error) {
                plugin.log_error("指令面板同步失败: " + error.getMessage() + "（现有面板已保留，不会导致面板消失）");
            }
        }
    }

    public static void syncGroupPanels(Starter starter, List<String> groupOpenIds,
                                       Collection<RegisteredCommand> allBuiltInCommands) {
        syncGroupPanels(starter, groupOpenIds, allBuiltInCommands, new ArrayList<>());
    }

    /** 删掉某个群所用的受管面板并按当前配置重建（WebUI「重新同步本群面板」）。 */
    public static RebuildResult rebuildGroupPanel(Starter starter, String groupOpenId, List<String> groupOpenIds,
                                                  Collection<RegisteredCommand> allBuiltInCommands,
                                                  Collection<RegisteredCommand> customCommands) {
        synchronized (PANEL_LOCK) {
            HuHoBot plugin = BotShared.getPlugin();
            if (plugin == null) return new RebuildResult(false, "插件尚未初始化");
            List<String> groups = new ArrayList<>();
            for (String id : groupOpenIds) {
                String trimmed = id.trim();
                if (!trimmed.isEmpty() && !groups.contains(trimmed)) groups.add(trimmed);
            }
            if (!groups.contains(groupOpenId)) {
                return new RebuildResult(false, "这个群不在 bot.groups 中，无法同步面板");
            }
            String authHeader = authHeader(starter);
            if (authHeader == null) return new RebuildResult(false, "QQ 机器人尚未鉴权，连上后再试");
            PanelProfile profile = null;
            for (PanelProfile candidate : buildProfiles(plugin, groups, allBuiltInCommands, customCommands).values()) {
                if (candidate.groups.contains(groupOpenId)) { profile = candidate; break; }
            }
            if (profile == null) {
                return new RebuildResult(false, "这个群没有可显示在面板上的指令，没有面板可同步");
            }
            try {
                List<PanelRecord> old = new ArrayList<>();
                for (PanelRecord panel : listPanels(authHeader, "group")) {
                    if (profile.remark.equals(panel.remark)) old.add(panel);
                }
                for (PanelRecord panel : old) {
                    deletePanel(authHeader, panel.id);
                    Thread.sleep(700);
                }
                String panelId = createPanelForGroups(authHeader, profile.remark, profile.items,
                    profile.groups, profile.allTargets);
                if (panelId == null) {
                    plugin.log_warning("重建指令面板失败（群 " + groupOpenId + "）：未获取到 panel_id");
                    return new RebuildResult(false, "QQ 平台没有返回新面板 ID，请稍后再试");
                }
                String scope;
                if (profile.allTargets) scope = "全局面板，所有群共用";
                else if (profile.groups.size() > 1) scope = "与另外 " + (profile.groups.size() - 1) + " 个群共用";
                else scope = "本群独用";
                plugin.log_info("指令面板已删掉重建（群 " + groupOpenId + "，删旧 " + old.size()
                    + " 个，新 panel_id=" + panelId + "，commands=" + profile.items.size() + "，" + scope + "）");
                return new RebuildResult(true, "面板已重新建好（" + profile.items.size() + " 项，" + scope
                    + "）；在群里退出聊天再进入就能看到");
            } catch (Exception error) {
                plugin.log_error("重建指令面板失败（群 " + groupOpenId + "）: " + error.getMessage());
                return new RebuildResult(false, "QQ 平台没有接受：" + error.getMessage());
            }
        }
    }

    public static RebuildResult rebuildGroupPanel(Starter starter, String groupOpenId, List<String> groupOpenIds,
                                                  Collection<RegisteredCommand> allBuiltInCommands) {
        return rebuildGroupPanel(starter, groupOpenId, groupOpenIds, allBuiltInCommands, new ArrayList<>());
    }

    private static String authHeader(Starter starter) {
        try {
            Start0 start0 = starter.APPLICATION.INSTANCE.getContextManager().getContextEntity(Start0.class);
            Object accessToken = start0.getAccessToken();
            return accessToken != null ? "QQBot " + accessToken : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 按群的有效配置分组：相同配置共享一个面板。 */
    private static Map<String, PanelProfile> buildProfiles(HuHoBot plugin, List<String> groups,
                                                           Collection<RegisteredCommand> allBuiltInCommands,
                                                           Collection<RegisteredCommand> customCommands) {
        boolean allMode = true;
        for (String group : groups) {
            if (agent.state.GroupCommandConfigStore.hasOverrides(group)) { allMode = false; break; }
        }
        Map<String, PanelProfile> profiles = new LinkedHashMap<>();
        for (String groupId : groups) {
            List<JSONObject> items = buildItemsForGroup(plugin, groupId, allBuiltInCommands, customCommands);
            if (items.isEmpty()) {
                // 群覆盖把面板清空时回退默认（全局）面板配置
                List<RegisteredCommand> filtered = new ArrayList<>();
                for (RegisteredCommand cmd : allBuiltInCommands) {
                    Boolean enabled = plugin.getCommandList().get(cmd.command);
                    Boolean menu = plugin.getCommandMenuList().get(cmd.command);
                    if (!Boolean.FALSE.equals(enabled) && !Boolean.FALSE.equals(menu)) filtered.add(cmd);
                }
                List<JSONObject> fallback = buildItems(filtered, customCommands,
                    plugin.getCommandMenuPriorities(), plugin.showAdminCommandsInMenu());
                if (!fallback.isEmpty()) {
                    plugin.log_warning("群 " + groupId + " 的自定义面板配置为空，已回退默认面板");
                    items = fallback;
                }
            }
            if (items.isEmpty()) continue;
            List<JSONObject> limited = items.size() > MAX_ITEMS ? items.subList(0, MAX_ITEMS) : items;
            String signature = panelSignature(limited, plugin.showAdminCommandsInMenu(groupId));
            PanelProfile profile = profiles.get(signature);
            if (profile == null) {
                profile = new PanelProfile(signature, PANEL_REMARK + " #" + signature, limited, allMode);
                profiles.put(signature, profile);
            }
            profile.groups.add(groupId);
        }
        return profiles;
    }

    private static boolean isManagedRemark(String remark) {
        return PANEL_REMARK.equals(remark)
            || LEGACY_PANEL_REMARK.equals(remark)
            || remark.startsWith(LEGACY_PANEL_REMARK + " #")
            || "HuHoBot 指令面板".equals(remark)
            || remark.startsWith(PANEL_REMARK + " #");
    }

    private static String panelSignature(List<JSONObject> items, boolean showAdminCommands) {
        StringBuilder raw = new StringBuilder();
        raw.append(showAdminCommands ? '1' : '0');
        for (JSONObject item : items) {
            raw.append('|').append(item.getString("name"));
            raw.append(':').append(item.getString("desc"));
            raw.append(':').append(item.getBooleanValue("only_admin"));
        }
        int h = 0x811c9dc5;
        for (byte b : raw.toString().getBytes(StandardCharsets.UTF_8)) {
            h = h ^ (b & 0xff);
            h *= 0x01000193;
        }
        String hex = Long.toHexString(h & 0xffffffffL);
        while (hex.length() < 8) hex = "0" + hex;
        return hex;
    }

    /** 创建失败的降级路径：从受管面板里挑一个本轮未被认领的，原位改成当前 profile 的内容。 */
    private static boolean reuseOrphanPanel(String authHeader, List<PanelRecord> managed,
                                            Set<String> usedPanelIds, PanelProfile profile) {
        HuHoBot plugin = BotShared.getPlugin();
        if (plugin == null) return false;
        String expectedType = profile.allTargets ? "all" : "specific";
        PanelRecord orphan = null;
        for (PanelRecord panel : managed) {
            if (!usedPanelIds.contains(panel.id) && expectedType.equals(panel.targetType)) {
                orphan = panel;
                break;
            }
        }
        if (orphan == null) {
            plugin.log_warning("指令面板 " + profile.remark + " 创建失败且没有可复用的受管面板；"
                + "现有面板保持原样（如 QQ 端面板数达 20 上限，请到开放平台清理旧面板后重试）");
            return false;
        }
        PanelRecord full = getPanel(authHeader, orphan.id) != null ? getPanel(authHeader, orphan.id) : orphan;
        updatePanelWithVersion(authHeader, full, profile.items, profile.remark);
        if (!"all".equals(full.targetType)) {
            syncPanelTargets(authHeader, full, profile.groups);
        }
        usedPanelIds.add(full.id);
        plugin.log_warning("指令面板创建失败，已回退复用现有受管面板（panel_id=" + full.id
            + " → " + profile.remark + "）");
        return true;
    }

    private static String createPanelForGroups(String authHeader, String remark, List<JSONObject> items,
                                               List<String> groups, boolean allTargets) {
        // 全局面板（target_type=all）覆盖所有群，官方不支持对它做关联对象的增删。
        JSONObject panelBody = new JSONObject();
        panelBody.put("scope", "group");
        if (allTargets) {
            panelBody.put("target_type", "all");
        } else {
            panelBody.put("target_type", "specific");
            panelBody.put("group_openids", new JSONArray(new ArrayList<>(
                groups.subList(0, Math.min(groups.size(), MAX_TARGETS_PER_REQUEST)))));
        }
        panelBody.put("panel", panelPayload(items, null, remark));
        String panelId = createPanel(authHeader, panelBody);
        if (panelId == null) return null;
        if (!allTargets && groups.size() > MAX_TARGETS_PER_REQUEST) {
            for (int i = MAX_TARGETS_PER_REQUEST; i < groups.size(); i += MAX_TARGETS_PER_REQUEST) {
                int end = Math.min(i + MAX_TARGETS_PER_REQUEST, groups.size());
                updateTargets(authHeader, panelId, "add", groups.subList(i, end));
            }
        }
        return panelId;
    }

    private static List<JSONObject> buildItemsForGroup(HuHoBot plugin, String groupId,
                                                       Collection<RegisteredCommand> allBuiltInCommands,
                                                       Collection<RegisteredCommand> customCommands) {
        Map<String, Boolean> commandList = plugin.getCommandList(groupId);
        Map<String, Boolean> menuList = plugin.getCommandMenuList(groupId);
        Map<String, Integer> priorities = plugin.getCommandMenuPriorities(groupId);
        // 使用量排序：管理员未配置优先级、且该群累计使用达阈值时，按实际使用次数降序
        if (priorities.isEmpty()
            && agent.state.CommandUsageTracker.shouldSortByUsage(groupId)) {
            Map<String, Long> usage = agent.state.CommandUsageTracker.usageSnapshot(groupId);
            priorities = new java.util.LinkedHashMap<>();
            int rank = 0;
            for (Map.Entry<String, Long> e : usage.entrySet()) {
                priorities.put(e.getKey(), rank++);
            }
        }
        boolean showAdminCommands = plugin.showAdminCommandsInMenu(groupId);
        List<RegisteredCommand> builtIn = new ArrayList<>();
        for (RegisteredCommand cmd : allBuiltInCommands) {
            if (!Boolean.FALSE.equals(commandList.get(cmd.command))
                && !Boolean.FALSE.equals(menuList.get(cmd.command))) {
                builtIn.add(cmd);
            }
        }
        return buildItems(builtIn, customCommands, priorities, showAdminCommands);
    }

    private static List<JSONObject> buildItems(Collection<RegisteredCommand> builtInCommands,
                                               Collection<RegisteredCommand> customCommands,
                                               Map<String, Integer> priorities,
                                               boolean showAdminCommands) {
        HuHoBot plugin = BotShared.getPlugin();
        List<JSONObject> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<RegisteredCommand> all = new ArrayList<>();
        all.addAll(builtInCommands);
        all.addAll(customCommands);
        // 数值优先级由 WebUI 配置；相同优先级时公开命令优先。
        all.sort(Comparator
            .comparingInt((RegisteredCommand cmd) -> priorities.containsKey(cmd.command)
                ? priorities.get(cmd.command)
                : ("agent".equals(cmd.command) ? 0 : 100))
            .thenComparingInt(cmd -> cmd.onlyAdmin ? 1 : 0)
            .thenComparing(cmd -> cmd.command));
        for (RegisteredCommand command : all) {
            String name = command.command.trim();
            if (name.isEmpty()) continue;
            // 命令映射/切换：被切换掉的原名不再出现在面板
            if (agent.state.CommandMappingStore.isHidden(name)) continue;
            String displayName = agent.state.CommandMappingStore.displayName(name);
            if (!seen.add(displayName.toLowerCase())) continue;
            if (displayWidth(displayName) > MAX_NAME_DISPLAY_WIDTH) {
                // 面板中的 name 就是实际插入输入框的命令，截断会生成不可用命令，因此跳过。
                if (plugin != null) {
                    plugin.log_warning("命令面板跳过 '" + displayName
                        + "': 名称显示宽度超过 " + MAX_NAME_DISPLAY_WIDTH);
                }
                continue;
            }
            String originalDescription = command.describe.trim();
            String description = truncateDisplayWidth(originalDescription, MAX_DESCRIPTION_DISPLAY_WIDTH);
            if (!description.equals(originalDescription) && plugin != null) {
                plugin.log_warning("命令 '" + name + "' 的面板描述超过显示宽度 "
                    + MAX_DESCRIPTION_DISPLAY_WIDTH + "，已自动截短");
            }
            JSONObject item = new JSONObject();
            item.put("type", "command");
            item.put("name", name);
            item.put("desc", description);
            item.put("only_admin", command.onlyAdmin && !showAdminCommands);
            result.add(item);
        }
        return result;
    }

    /** QQ 面板按显示宽度计数：ASCII 为 1，其他 Unicode 码点为 2。 */
    private static int displayWidth(String value) {
        int width = 0;
        int offset = 0;
        while (offset < value.length()) {
            int codePoint = value.codePointAt(offset);
            width += codePoint <= 0x7f ? 1 : 2;
            offset += Character.charCount(codePoint);
        }
        return width;
    }

    private static String truncateDisplayWidth(String value, int maximumWidth) {
        if (displayWidth(value) <= maximumWidth) return value;
        StringBuilder result = new StringBuilder();
        int width = 0;
        int offset = 0;
        while (offset < value.length()) {
            int codePoint = value.codePointAt(offset);
            int codePointWidth = codePoint <= 0x7f ? 1 : 2;
            if (width + codePointWidth > maximumWidth) break;
            result.appendCodePoint(codePoint);
            width += codePointWidth;
            offset += Character.charCount(codePoint);
        }
        return result.toString();
    }

    private static JSONObject panelPayload(List<JSONObject> items, Integer version, String remark) {
        JSONObject out = new JSONObject();
        out.put("remark", remark);
        out.put("items", new JSONArray(new ArrayList<>(items)));
        // 原位更新必须带上读到的当前版本号，否则 QQ 侧按乐观并发判定为 30019。
        if (version != null) out.put("version", version);
        return out;
    }

    /** 完整分页读取；旧实现只看第一页，历史面板可能因此永远无法被清理。 */
    private static List<PanelRecord> listPanels(String authHeader, String scope) {
        List<PanelRecord> result = new ArrayList<>();
        String cursor = null;
        int page = 0;
        do {
            String cursorQuery = "";
            if (cursor != null && !cursor.trim().isEmpty()) {
                try {
                    cursorQuery = "&cursor=" + URLEncoder.encode(cursor, "UTF-8");
                } catch (java.io.UnsupportedEncodingException ignored) { }
            }
            ApiResponse response = request("GET",
                "/v2/panels?scope=" + scope + "&limit=50" + cursorQuery, authHeader, null);
            response.requireSuccess("查询指令面板");
            JSONObject root = JSON.parseObject(response.body) != null ? JSON.parseObject(response.body) : new JSONObject();
            JSONObject container = root.getJSONObject("data") != null ? root.getJSONObject("data") : root;
            JSONArray records = container.getJSONArray("records") != null ? container.getJSONArray("records") : new JSONArray();
            for (int index = 0; index < records.size(); index++) {
                JSONObject value = records.getJSONObject(index);
                if (value == null) continue;
                PanelRecord record = parsePanelRecord(value);
                if (record == null) continue;
                // 部分接口版本的列表只返回 panel_id；取详情后才能识别受管面板。
                if (record.remark.trim().isEmpty()) {
                    PanelRecord detail = getPanel(authHeader, record.id);
                    result.add(detail != null ? detail : record);
                } else {
                    result.add(record);
                }
            }
            String nextCursor = container.getString("next_cursor");
            cursor = nextCursor != null && !nextCursor.trim().isEmpty() ? nextCursor : null;
            boolean isEnd = container.getBoolean("is_end") != null && container.getBoolean("is_end");
            page++;
            if (isEnd || cursor == null || page >= 20) break;
        } while (true);
        // distinctBy id
        Set<String> seen = new LinkedHashSet<>();
        List<PanelRecord> distinct = new ArrayList<>();
        for (PanelRecord record : result) {
            if (seen.add(record.id)) distinct.add(record);
        }
        return distinct;
    }

    private static PanelRecord parsePanelRecord(JSONObject value) {
        String id = value.getString("panel_id");
        if (id == null) return null;
        JSONObject panel = value.getJSONObject("panel");
        String remarkRaw = panel != null && panel.getString("remark") != null
            ? panel.getString("remark")
            : (value.getString("remark") != null ? value.getString("remark") : "");
        List<String> targets = new ArrayList<>();
        JSONArray groupOpenIds = value.getJSONArray("group_openids");
        if (groupOpenIds != null) {
            for (int i = 0; i < groupOpenIds.size(); i++) {
                Object item = groupOpenIds.get(i);
                if (item != null) targets.add(item.toString());
            }
        }
        // version 在详情响应里顶层和 panel 内各有一份，两个位置都认
        Integer version = value.getInteger("version");
        if (version == null && panel != null) version = panel.getInteger("version");
        String targetType = value.getString("target_type");
        if (targetType == null && panel != null) targetType = panel.getString("target_type");
        if (targetType == null) targetType = "specific";
        return new PanelRecord(id, remarkRaw, targets, version, targetType);
    }

    private static PanelRecord getPanel(String authHeader, String panelId) {
        ApiResponse response = request("GET", "/v2/panels/" + panelId, authHeader, null);
        if (!response.isSuccess()) return null;
        JSONObject root = JSON.parseObject(response.body);
        if (root == null) return null;
        JSONObject value = root.getJSONObject("data") != null ? root.getJSONObject("data") : root;
        return parsePanelRecord(value);
    }

    private static ApiResponse updatePanel(String authHeader, String panelId, JSONObject panel) {
        JSONObject body = new JSONObject();
        body.put("panel", panel);
        return request("PUT", "/v2/panels/" + panelId, authHeader, body);
    }

    /** 原位更新面板，带上读到的版本号；30019/40030009 时重读版本再试一次。 */
    private static boolean updatePanelWithVersion(String authHeader, PanelRecord record,
                                                  List<JSONObject> items, String remarkOverride) {
        HuHoBot plugin = BotShared.getPlugin();
        String remark = remarkOverride != null ? remarkOverride
            : (record.remark.trim().isEmpty() ? PANEL_REMARK : record.remark);
        ApiResponse response = updatePanel(authHeader, record.id, panelPayload(items, record.version, remark));
        if (response.isSuccess()) return true;
        if (!response.isRetryableConflict()) {
            response.requireSuccess("更新指令面板 " + record.id);
            return false;
        }
        if (plugin != null) {
            plugin.log_warning("指令面板 " + record.id + " 版本冲突（version=" + record.version
                + "），重新读取版本后重试一次");
        }
        try { Thread.sleep(PANEL_UPDATE_RETRY_DELAY_MS); } catch (InterruptedException ignored) { }
        PanelRecord fresh = getPanel(authHeader, record.id);
        ApiResponse retried = updatePanel(authHeader, record.id,
            panelPayload(items, fresh != null ? fresh.version : null, remark));
        retried.requireSuccess("重试更新指令面板 " + record.id);
        return true;
    }

    private static void syncPanelTargets(String authHeader, PanelRecord panel, List<String> desiredGroups) {
        Set<String> current = new HashSet<>(panel.groupOpenIds);
        Set<String> desired = new HashSet<>(desiredGroups);
        List<String> toAdd = new ArrayList<>();
        for (String group : desired) if (!current.contains(group)) toAdd.add(group);
        List<String> toRemove = new ArrayList<>();
        for (String group : current) if (!desired.contains(group)) toRemove.add(group);
        for (int i = 0; i < toAdd.size(); i += MAX_TARGETS_PER_REQUEST) {
            updateTargets(authHeader, panel.id, "add", toAdd.subList(i, Math.min(i + MAX_TARGETS_PER_REQUEST, toAdd.size())));
        }
        for (int i = 0; i < toRemove.size(); i += MAX_TARGETS_PER_REQUEST) {
            updateTargets(authHeader, panel.id, "del", toRemove.subList(i, Math.min(i + MAX_TARGETS_PER_REQUEST, toRemove.size())));
        }
    }

    private static void updateTargets(String authHeader, String panelId, String operation, List<String> groups) {
        if (groups.isEmpty()) return;
        JSONObject body = new JSONObject();
        body.put("op", operation);
        body.put("group_openids", new JSONArray(new ArrayList<>(groups)));
        ApiResponse response = request("PUT", "/v2/panels/" + panelId + "/target", authHeader, body);
        response.requireSuccess("更新指令面板关联群 " + panelId);
    }

    private static void deletePanel(String authHeader, String panelId) {
        ApiResponse response = request("DELETE", "/v2/panels/" + panelId, authHeader, null);
        response.requireSuccess("删除重复指令面板 " + panelId);
    }

    private static String createPanel(String authHeader, JSONObject body) {
        ApiResponse response = request("POST", "/v2/panels", authHeader, body);
        if (!response.isSuccess()) {
            String hint = response.body.contains("30013")
                ? "；机器人账号可能已有 20 个非 HuHoBot 面板，请在开放平台清理旧面板后重试" : "";
            throw new IllegalStateException("创建指令面板失败，HTTP " + response.status + ": " + response.body + hint);
        }
        JSONObject result = JSON.parseObject(response.body);
        if (result == null) return null;
        String panelId = result.getString("panel_id");
        if (panelId == null && result.getJSONObject("data") != null) {
            panelId = result.getJSONObject("data").getString("panel_id");
        }
        return panelId;
    }

    private static ApiResponse request(String method, String endpoint, String authHeader, JSONObject body) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(API_BASE + endpoint).openConnection();
            connection.setRequestMethod(method);
            connection.setConnectTimeout(10_000);
            connection.setReadTimeout(15_000);
            connection.setRequestProperty("Authorization", authHeader);
            connection.setRequestProperty("Accept", "application/json");
            if (body != null) {
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setDoOutput(true);
                OutputStreamWriter writer = new OutputStreamWriter(connection.getOutputStream(), StandardCharsets.UTF_8);
                writer.write(body.toJSONString());
                writer.close();
            }
            int status = connection.getResponseCode();
            java.io.InputStream stream = status >= 200 && status <= 299 ? connection.getInputStream() : connection.getErrorStream();
            String text = "";
            if (stream != null) {
                BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) sb.append(line).append('\n');
                reader.close();
                text = sb.toString();
            }
            return new ApiResponse(status, text);
        } catch (Exception e) {
            return new ApiResponse(0, e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            if (connection != null) try { connection.disconnect(); } catch (Exception ignored) { }
        }
    }

    /** 面板记录（原 KT data class）。 */
    private static final class PanelRecord {
        final String id;
        final String remark;
        final List<String> groupOpenIds;
        /** 面板当前版本号；原位更新时必须回传，null 表示接口没给。 */
        final Integer version;
        /** QQ 面板 target_type：all = 全局面板，specific = 指定群。 */
        final String targetType;

        PanelRecord(String id, String remark, List<String> groupOpenIds, Integer version, String targetType) {
            this.id = id;
            this.remark = remark;
            this.groupOpenIds = groupOpenIds;
            this.version = version;
            this.targetType = targetType;
        }
    }

    /** QQ API 响应（原 KT data class + 扩展属性）。 */
    private static final class ApiResponse {
        final int status;
        final String body;

        ApiResponse(int status, String body) {
            this.status = status;
            this.body = body == null ? "" : body;
        }

        boolean isSuccess() { return status >= 200 && status <= 299; }

        /** 30019 面板版本冲突、40030009 面板操作进行中都值得原样重试。 */
        boolean isRetryableConflict() { return body.contains("30019") || body.contains("30009"); }

        void requireSuccess(String action) {
            if (isSuccess()) return;
            String hint;
            if (body.contains("30013")) {
                hint = "；请同时检查面板总数、单面板条目数、命令名（显示宽度 14）和描述（显示宽度 30）";
            } else if (body.contains("30019")) {
                hint = "；面板版本冲突，请稍后重试";
            } else if (body.contains("30009")) {
                hint = "；面板操作进行中，官方写操作限频 10 QPM，请稍后重试";
            } else {
                hint = "";
            }
            throw new IllegalStateException(action + " 失败，HTTP " + status + ": " + body + hint);
        }
    }
}
