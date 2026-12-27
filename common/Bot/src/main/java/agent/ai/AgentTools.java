package agent.ai;

import agent.HuHoBot;
import agent.events.commands.CommandBlacklistGuard;
import agent.provider.BotShared;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import io.github.kloping.qqbot.Starter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.Map;

/** AI 可通过 function calling 使用的服务器工具（Java 手写版，原 KT object 语义 1:1）。 */
public final class AgentTools {
    public static final String TOOL_GET_PLUGIN_LIST = "get_server_plugin_list";
    public static final String TOOL_GET_COMMAND_HELP = "get_command_help";
    public static final String TOOL_RUN_COMMAND = "run_command";
    public static final String TOOL_READ_SERVER_LOGS = "read_server_logs";
    public static final String TOOL_LOAD_SKILL = "load_skill";
    public static final String TOOL_GET_SERVER_STATUS = "get_server_status";
    public static final String TOOL_GET_ONLINE_LIST = "get_online_list";
    public static final String TOOL_GET_PLAYER_INFO = "get_player_info";
    public static final String TOOL_GET_PLAYER_INVENTORY = "get_player_inventory";
    public static final String TOOL_CREATE_TIMED_TASK = "create_timed_task";
    public static final String TOOL_DELETE_TIMED_TASK = "delete_timed_task";
    public static final String TOOL_WEB_SEARCH = "web_search";
    public static final String TOOL_SAVE_MEMORY = "save_memory";
    public static final String TOOL_RECALL_MEMORY = "recall_memory";
    public static final String TOOL_LIST_MEMORY = "list_memory";
    public static final String TOOL_GET_GROUP_INFO = "get_group_info";
    public static final String TOOL_GET_BOT_STATE = "get_bot_state";
    public static final String TOOL_GET_GROUP_ANNOUNCES = "get_group_announces";
    public static final String TOOL_GET_USER_INFO = "get_user_info";
    public static final String TOOL_AT_ALL_MEMBERS = "at_all_members";
    public static final String TOOL_GET_JOIN_REQUESTS = "get_join_requests";
    public static final String TOOL_APPROVE_JOIN_REQUEST = "approve_join_request";
    public static final String TOOL_GET_MUTE_STATUS = "get_mute_status";
    public static final String TOOL_SET_MEMBER_MUTE = "set_member_mute";
    public static final String TOOL_LIST_AUTO_APPROVE_POLICIES = "list_auto_approve_policies";
    public static final String TOOL_CREATE_AUTO_APPROVE_POLICY = "create_auto_approve_policy";
    public static final String TOOL_UPDATE_AUTO_APPROVE_POLICY = "update_auto_approve_policy";
    public static final String TOOL_DELETE_AUTO_APPROVE_POLICY = "delete_auto_approve_policy";
    public static final String TOOL_EXECUTE_AUTO_APPROVE_POLICY = "execute_auto_approve_policy";
    public static final String TOOL_UPDATE_WHITELIST_USERS = "update_whitelist_users";
    public static final String TOOL_RECALL_MESSAGE = "recall_message";


    public static final String TOOL_BLACKLIST_LIST = "blacklist_list";
    public static final String TOOL_BLACKLIST_REMOVE = "blacklist_remove";
    public static final String TOOL_BLACKLIST_ADD = "blacklist_add";
    public static final String TOOL_KICK_MEMBER = "kick_member";
    public static final String TOOL_CALCULATE = "calculate";
    public static final String TOOL_RANDOM_CHOICE = "random_choice";
    public static final String TOOL_WAIT = "sleep";

    private AgentTools() { }

    /** 工具执行结果（原 KT class）。 */
    public static final class ToolResult {
        public final String aiText;
        public final String displayTitle;
        public final String displayContent;

        public ToolResult(String aiText) { this(aiText, "", ""); }
        public ToolResult(String aiText, String displayTitle) { this(aiText, displayTitle, ""); }
        public ToolResult(String aiText, String displayTitle, String displayContent) {
            this.aiText = aiText;
            this.displayTitle = displayTitle == null ? "" : displayTitle;
            this.displayContent = displayContent == null ? "" : displayContent;
        }

        public String getAiText() { return aiText; }
        public String getDisplayTitle() { return displayTitle; }
        public String getDisplayContent() { return displayContent; }
    }

