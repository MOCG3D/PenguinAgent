package agent.ai;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** 蜘蛛网记忆库的 Agent 工具面（Java 手写版，原 Kotlin object 语义 1:1）。 */
public final class MemoryTools {
    public static final String TOOL_MEMORY_SEARCH = "memory_search";
    public static final String TOOL_MEMORY_READ = "memory_read";
    public static final String TOOL_MEMORY_WRITE = "memory_write";
    public static final String TOOL_MEMORY_LINK = "memory_link";
    public static final Set<String> NAMES = new LinkedHashSet<>(Arrays.asList(
        TOOL_MEMORY_SEARCH, TOOL_MEMORY_READ, TOOL_MEMORY_WRITE, TOOL_MEMORY_LINK));

    private static final Pattern BANK_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    private MemoryTools() { }

    /** 清空指定记忆库的全部节点与连接。 */
    public static void forgetAll(agent.HuHoBot plugin, String bank) {
        MemoryGraph g = graph(plugin, bank);
        for (MemoryGraph.Node node : g.all()) {
            g.remove(node.id);
        }
    }

    public static MemoryGraph graph(agent.HuHoBot plugin, String bank) {
        String clean = bank == null || bank.trim().isEmpty() ? "default" : bank.trim();
        if (!BANK_PATTERN.matcher(clean).matches()) {
            throw new IllegalArgumentException("记忆库名称只允许字母、数字、下划线与连字符");
        }
        File dataDir = plugin.getDataDirectory();
        File base = dataDir != null ? new File(dataDir, "agent-memory-graph") : new File("agent-memory-graph");
        return new MemoryGraph(new File(base, clean + ".json"));
    }

    public static JSONArray definitions() {
        JSONArray out = new JSONArray();
        out.add(typed(TOOL_MEMORY_SEARCH, "按关键词搜索蜘蛛网记忆库，返回最相关的记忆（标题/正文/标签/编号）。",
            new String[]{"query", "limit"},
            new String[]{"string", "integer"},
            new int[]{500, -1},
            new String[]{"query"}));
        out.add(typed(TOOL_MEMORY_READ, "读取一条记忆及其一跳邻居（沿连接的蜘蛛网结构）。",
            new String[]{"id"}, new String[]{"string"}, new int[]{32}, new String[]{"id"}));
        out.add(typed(TOOL_MEMORY_WRITE,
            "新建或更新记忆。提供 id 时更新该记忆；否则新建。可同时用 links 指定 [[目标id, 关系名]]。",
            new String[]{"id", "title", "body", "tags", "links"},
            new String[]{"string", "string", "string", "array", "array"},
            new int[]{32, 100, 4000, -1, -1},
            new String[]{"title", "body"}));
        out.add(typed(TOOL_MEMORY_LINK, "在两条记忆之间建立有向连接并命名关系（蜘蛛网织网）。",
            new String[]{"from", "to", "label"},
            new String[]{"string", "string", "string"},
            new int[]{32, 32, 64},
            new String[]{"from", "to", "label"}));
        return out;
    }

    private static JSONObject typed(String name, String description,
                                    String[] propNames, String[] types, int[] maxLengths, String[] required) {
        JSONObject props = new JSONObject();
        for (int i = 0; i < propNames.length; i++) {
            JSONObject prop = new JSONObject();
            prop.put("type", types[i]);
            if (maxLengths[i] > 0) prop.put("maxLength", maxLengths[i]);
            props.put(propNames[i], prop);
        }
        JSONObject parameters = new JSONObject();
        parameters.put("type", "object");
        parameters.put("properties", props);
        parameters.put("required", new JSONArray(Arrays.asList(required)));
        JSONObject function = new JSONObject();
        function.put("name", name);
        function.put("description", description);
        function.put("parameters", parameters);
        JSONObject out = new JSONObject();
        out.put("type", "function");
        out.put("function", function);
        return out;
    }

