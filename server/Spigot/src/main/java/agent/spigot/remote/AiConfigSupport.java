package agent.spigot.remote;

import agent.remote.RemoteDenied;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import kotlin.Pair;
import org.bukkit.configuration.file.YamlConfiguration;

/** ai.yml 的远程读取/写入（原 KT object + 顶层函数，Java 手写版）。写入带 revision 防并发覆盖。 */
public final class AiConfigSupport {
    private static final Pattern SENSITIVE_PATH =
        Pattern.compile("api-key|api_key|secret|password|token|(^|\\.)keys($|\\.)",
            Pattern.CASE_INSENSITIVE);
    private static final String MASK = "••••••••";

    private AiConfigSupport() { }

    private static File file(agent.spigot.HuHoBotSpigot plugin) {
        return new File(plugin.getDataFolder(), "ai.yml");
    }

    private static String sha(String text) {
        StringBuilder sb = new StringBuilder();
        for (byte b : sha256(text)) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** 读取时密钥类路径只回传占位符；写入时占位符=未修改。 */
    private static void flatten(YamlConfiguration loaded, JSONObject root) {
        for (String key : loaded.getKeys(true)) {
            Object value = loaded.get(key);
            if (value == null) continue;
            if (value instanceof org.bukkit.configuration.ConfigurationSection) continue;
            if (SENSITIVE_PATH.matcher(key).find() && !value.toString().isBlank()) {
                root.put(key, MASK);
            } else if (value instanceof Number || value instanceof Boolean) {
                root.put(key, value);
            } else if (value instanceof List) {
                root.put(key, new JSONArray((List<?>) value));
            } else {
                root.put(key, value.toString());
            }
        }
    }

    public static JSONObject handle(agent.spigot.HuHoBotSpigot plugin, String operation, JSONObject args) {
        File file = file(plugin);
        if ("ai.read".equals(operation)) {
            String text = file.isFile() ? readFile(file) : "";
            JSONObject values = new JSONObject();
            if (file.isFile()) {
                YamlConfiguration loaded = new YamlConfiguration();
                try { loaded.loadFromString(text); } catch (Exception ignored) { }
                flatten(loaded, values);
            }
            JSONObject out = new JSONObject();
            out.put("values", values);
            out.put("revision", text.isEmpty() ? "" : sha(text));
            return out;
        }
        if (!file.isFile()) {
            throw new RemoteDenied(404, "ai.yml 不存在；请先启用插件生成默认配置");
        }
        String text = readFile(file);
        String expected = args.getString("revision") != null ? args.getString("revision") : "";
        if (!expected.isEmpty() && !expected.equals(sha(text))) {
            throw new RemoteDenied(409, "ai.yml 已被其他修改更新，请刷新后重试");
        }
        JSONObject changes = args.getJSONObject("changes");
        if (changes == null) throw new RemoteDenied(400, "缺少要写入的配置项");
        YamlConfiguration loaded = new YamlConfiguration();
        try { loaded.loadFromString(text); } catch (Exception ignored) { }
        for (String key : changes.keySet()) {
            if (key.length() > 200 || key.contains("..")) {
                throw new RemoteDenied(400, "配置路径无效：" + key);
            }
            Object value = changes.get(key);
            if (MASK.equals(value)) continue; // 占位符=未修改，绝不能把掩码写进真实密钥
            if (value instanceof JSONArray) {
                List<Object> list = new ArrayList<>();
                for (Object item : (JSONArray) value) list.add(item);
                loaded.set(key, list);
            } else if (value instanceof Number || value instanceof Boolean || value instanceof String) {
                loaded.set(key, value);
            } else if (value == null) {
                loaded.set(key, null);
            } else {
                throw new RemoteDenied(400, "配置项类型不支持：" + key);
            }
        }
        writeFile(file, loaded.saveToString());
        JSONObject out = new JSONObject();
        out.put("ok", true);
        out.put("revision", sha(readFile(file)));
        return out;
    }

    private static String readFile(File file) {
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    private static void writeFile(File file, String text) {
        try {
            Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("写入失败", e);
        }
    }

    private static boolean validBank(String bank) {
        return Pattern.matches("[A-Za-z0-9_\\-\\u4e00-\\u9fa5]{1,32}", bank);
    }

    /** 记忆库只读视图：节点 + 连接导出（供管理页渲染蜘蛛网）。 */
    public static JSONObject handleMemoryGraph(agent.spigot.HuHoBotSpigot plugin, JSONObject args) {
        String bank = args.getString("bank");
        bank = bank != null && !bank.trim().isEmpty() ? bank.trim() : "default";
        if (!validBank(bank)) throw new RemoteDenied(400, "记忆库名称无效");
        agent.ai.MemoryGraph graph = new agent.ai.MemoryGraph(new File(
            new File(plugin.getDataFolder(), "agent-memory-graph"), bank + ".json"));
        JSONArray nodes = new JSONArray();
        for (agent.ai.MemoryGraph.Node n : graph.all()) {
            JSONObject node = new JSONObject();
            node.put("id", n.id);
            node.put("title", n.title);
            node.put("body", n.body != null && n.body.length() > 600 ? n.body.substring(0, 600) : n.body);
            node.put("tags", new JSONArray(n.tags));
            nodes.add(node);
        }
        JSONArray links = new JSONArray();
        for (agent.ai.MemoryGraph.Link l : graph.allLinks()) {
            JSONObject link = new JSONObject();
            link.put("from", l.from);
            link.put("to", l.to);
            link.put("label", l.label);
            links.add(link);
        }
        JSONObject out = new JSONObject();
        out.put("bank", bank);
        out.put("nodes", nodes);
        out.put("links", links);
        return out;
    }

    /** 记忆库编辑：create / update / delete / link。 */
    public static JSONObject handleMemoryGraphWrite(agent.spigot.HuHoBotSpigot plugin, JSONObject args) {
        String bank = args.getString("bank");
        bank = bank != null && !bank.trim().isEmpty() ? bank.trim() : "default";
        if (!validBank(bank)) throw new RemoteDenied(400, "记忆库名称无效");
        agent.ai.MemoryGraph graph = new agent.ai.MemoryGraph(new File(
            new File(plugin.getDataFolder(), "agent-memory-graph"), bank + ".json"));
        String action = args.getString("action") != null ? args.getString("action") : "";
        switch (action) {
            case "create": {
                List<String> tags = new ArrayList<>();
                if (args.getJSONArray("tags") != null) {
                    for (Object tag : args.getJSONArray("tags")) tags.add(tag.toString());
                }
                List<Pair<String, String>> links = new ArrayList<>();
                if (args.getJSONArray("links") != null) {
                    for (Object raw : args.getJSONArray("links")) {
                        if (raw instanceof JSONArray && ((JSONArray) raw).size() == 2) {
                            links.add(new Pair<>(((JSONArray) raw).get(0).toString(),
                                ((JSONArray) raw).get(1).toString()));
                        }
                    }
                }
                agent.ai.MemoryGraph.Node node = graph.create(
                    args.getString("title") != null ? args.getString("title") : "",
                    args.getString("body") != null ? args.getString("body") : "",
                    tags, links);
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("id", node.id);
                out.put("title", node.title);
                return out;
            }
            case "update": {
                List<String> tags = null;
                if (args.getJSONArray("tags") != null) {
                    tags = new ArrayList<>();
                    for (Object tag : args.getJSONArray("tags")) tags.add(tag.toString());
                }
                agent.ai.MemoryGraph.Node node = graph.update(
                    args.getString("id") != null ? args.getString("id") : "",
                    args.getString("body"), args.getString("title"), tags);
                if (node == null) throw new RemoteDenied(404, "记忆不存在");
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("id", node.id);
                return out;
            }
            case "delete": {
                JSONObject out = new JSONObject();
                out.put("ok", graph.remove(args.getString("id") != null ? args.getString("id") : ""));
                return out;
            }
            case "link": {
                JSONObject out = new JSONObject();
                out.put("ok", graph.connect(
                    args.getString("from") != null ? args.getString("from") : "",
                    args.getString("to") != null ? args.getString("to") : "",
                    args.getString("label") != null ? args.getString("label") : "关联"));
                return out;
            }
            case "unlink": {
                JSONObject out = new JSONObject();
                out.put("ok", graph.disconnect(
                    args.getString("from") != null ? args.getString("from") : "",
                    args.getString("to") != null ? args.getString("to") : "",
                    args.getString("label")));
                return out;
            }
            default:
                throw new RemoteDenied(400, "不支持的记忆操作：" + action);
        }
    }
}