    public static JSONObject parseArguments(String arguments) {
        try {
            JSONObject obj = JSON.parseObject(arguments == null ? "{}" : arguments);
            return obj != null ? obj : new JSONObject();
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    public static ToolResult calculate(JSONObject query) {
        try {
            double value = SafeArithmetic.evaluate(query.getString("expression") == null ? "" : query.getString("expression"));
            String result = java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
            return new ToolResult(result, "", "");
        } catch (IllegalArgumentException error) {
            return new ToolResult("计算失败：" + error.getMessage(), "", "");
        }
    }

    public static ToolResult randomChoice(JSONObject query) {
        try {
            JSONArray options = query.getJSONArray("options");
            String value;
            if (options != null) {
                if (query.containsKey("min") || query.containsKey("max")) throw new IllegalArgumentException("options 与 min/max 不能同时提供");
                if (options.size() < 1 || options.size() > 1000) throw new IllegalArgumentException("options 必须为 1..1000 个短文本");
                value = options.getString(java.util.concurrent.ThreadLocalRandom.current().nextInt(options.size()));
            } else {
                long min = getLong(query, "min");
                long max = getLong(query, "max");
                if (min > max) throw new IllegalArgumentException("min 必须小于等于 max");
                value = String.valueOf(java.util.concurrent.ThreadLocalRandom.current().nextLong(min, max + 1));
            }
            return new ToolResult(value, "", "");
        } catch (Exception error) {
            return new ToolResult("随机取值失败：" + error.getMessage(), "", "");
        }
    }

    private static long getLong(JSONObject query, String key) {
        Object raw = query.get(key);
        if (raw == null) throw new IllegalArgumentException("缺少整数 " + key);
        try {
            long v = Long.parseLong(String.valueOf(raw));
            if (v < -1000000000L || v > 1000000000L) throw new IllegalArgumentException(key + " 超出支持范围");
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("缺少整数 " + key);
        }
    }

    public static int waitSeconds(JSONObject query, int maximum) {
        Object durationObj = query.get("duration");
        double duration = 0;
        try { duration = Double.parseDouble(String.valueOf(durationObj)); } catch (Exception e) {}
        if (!Double.isFinite(duration) || duration <= 0.0) throw new IllegalArgumentException("duration 必须为有限正数");
        double multiplier;
        String unit = query.getString("unit");
        if ("seconds".equalsIgnoreCase(unit)) multiplier = 1.0;
        else if ("minutes".equalsIgnoreCase(unit)) multiplier = 60.0;
        else if ("hours".equalsIgnoreCase(unit)) multiplier = 3600.0;
        else throw new IllegalArgumentException("unit 只能是 seconds/minutes/hours");
        double seconds = duration * multiplier;
        int maxSec = Math.min(Math.max(maximum, 1), 86400);
        return Math.max((int) Math.ceil(Math.min(seconds, maxSec)), 1);
    }

    public static ToolResult getPluginList(HuHoBot plugin) {
        List<String> list;
        try { list = plugin.getServerPluginList(); }
        catch (Throwable error) { plugin.log_error("Agent 获取插件列表失败: " + error.getMessage()); list = new ArrayList<>(); }
        if (list.isEmpty()) return new ToolResult("服务器插件列表为空或当前平台不支持查询。", "服务器插件列表", "当前平台无法获取插件列表。");
        StringBuilder display = new StringBuilder();
        for (int i = 0; i < list.size(); i++) { if (i > 0) display.append('\n'); display.append("- ").append(list.get(i)); }
        StringBuilder aiText = new StringBuilder("服务器插件列表（共 " + list.size() + " 个）：\n");
        for (String p : list) aiText.append(p).append('\n');
        return new ToolResult(aiText.toString(), "服务器插件列表", display.toString());
    }

    public static ToolResult getCommandHelp(HuHoBot plugin, JSONObject query) {
        String pluginName = query.getString("plugin");
        String commandName = query.getString("command");
        String help;
        try { help = plugin.getServerCommandHelp(trimOrNull(pluginName), trimOrNull(commandName)); }
        catch (Throwable error) { plugin.log_error("Agent 获取命令帮助失败: " + error.getMessage()); help = "获取命令帮助失败：" + error.getMessage(); }
        String title = commandName != null ? "命令 /" + commandName + " 的帮助"
            : pluginName != null ? "插件 " + pluginName + " 的命令帮助" : "服务器命令帮助";
        return new ToolResult(help, title, help);
    }

    public static ToolResult getServerLogs(HuHoBot plugin, JSONObject query) {
        Integer lines = query.getInteger("lines");
        String keyword = query.getString("keyword");
        try {
            String content = plugin.getServerLogs(lines, trimOrNull(keyword));
            return new ToolResult(content, "服务端日志", content);
        } catch (Throwable error) {
            String msg = "读取服务端日志失败：" + error.getMessage();
            plugin.log_error(msg);
            return new ToolResult(msg, "服务端日志", msg);
        }
    }

    public static ToolResult loadSkill(JSONObject query) {
        String skillName = query.getString("skill");
        if (skillName == null || skillName.trim().isEmpty()) return new ToolResult("请指定 skill 名称。可用：components、give、item、summon、data、loot、clear", "", "");
        skillName = skillName.trim().toLowerCase();
        List<String> valid = Arrays.asList("components", "give", "item", "summon", "data", "loot", "clear");
        if (!valid.contains(skillName)) return new ToolResult("未知的 skill: " + skillName, "", "");
        String resourcePath = "skill-" + skillName + ".md";
        try {
            java.io.InputStream stream = AgentTools.class.getClassLoader().getResourceAsStream(resourcePath);
            if (stream == null) return new ToolResult("SKILL 文件不存在: " + resourcePath, "", "");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) > 0) out.write(buf, 0, n);
            stream.close();
            return new ToolResult(new String(out.toByteArray(), StandardCharsets.UTF_8), "", "");
        } catch (Throwable error) {
            return new ToolResult("加载 SKILL 失败: " + error.getMessage(), "", "");
        }
    }