    /** 执行记忆工具；任何失败都返回可读错误文本而不是抛出。 */
    public static AgentTools.ToolResult execute(agent.HuHoBot plugin, String bank, String name, JSONObject args) {
        try {
            MemoryGraph g = graph(plugin, bank);
            switch (name) {
                case TOOL_MEMORY_SEARCH: {
                    String query = orEmpty(args.getString("query"));
                    int limit = args.getIntValue("limit");
                    if (limit <= 0) limit = 5;
                    limit = Math.min(limit, 20);
                    List<MemoryGraph.Node> nodes = g.relevant(query, limit);
                    if (nodes.isEmpty()) return new AgentTools.ToolResult("没有找到相关记忆。", "", "");
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < nodes.size(); i++) {
                        if (i > 0) sb.append('\n');
                        MemoryGraph.Node n = nodes.get(i);
                        String tagStr = n.tags.isEmpty() ? "无" : String.join("、", n.tags);
                        String body = n.body.substring(0, Math.min(300, n.body.length()));
                        sb.append("[").append(n.id).append("] ").append(n.title)
                          .append("（标签：").append(tagStr).append("）：").append(body);
                    }
                    return new AgentTools.ToolResult(sb.toString(), "", "");
                }
                case TOOL_MEMORY_READ: {
                    MemoryGraph.Neighbors result = g.neighbors(orEmpty(args.getString("id")));
                    if (result.center == null) return new AgentTools.ToolResult("记忆不存在。", "", "");
                    StringBuilder sb = new StringBuilder();
                    sb.append("[").append(result.center.id).append("] ")
                      .append(result.center.title).append("：").append(result.center.body);
                    if (!result.links.isEmpty()) {
                        sb.append("\n相关记忆：");
                        for (int i = 0; i < Math.min(20, result.links.size()); i++) {
                            MemoryGraph.NeighborLink nl = result.links.get(i);
                            sb.append("\n- ").append(nl.node.id).append(" ").append(nl.node.title)
                              .append("（").append(nl.label).append("）");
                        }
                    }
                    return new AgentTools.ToolResult(sb.toString(), "", "");
                }
                case TOOL_MEMORY_WRITE: {
                    String id = orEmpty(args.getString("id")).trim();
                    String title = orEmpty(args.getString("title")).trim();
                    String body = orEmpty(args.getString("body")).trim();
                    if (title.length() < 1 || title.length() > 100 || body.length() < 1 || body.length() > 4000) {
                        throw new IllegalArgumentException("标题需 1-100 字，正文需 1-4000 字");
                    }
                    List<String> tags = new ArrayList<>();
                    JSONArray tagsArr = args.getJSONArray("tags");
                    if (tagsArr != null) for (Object t : tagsArr) tags.add(String.valueOf(t));
                    MemoryGraph.Node node;
                    if (!id.isEmpty()) {
                        node = g.update(id, body, title, tags);
                        if (node == null) return new AgentTools.ToolResult("要更新的记忆 " + id + " 不存在。", "", "");
                    } else {
                        List<kotlin.Pair<String, String>> links = new ArrayList<>();
                        JSONArray linksArr = args.getJSONArray("links");
                        if (linksArr != null) {
                            for (Object row : linksArr) {
                                if (row instanceof JSONArray) {
                                    JSONArray pair = (JSONArray) row;
                                    if (pair.size() == 2) {
                                        links.add(new kotlin.Pair<>(String.valueOf(pair.get(0)), String.valueOf(pair.get(1))));
                                    }
                                }
                            }
                        }
                        node = g.create(title, body, tags, links);
                    }
                    return new AgentTools.ToolResult("已保存记忆 " + node.id + "：" + node.title, "", "");
                }
                case TOOL_MEMORY_LINK: {
                    String from = orEmpty(args.getString("from"));
                    String to = orEmpty(args.getString("to"));
                    String label = orEmpty(args.getString("label"));
                    if (label.isEmpty()) label = "关联";
                    boolean ok = g.connect(from, to, label);
                    return new AgentTools.ToolResult(ok ? "连接已建立。" : "连接失败：检查两条记忆是否存在。", "", "");
                }
                default:
                    return new AgentTools.ToolResult("未知记忆操作。", "", "");
            }
        } catch (Exception error) {
            return new AgentTools.ToolResult("记忆操作失败：" + error.getMessage(), "", "");
        }
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }
}