    public static JSONObject webSearchTool() {
        JSONObject out = new JSONObject();
        out.put("type", "function");
        JSONObject function = new JSONObject();
        function.put("name", TOOL_WEB_SEARCH);
        function.put("description", "联网搜索。需要在配置中启用搜索 provider。");
        JSONObject props = new JSONObject();
        JSONObject queryProp = new JSONObject();
        queryProp.put("type", "string");
        queryProp.put("description", "搜索关键词");
        props.put("query", queryProp);
        JSONObject parameters = new JSONObject();
        parameters.put("type", "object");
        parameters.put("properties", props);
        parameters.put("required", new JSONArray(Arrays.asList("query")));
        function.put("parameters", parameters);
        out.put("function", function);
        return out;
    }

    public static String getServerStatusText(HuHoBot plugin) {
        String diagnostics = plugin.getServerDiagnostics();
        List<String> online = plugin.getOnlineList();
        StringBuilder sb = new StringBuilder();
        sb.append(diagnostics != null ? diagnostics : "诊断信息不可用").append('\n');
        sb.append("在线玩家(").append(online.size()).append("): ").append(String.join("、", online));
        return sb.toString().trim();
    }

    public static ToolResult getGroupInfo(Starter starter, JSONObject query, String defaultGroupOpenId) {
        String groupOpenId = resolveGroupId(query, defaultGroupOpenId);
        if (groupOpenId.isEmpty()) return new ToolResult("请指定 group_openid。", "", "");
        try {
            JSONObject info = GroupManagementApi.getGroupInfo(starter, groupOpenId);
            String text = "群名: " + info.getString("group_name") + "\n成员数: " + info.getIntValue("group_member_num");
            return new ToolResult(text, "群信息", text);
        } catch (Exception e) { return new ToolResult("获取群信息失败: " + e.getMessage(), "", ""); }
    }

    public static ToolResult getBotState(Starter starter, JSONObject query, String defaultGroupOpenId) {
        String groupOpenId = resolveGroupId(query, defaultGroupOpenId);
        if (groupOpenId.isEmpty()) return new ToolResult("请指定 group_openid。", "", "");
        try {
            JSONObject info = GroupManagementApi.getBotState(starter, groupOpenId);
            String text = "角色: " + info.getString("member_role") + "\n入群时间: " + info.getString("joined_at");
            return new ToolResult(text, "机器人状态", text);
        } catch (Exception e) { return new ToolResult("获取机器人状态失败: " + e.getMessage(), "", ""); }
    }

    public static ToolResult getGroupAnnounces(Starter starter, JSONObject query, String defaultGroupOpenId) {
        String groupOpenId = resolveGroupId(query, defaultGroupOpenId);
        if (groupOpenId.isEmpty()) return new ToolResult("请指定 group_openid。", "", "");
        try {
            int limit = query.getInteger("limit") != null ? query.getInteger("limit") : 10;
            if (limit < 1) limit = 10;
            if (limit > 50) limit = 50;
            JSONObject resp = GroupManagementApi.getGroupAnnounces(starter, groupOpenId,
                orEmpty(query.getString("cursor")), limit);
            JSONArray list = resp.getJSONArray("announces");
            if (list == null || list.isEmpty()) return new ToolResult("该群当前没有公告或入群须知。", "", "");
            StringBuilder sb = new StringBuilder("群公告（" + list.size() + " 条，按时间倒序）：\n");
            for (int i = 0; i < list.size(); i++) {
                JSONObject a = list.getJSONObject(i);
                if (a == null) continue;
                sb.append(i + 1).append(". ");
                if (Boolean.TRUE.equals(a.getBoolean("pinned"))) sb.append("[置顶] ");
                String publisher = a.getString("publisher_name");
                if (publisher != null && !publisher.isEmpty()) sb.append(publisher).append("：");
                String content = a.getString("content");
                sb.append(content == null ? "" : content.replace('\n', ' '));
                String time = a.getString("publish_time");
                if (time != null && !time.isEmpty()) sb.append("（").append(time).append("）");
                Integer reads = a.getInteger("read_count");
                if (reads != null && reads > 0) sb.append(" 已读:").append(reads);
                sb.append("\n");
            }
            String next = resp.getString("next_cursor");
            if (next != null && !next.isEmpty()) sb.append("下一页游标: ").append(next);
            String text = sb.toString().trim();
            return new ToolResult(text, "群公告", text);
        } catch (Exception e) { return new ToolResult("获取群公告失败: " + e.getMessage(), "", ""); }
    }

    public static ToolResult getUserInfo(Starter starter, JSONObject query) {
        String userOpenId = query.getString("user_openid");
        if (userOpenId == null || userOpenId.trim().isEmpty()) return new ToolResult("请指定 user_openid。", "", "");
        try {
            JSONObject info = GroupManagementApi.getUserInfo(starter, userOpenId.trim());
            String nickname = info != null ? info.getString("nickname") : null;
            String avatar = info != null ? info.getString("avatar") : null;
            if (nickname == null && avatar == null) return new ToolResult("未获取到用户信息（用户可能不存在或不在机器人的可见范围）。", "", "");
            String userOpenIdTrimmed = userOpenId.trim();
            // 官方要求：OpenID 用代码框包裹便于复制；头像原始 URL 同步展示（Markdown 图片）；
            // 昵称用 @ 强调让被查用户注意到；member_openid/group_openid 场景由调用方补充
            StringBuilder sb = new StringBuilder();
            if (nickname != null && !nickname.isEmpty()) {
                sb.append("<qqbot-at-user id=\"").append(userOpenId.trim()).append("\" /> ");
                sb.append("**").append(nickname).append("** 的用户信息\n");
            }
            if (avatar != null && !avatar.isEmpty()) {
                sb.append("![头像 #200px #200px](").append(avatar).append(")\n");
                sb.append("头像原始 URL: ").append(avatar).append('\n');
            }
            sb.append("- user_openid: `").append(userOpenIdTrimmed).append("`\n");
            String memberOpenid = query.getString("member_openid");
            if (memberOpenid != null && !memberOpenid.trim().isEmpty()) {
                sb.append("- member_openid: `").append(memberOpenid.trim()).append("`\n");
            }
            sb.append("> 提示：复制 OpenID 请长按代码框；@ 上方用户可直接继续沟通");
            return new ToolResult(sb.toString(), "用户信息", sb.toString());
        } catch (Exception e) {
            return new ToolResult("获取用户信息失败: " + e.getMessage(), "", "");
        }
    }

    /** @全体成员：权限前置 + 每群自然日 1 次（官方 20261026）。 */
    public static ToolResult atAllMembers(Starter starter, JSONObject query, String defaultGroupOpenId) {
        String groupOpenId = resolveGroupId(query, defaultGroupOpenId);
        if (groupOpenId.isEmpty()) return new ToolResult("请指定 group_openid。", "", "");
        if (!GroupManagementApi.hasAdminPermission(starter, groupOpenId, "at_all_members")) {
            return new ToolResult("@全体需要机器人为群管理员且已获群主授权（admin_permissions.at_all_members），本次未执行。", "", "");
        }
        if (!consumeAtAllQuota(groupOpenId)) {
            return new ToolResult("该群今天已经 @过全体成员（每群每个自然日仅 1 次），请明天再试。", "", "");
        }
        String text = query.getString("text");
        String content = (text == null || text.trim().isEmpty())
            ? "<qqbot-at-everyone />"
            : text.trim() + "\n<qqbot-at-everyone />";
        try {
            agent.QClient.sendTextToGroup(groupOpenId, content);
            return new ToolResult("已在群内发送 @全体成员消息（今日额度已用）。", "@全体", content);
        } catch (Exception e) {
            return new ToolResult("@全体发送失败: " + e.getMessage() + "（额度已回退）", "", "");
        }
    }

    /** @全体 每群自然日 1 次计数（key = group_openid，value = [dayKey, used]）。 */
    private static final java.util.concurrent.ConcurrentMap<String, java.util.concurrent.atomic.AtomicLongArray> AT_ALL_QUOTA = new java.util.concurrent.ConcurrentHashMap<>();

    private static boolean consumeAtAllQuota(String groupOpenId) {
        long today = atAllDayKey();
        java.util.concurrent.atomic.AtomicLongArray slot = AT_ALL_QUOTA.computeIfAbsent(groupOpenId,
            k -> new java.util.concurrent.atomic.AtomicLongArray(new long[]{today, 0}));
        // CAS(index 1: 0→1)，自然日翻转时先重置
        if (slot.get(0) != today) {
            slot.set(0, today);
            slot.set(1, 0);
        }
        return slot.compareAndSet(1, 0, 1);
    }

    private static long atAllDayKey() {
        java.util.Calendar c = java.util.Calendar.getInstance();
        return c.get(java.util.Calendar.YEAR) * 1000L + c.get(java.util.Calendar.DAY_OF_YEAR);
    }

    public static ToolResult getJoinRequests(Starter starter, JSONObject query, String defaultGroupOpenId) {
        String groupOpenId = resolveGroupId(query, defaultGroupOpenId);
        if (groupOpenId.isEmpty()) return new ToolResult("请指定 group_openid。", "", "");
        try {
            JSONObject resp = GroupManagementApi.getJoinRequests(starter, groupOpenId,
                orEmpty(query.getString("cursor")), query.getInteger("limit") != null ? query.getInteger("limit") : 20);
            JSONArray list = resp.getJSONArray("list");
            if (list == null || list.isEmpty()) return new ToolResult("当前没有入群申请。", "", "");
            StringBuilder sb = new StringBuilder("入群申请列表（" + list.size() + " 条）：\n");
            for (int i = 0; i < list.size(); i++) {
                JSONObject r = list.getJSONObject(i);
                sb.append(i + 1).append(". ").append(r.getString("username")).append(" (").append(r.getString("member_openid")).append(")\n");
            }
            return new ToolResult(sb.toString(), "入群申请", sb.toString());
        } catch (Exception e) { return new ToolResult("获取入群申请列表失败: " + e.getMessage(), "", ""); }
    }

    public static ToolResult approveJoinRequest(Starter starter, JSONObject query, String defaultGroupOpenId) {
        String groupOpenId = resolveGroupId(query, defaultGroupOpenId);
        String memberOpenId = orEmpty(query.getString("member_openid"));
        String joinRequestId = orEmpty(query.getString("join_request_id"));
        boolean approve = query.getBoolean("approve") != null ? query.getBoolean("approve") : true;
        if (groupOpenId.isEmpty() || memberOpenId.isEmpty()) return new ToolResult("请指定 group_openid 和 member_openid。", "", "");
        try {
            GroupManagementApi.approveJoinRequest(starter, groupOpenId, memberOpenId, joinRequestId, approve);
            String action = approve ? "已通过" : "已拒绝";
            return new ToolResult("入群申请 " + action + ": " + memberOpenId, "入群审批", action + " " + memberOpenId);
        } catch (Exception e) { return new ToolResult("审批入群申请失败: " + e.getMessage(), "", ""); }
    }

    public static ToolResult getMuteStatus(Starter starter, JSONObject query, String defaultGroupOpenId) {
        String groupOpenId = resolveGroupId(query, defaultGroupOpenId);
        if (groupOpenId.isEmpty()) return new ToolResult("请指定 group_openid。", "", "");
        try {
            JSONObject info = GroupManagementApi.getMuteStatus(starter, groupOpenId);
            return new ToolResult(info.toJSONString(), "禁言状态", info.toJSONString());
        } catch (Exception e) { return new ToolResult("获取禁言状态失败: " + e.getMessage(), "", ""); }
    }

    public static ToolResult setMemberMute(Starter starter, JSONObject query, String defaultGroupOpenId) {
        String groupOpenId = resolveGroupId(query, defaultGroupOpenId);
        String memberOpenId = orEmpty(query.getString("member_openid"));
        String op = orEmpty(query.getString("op"));
        int minutes = query.getInteger("minutes") != null ? query.getInteger("minutes") : 1;
        if (groupOpenId.isEmpty() || memberOpenId.isEmpty()) return new ToolResult("请指定 group_openid 和 member_openid。", "", "");
        try {
            GroupManagementApi.setMemberMute(starter, groupOpenId, memberOpenId, op, minutes);
            String action = "add".equals(op) ? "已禁言 " + minutes + " 分钟" : "已解除禁言";
            return new ToolResult(action + ": " + memberOpenId, "禁言操作", action + " " + memberOpenId);
        } catch (Exception e) { return new ToolResult("设置禁言失败: " + e.getMessage(), "", ""); }
    }

    private static String resolveGroupId(JSONObject query, String defaultGroupOpenId) {
        String oid = query.getString("group_openid");
        if (oid != null && !oid.trim().isEmpty()) return oid.trim();
        return defaultGroupOpenId == null ? "" : defaultGroupOpenId;
    }

    private static String trimOrNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static String orEmpty(String s) { return s == null ? "" : s; }

    /** 构建 function calling 工具清单。 */
    public static JSONArray buildTools() {
        JSONArray tools = new JSONArray();
        // utility tools
        tools.add(typedToolJava(TOOL_CALCULATE, "安全计算算术表达式", "expression", "string", "expression"));
        tools.add(typedToolJava(TOOL_RANDOM_CHOICE, "从给定 options 数组随机选一项", "options", "array", null));
        tools.add(typedToolJava(TOOL_WAIT, "异步等待后继续当前任务", "duration", "number", null));
        // TTS
        try {
            agent.HuHoBot plugin = BotShared.getPluginOrNull();
            if (plugin != null && plugin.isTtsEnabled()) {
                String desc = TtsManager.toolDescription();
                if (desc != null) tools.add(TtsManager.speakTool(desc));
            }
        } catch (Throwable ignored) { }
        // server tools
        tools.add(simpleTool(TOOL_GET_PLUGIN_LIST, "获取服务器上当前已安装的插件列表。"));
        tools.add(simpleToolWithParams(TOOL_GET_COMMAND_HELP, "获取服务器命令的帮助信息。",
            new String[]{"plugin", "command"}, new String[]{"可选。插件名称", "可选。具体命令名称"}));
        tools.add(simpleToolWithParams(TOOL_RUN_COMMAND, "在服务器控制台执行一条命令。",
            new String[]{"command"}, new String[]{"要执行的完整命令"}));
        tools.add(simpleToolWithParams(TOOL_READ_SERVER_LOGS, "读取服务端最新日志。",
            new String[]{"lines", "keyword"}, new String[]{"读取日志末尾行数", "关键词过滤"}));
        tools.add(simpleToolWithParams(TOOL_LOAD_SKILL, "加载 Minecraft 命令语法 SKILL 文档。",
            new String[]{"skill"}, new String[]{"SKILL 名称"}));
        tools.add(simpleTool(TOOL_GET_SERVER_STATUS, "获取服务器实时状态。"));
        tools.add(simpleTool(TOOL_GET_ONLINE_LIST, "获取当前在线玩家列表。"));
        tools.add(simpleToolWithParams(TOOL_GET_PLAYER_INFO, "获取玩家的统计数值。",
            new String[]{"player"}, new String[]{"玩家名"}));
        tools.add(simpleToolWithParams(TOOL_GET_PLAYER_INVENTORY, "以文本形式查看玩家背包内容。",
            new String[]{"player"}, new String[]{"玩家名"}));
        tools.add(simpleToolWithParams(TOOL_CREATE_TIMED_TASK, "创建定时任务。",
            new String[]{"name", "cron", "interval_seconds", "group", "message", "command"},
            new String[]{"任务名", "cron 表达式", "间隔秒数", "目标群", "消息", "命令"}));
        tools.add(simpleToolWithParams(TOOL_DELETE_TIMED_TASK, "删除指定名称的定时任务。",
            new String[]{"name"}, new String[]{"任务名"}));
        tools.add(simpleToolWithParams(TOOL_WEB_SEARCH, "联网搜索。",
            new String[]{"query"}, new String[]{"搜索关键词"}));
        tools.add(simpleToolWithParams(TOOL_SAVE_MEMORY, "保存长期记忆。",
            new String[]{"content"}, new String[]{"要记住的内容"}));
        tools.add(simpleToolWithParams(TOOL_RECALL_MEMORY, "检索长期记忆。",
            new String[]{"keyword"}, new String[]{"检索关键词"}));
        tools.add(simpleTool(TOOL_LIST_MEMORY, "列出本群最近的长期记忆条目。"));
        // QQ group management tools
        tools.add(simpleToolWithParams(TOOL_GET_GROUP_INFO, "获取 QQ 群基本信息。",
            new String[]{"group_openid"}, new String[]{"群 OpenID"}));
        tools.add(simpleToolWithParams(TOOL_GET_BOT_STATE, "获取机器人群内状态。",
            new String[]{"group_openid"}, new String[]{"群 OpenID"}));
        tools.add(simpleToolWithParams(TOOL_GET_GROUP_ANNOUNCES, "查询 QQ 群公告列表（含入群须知），按时间倒序，支持游标分页。",
            new String[]{"group_openid", "cursor", "limit"}, new String[]{"群 OpenID", "分页游标，首页传空", "每页数量，默认 10，最大 50"}));
        tools.add(simpleToolWithParams(TOOL_GET_USER_INFO, "获取 QQ 用户基本信息（昵称、头像等）。头像 URL 与 OpenID 会以代码框展示便于复制。",
            new String[]{"user_openid"}, new String[]{"用户 OpenID（必填，群场景用 member_openid）"}));
        tools.add(simpleToolWithParams(TOOL_AT_ALL_MEMBERS, "在群内 @全体成员（消息尾部插入 <qqbot-at-everyone />）。要求机器人为群管理员且已获群主授权，每群每个自然日仅可发送 1 次。",
            new String[]{"text", "group_openid"}, new String[]{"随 @全体 一起发送的消息正文", "群 OpenID"}));
        tools.add(simpleToolWithParams(TOOL_GET_JOIN_REQUESTS, "拉取入群申请列表。",
            new String[]{"group_openid", "cursor", "limit"}, new String[]{"群 OpenID", "分页游标", "每页数量"}));
        tools.add(simpleToolWithParams(TOOL_APPROVE_JOIN_REQUEST, "审批入群申请。",
            new String[]{"group_openid", "member_openid", "join_request_id", "approve", "reject_reason", "blacklist"},
            new String[]{"群 OpenID", "申请人 OpenID", "申请 ID", "true=通过", "拒绝理由", "是否拉黑"}));
        tools.add(simpleToolWithParams(TOOL_GET_MUTE_STATUS, "查询群禁言状态。",
            new String[]{"group_openid"}, new String[]{"群 OpenID"}));
        tools.add(simpleToolWithParams(TOOL_SET_MEMBER_MUTE, "设置群成员禁言。",
            new String[]{"group_openid", "member_openid", "op", "minutes"},
            new String[]{"群 OpenID", "成员 OpenID", "操作", "禁言时长"}));
        tools.add(simpleToolWithParams(TOOL_LIST_AUTO_APPROVE_POLICIES, "查询入群自动审批策略列表。",
            new String[]{"cursor", "limit"}, new String[]{"分页游标", "每页数量"}));
        tools.add(simpleToolWithParams(TOOL_CREATE_AUTO_APPROVE_POLICY, "创建入群自动审批策略。",
            new String[]{"group_openids", "group_ids", "enable", "remark"},
            new String[]{"群 OpenID 列表", "群号列表", "是否启用", "备注"}));
        tools.add(simpleToolWithParams(TOOL_UPDATE_AUTO_APPROVE_POLICY, "修改入群自动审批策略。",
            new String[]{"strategy_id", "enable", "remark", "group_action"},
            new String[]{"策略 ID", "是否启用", "备注", "关联群操作"}));
        tools.add(simpleToolWithParams(TOOL_DELETE_AUTO_APPROVE_POLICY, "删除入群自动审批策略。",
            new String[]{"strategy_id"}, new String[]{"策略 ID"}));
        tools.add(simpleToolWithParams(TOOL_EXECUTE_AUTO_APPROVE_POLICY, "执行入群自动审批策略。",
            new String[]{"strategy_id"}, new String[]{"策略 ID"}));
        tools.add(simpleToolWithParams(TOOL_UPDATE_WHITELIST_USERS, "修改策略白名单号码。",
            new String[]{"strategy_id", "op", "users"}, new String[]{"策略 ID", "操作", "号码列表"}));
        tools.add(simpleToolWithParams(TOOL_KICK_MEMBER, "将指定成员移出群聊（踢人）。需要机器人为群管理员；群主/管理员不可被踢。",
            new String[]{"member_openid"}, new String[]{"要踢出的成员 openid"}));
        tools.add(simpleToolWithParams(TOOL_BLACKLIST_ADD, "将指定用户加入本群黑名单（其消息将被忽略并阻止其入群申请）。",
            new String[]{"user_openid"}, new String[]{"要拉黑的用户 openid"}));
        tools.add(simpleToolWithParams(TOOL_BLACKLIST_REMOVE, "将指定用户移出本群黑名单。",
            new String[]{"user_openid"}, new String[]{"要移出的用户 openid"}));
        tools.add(simpleTool(TOOL_BLACKLIST_LIST, "列出本群黑名单中的全部用户。"));
        tools.add(simpleToolWithParams(TOOL_RECALL_MESSAGE, "撤回一条消息（需要消息 ID；机器人仅能撤回自己与普通成员的消息）。",
            new String[]{"message_id"}, new String[]{"要撤回的消息 ID"}));
        return tools;
    }

    public static JSONArray filterAllowedTools(JSONArray tools, List<String> allowed) {
        if (allowed == null || allowed.isEmpty()) return tools;
        JSONArray out = new JSONArray();
        for (int i = 0; i < tools.size(); i++) {
            JSONObject tool = tools.getJSONObject(i);
            if (tool == null) continue;
            JSONObject function = tool.getJSONObject("function");
            if (function == null) continue;
            String name = function.getString("name");
            if (name != null && allowed.contains(name)) out.add(tool);
        }
        return out;
    }

    public static String executeTimedTaskTool(String name, JSONObject args) {
        switch (name) {
            case TOOL_CREATE_TIMED_TASK: return createTimedTask(args);
            case TOOL_DELETE_TIMED_TASK: {
                boolean ok = agent.tasks.TimedTaskManager.remove(orEmpty(args.getString("name")).trim());
                return ok ? "定时任务已删除" : "未找到该名称的定时任务";
            }
            default: return "未知定时任务操作";
        }
    }

    private static String createTimedTask(JSONObject args) {
        String taskName = orEmpty(args.getString("name")).trim();
        if (taskName.isEmpty()) return "任务名不能为空";
        String cron = trimOrNull(args.getString("cron"));
        long interval = args.getLongValue("interval_seconds");
        if (cron == null && interval <= 0) return "必须提供 cron 或 interval_seconds 之一";
        String message = orEmpty(args.getString("message"));
        String command = orEmpty(args.getString("command"));
        if (message.trim().isEmpty() && command.trim().isEmpty()) return "message 与 command 至少提供一个";
        if (!command.trim().isEmpty()) {
            agent.HuHoBot plugin = BotShared.getPluginOrNull();
            if (plugin != null && CommandBlacklistGuard.isBlocked(plugin, command)) {
                return "此命令已被管理员禁止执行（黑名单）：" + command;
            }
        }
        agent.tasks.TimedTaskManager.Task task = new agent.tasks.TimedTaskManager.Task(
            taskName, cron, interval, orEmpty(args.getString("group")).trim(), message, command);
        boolean ok = agent.tasks.TimedTaskManager.upsert(task);
        return ok ? "定时任务「" + taskName + "」已创建并生效。" : "创建失败";
    }

    private static JSONObject typedToolJava(String name, String desc, String propName, String type, String required) {
        JSONObject props = new JSONObject();
        JSONObject prop = new JSONObject();
        prop.put("type", type);
        props.put(propName, prop);
        JSONObject parameters = new JSONObject();
        parameters.put("type", "object");
        parameters.put("properties", props);
        if (required != null) parameters.put("required", new JSONArray(Arrays.asList(required)));
        JSONObject function = new JSONObject();
        function.put("name", name);
        function.put("description", desc);
        function.put("parameters", parameters);
        JSONObject out = new JSONObject();
        out.put("type", "function");
        out.put("function", function);
        return out;
    }

    private static JSONObject simpleTool(String name, String desc) {
        return simpleToolWithParams(name, desc, new String[0], new String[0]);
    }

    private static JSONObject simpleToolWithParams(String name, String desc, String[] propNames, String[] descs) {
        JSONObject props = new JSONObject();
        for (int i = 0; i < propNames.length; i++) {
            JSONObject prop = new JSONObject();
            prop.put("type", "string");
            prop.put("description", descs[i]);
            props.put(propNames[i], prop);
        }
        JSONObject parameters = new JSONObject();
        parameters.put("type", "object");
        parameters.put("properties", props);
        JSONObject function = new JSONObject();
        function.put("name", name);
        function.put("description", desc);
        function.put("parameters", parameters);
        JSONObject out = new JSONObject();
        out.put("type", "function");
        out.put("function", function);
        return out;
    }


    public static ToolResult getGroupInfo(Starter starter, JSONObject query) { return getGroupInfo(starter, query, ""); }
    public static ToolResult getBotState(Starter starter, JSONObject query) { return getBotState(starter, query, ""); }
    public static ToolResult getJoinRequests(Starter starter, JSONObject query) { return getJoinRequests(starter, query, ""); }
    public static ToolResult approveJoinRequest(Starter starter, JSONObject query) { return approveJoinRequest(starter, query, ""); }
    public static ToolResult getMuteStatus(Starter starter, JSONObject query) { return getMuteStatus(starter, query, ""); }
    public static ToolResult setMemberMute(Starter starter, JSONObject query) { return setMemberMute(starter, query, ""); }
    public static ToolResult listAutoApprovePolicies(Starter starter, JSONObject query) { return listAutoApprovePolicies(starter, query); }
    public static ToolResult createAutoApprovePolicy(Starter starter, JSONObject query) { return createAutoApprovePolicy(starter, query); }
    public static ToolResult updateAutoApprovePolicy(Starter starter, JSONObject query) { return updateAutoApprovePolicy(starter, query); }
    public static ToolResult deleteAutoApprovePolicy(Starter starter, JSONObject query) { return deleteAutoApprovePolicy(starter, query); }
    public static ToolResult executeAutoApprovePolicy(Starter starter, JSONObject query) { return executeAutoApprovePolicy(starter, query); }
    public static ToolResult updateWhitelistUsers(Starter starter, JSONObject query) { return updateWhitelistUsers(starter, query); }


    /** 群管理工具名集合（供 GroupManagementTools 过滤）。 */
    public static final java.util.Set<String> GROUP_MANAGEMENT_TOOL_NAMES =
        new java.util.LinkedHashSet<>(java.util.Arrays.asList(
            TOOL_GET_GROUP_INFO, TOOL_GET_BOT_STATE, TOOL_GET_GROUP_ANNOUNCES,
            TOOL_GET_USER_INFO, TOOL_AT_ALL_MEMBERS, TOOL_GET_JOIN_REQUESTS,
            TOOL_APPROVE_JOIN_REQUEST, TOOL_GET_MUTE_STATUS, TOOL_SET_MEMBER_MUTE,
            TOOL_KICK_MEMBER, TOOL_BLACKLIST_ADD, TOOL_BLACKLIST_REMOVE,
            TOOL_BLACKLIST_LIST, TOOL_RECALL_MESSAGE));
}
