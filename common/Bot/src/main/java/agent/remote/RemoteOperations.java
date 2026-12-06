package agent.remote;

import agent.HuHoBot;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** 远程操作执行（Java 手写版，原 Kotlin object 语义 1:1）。 */
public final class RemoteOperations {
    public static final String MASK = "••••••••";
    private static final Pattern SENSITIVE = Pattern.compile(
        "(?i)(^|[._-])(password|passwd|secret|api[-_]?key|server[-_]?key|access[-_]?token|refresh[-_]?token|token|authorization|cookie|extra[-_]?headers|headers)($|[._-])");

    private RemoteOperations() { }

    public static Map<String, Object> safeValues(Map<String, Object> values) {
        return safeValues(values, true);
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> safeValues(Map<String, Object> values, boolean hideRemote) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : values.entrySet()) {
            String key = e.getKey();
            if (hideRemote && key.startsWith("remote-management")) continue;
            Object value = e.getValue();
            if (SENSITIVE.matcher(key).find() && value != null && !"".equals(value)) {
                out.put(key, MASK);
            } else if (value instanceof Map) {
                Map<String, Object> nested = new LinkedHashMap<>();
                for (Map.Entry<?, ?> ne : ((Map<?, ?>) value).entrySet()) {
                    nested.put(String.valueOf(ne.getKey()), ne.getValue());
                }
                out.put(key, safeValues(nested, hideRemote));
            } else {
                out.put(key, value);
            }
        }
        return out;
    }

    public static File directory(HuHoBot plugin, RemoteService service) {
        RemoteService active = service != null ? service
            : RemotePolicy.load(plugin.getConfigFile()).isEmpty() ? null : RemotePolicy.load(plugin.getConfigFile()).get(0);
        File dir = plugin.getDataDirectory();
        if (dir == null) throw new RemoteDenied(503, "无法确定服务器数据目录");
        return new File(dir, "remote-management/" + (active != null ? active.getId() : "local-ui"));
    }

    public static JSONObject status(HuHoBot plugin) {
        JSONObject out = new JSONObject();
        out.put("name", plugin.getServerName());
        out.put("platform", plugin.getPlatform());
        out.put("version", plugin.getPluginVersion());
        out.put("uptime", ManagementFactory.getRuntimeMXBean().getUptime());
        Runtime runtime = Runtime.getRuntime();
        out.put("memoryUsed", runtime.totalMemory() - runtime.freeMemory());
        out.put("memoryMax", runtime.maxMemory());
        JSONObject specific = plugin.remoteManagementOperation("status.read", new JSONObject());
        if (specific != null) out.putAll(specific);
        return out;
    }

    public static JSONObject execute(HuHoBot plugin, RemoteService service, String operation, JSONObject args) {
        if (service != null && !service.allows(operation)) throw new RemoteDenied(403, "服主未在本地配置中允许此功能");
        if (!RemotePolicy.OPERATIONS.contains(operation) || operation.endsWith(".sync")) {
            throw new RemoteDenied(400, "不支持的操作");
        }
        switch (operation) {
            case "status.read":
                return status(plugin);
            case "config.read": {
                JSONObject out = new JSONObject();
                JSONArray schema = JSON.parseArray(agent.web.WebUiSchema.INSTANCE.toJson());
                JSONArray filtered = new JSONArray();
                for (Object o : schema) {
                    if (o instanceof JSONObject && !"remote-management".equals(((JSONObject) o).getString("key"))) {
                        filtered.add(o);
                    }
                }
                out.put("schema", filtered);
                out.put("values", safeValues(plugin.getWebUiConfigValues()));
                out.put("revision", revision(plugin));
                out.put("writablePaths", service != null ? new ArrayList<>(service.getConfigPaths()) : new ArrayList<String>());
                return out;
            }
            case "config.write":
                return save(plugin, service, args, "config.write");
            case "backups.restore": {
                RemoteBackups store = new RemoteBackups(directory(plugin, service));
                JSONObject backup;
                if (service == null || store.local()) {
                    backup = null;
                    for (JSONObject b : store.read()) {
                        if (b.getString("id").equals(args.getString("backup_id"))) { backup = b; break; }
                    }
                } else {
                    backup = args.getJSONObject("backup");
                }
                if (backup == null) throw new RemoteDenied(404, "备份不存在");
                String text = store.crypto.restore(backup.getString("ciphertext"));
                JSONObject parsed = plugin.remoteManagementOperation("backup.changes",
                    new JSONObject().fluentPut("content", text));
                if (parsed == null) throw new RemoteDenied(501, "当前服务端不支持恢复配置");
                JSONObject permitted = new JSONObject();
                class Collector {
                    void collect(String prefix, Object value) {
                        if (value instanceof Map) {
                            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                                collect(prefix.isEmpty() ? String.valueOf(e.getKey()) : prefix + "." + e.getKey(), e.getValue());
                            }
                            return;
                        }
                        if (service == null || service.allowsPath(prefix)) permitted.put(prefix, value);
                    }

                    void removed(String prefix, Object value) {
                        if (value instanceof Map) {
                            for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                                removed(prefix.isEmpty() ? String.valueOf(e.getKey()) : prefix + "." + e.getKey(), e.getValue());
                            }
                            return;
                        }
                        if (!permitted.containsKey(prefix) && (service == null || service.allowsPath(prefix))) {
                            permitted.put(prefix, null);
                        }
                    }
                }
                Collector collector = new Collector();
                for (Map.Entry<String, Object> e : parsed.entrySet()) collector.collect(e.getKey(), e.getValue());
                for (Map.Entry<String, Object> e : plugin.getWebUiConfigValues().entrySet()) {
                    collector.removed(e.getKey(), e.getValue());
                }
                return save(plugin, service,
                    new JSONObject().fluentPut("revision", args.getString("revision")).fluentPut("changes", permitted),
                    "backups.restore");
            }
            case "commands.execute": {
                String command = trimOrEmpty(args.getString("command"));
                if (service != null && !service.allowsCommand(command)) {
                    throw new RemoteDenied(403, "本地指令允许列表未允许此指令");
                }
                if (command.isEmpty() || command.length() > 512) throw new RemoteDenied(400, "指令格式无效");
                for (int i = 0; i < command.length(); i++) {
                    char c = command.charAt(i);
                    if (c == '\n' || c == '\r' || c == '\u0000') throw new RemoteDenied(400, "指令格式无效");
                }
                try {
                    String output = plugin.dispatchCommand(command).get(20, TimeUnit.SECONDS).getRawString();
                    JSONObject out = new JSONObject();
                    out.put("output", output.length() > 64000 ? output.substring(0, 64000) : output);
                    out.put("confirmed", true);
                    return out;
                } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
                    throw new RemoteDenied(504, "指令执行超时或失败");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RemoteDenied(504, "指令执行被中断");
                }
            }
            case "logs.read": {
                Integer limit = args.getInteger("limit");
                int lines = limit != null && limit > 0 ? Math.min(limit, 200) : 100;
                String query = args.getString("query");
                if (query != null && query.length() > 100) query = query.substring(0, 100);
                String text = plugin.getServerLogs(lines, query);
                String category = trimOrEmpty(args.getString("category"));
                String filtered = category.isEmpty() ? text : filterLines(text, category);
                JSONObject out = new JSONObject();
                out.put("text", filtered.length() > 64000 ? filtered.substring(filtered.length() - 64000) : filtered);
                if (!category.isEmpty()) out.put("category", category);
                return out;
            }
            case "players.read": {
                JSONObject specific = plugin.remoteManagementOperation(operation, args);
                if (specific != null) return specific;
                JSONObject out = new JSONObject();
                String q = trimOrEmpty(args.getString("query"));
                if (q.length() > 80) q = q.substring(0, 80);
                int offset = Math.min(Math.max(args.getIntValue("offset"), 0), 1000000);
                int limit = args.getIntValue("limit");
                if (limit <= 0) limit = 30;
                limit = Math.min(limit, 50);
                List<String> names = new ArrayList<>();
                for (String n : plugin.getOnlineList()) {
                    if (n.toLowerCase().contains(q.toLowerCase())) names.add(n);
                }
                java.util.Collections.sort(names);
                JSONArray players = new JSONArray();
                for (int i = offset; i < Math.min(offset + limit, names.size()); i++) {
                    JSONObject p = new JSONObject();
                    p.put("name", names.get(i));
                    p.put("online", true);
                    players.add(p);
                }
                out.put("players", players);
                out.put("next", offset + limit < names.size() ? offset + limit : null);
                out.put("total", names.size());
                out.put("scope", "online");
                return out;
            }
            case "qq.read": {
                JSONObject out = new JSONObject();
                out.put("connected", agent.QClient.INSTANCE.getStarter() != null);
                out.put("groups", plugin.getGroupOpenIdList());
                out.put("qr", plugin.getQrAuthState());
                return out;
            }
            case "qq.write": {
                JSONObject out = new JSONObject();
                String action = args.getString("action");
                boolean accepted;
                if ("start".equals(action)) accepted = plugin.startQrAuth();
                else if ("cancel".equals(action)) accepted = plugin.cancelQrAuth();
                else throw new RemoteDenied(400, "不支持的授权操作");
                out.put("accepted", accepted);
                return out;
            }
            case "backups.read": {
                JSONObject out = new JSONObject();
                out.put("backups", new RemoteBackups(directory(plugin, service)).metadata());
                return out;
            }
            case "storage.read":
                return new RemoteDataStore(directory(plugin, service)).report();
            case "ai.config.read": {
                JSONObject out = plugin.remoteManagementOperation("ai.read", args);
                if (out == null) throw new RemoteDenied(501, "当前服务端不支持 AI 配置读写");
                return out;
            }
            case "ai.config.write": {
                JSONObject out = plugin.remoteManagementOperation("ai.write", args);
                if (out == null) throw new RemoteDenied(501, "当前服务端不支持 AI 配置读写");
                return out;
            }
            case "memory.graph.read": {
                JSONObject out = plugin.remoteManagementOperation("memory.graph", args);
                if (out == null) throw new RemoteDenied(501, "当前服务端不支持记忆库查看");
                return out;
            }
            case "memory.graph.write": {
                JSONObject out = plugin.remoteManagementOperation("memory.graph.write", args);
                if (out == null) throw new RemoteDenied(501, "当前服务端不支持记忆库编辑");
                return out;
            }
            case "storage.write": {
                RemoteDataStore store = new RemoteDataStore(directory(plugin, service));
                String action = args.getString("action");
                if (action == null) throw new RemoteDenied(400, "缺少存储迁移动作");
                if ("prepare".equals(action)) {
                    String encoded = args.getString("packageBase64");
                    if (encoded == null) throw new RemoteDenied(400, "缺少迁移数据包");
                    if (encoded.length() > 1200000) throw new RemoteDenied(413, "迁移数据包超过安全上限");
                    byte[] bytes;
                    try {
                        bytes = Base64.getDecoder().decode(encoded);
                    } catch (IllegalArgumentException e) {
                        throw new RemoteDenied(400, "迁移数据包编码无效");
                    }
                    String text;
                    try {
                        text = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
                    } catch (Exception e) {
                        throw new RemoteDenied(400, "迁移数据包不是有效 UTF-8");
                    }
                    String sha = args.getString("sha256");
                    return store.prepare(text, sha == null ? "" : sha);
                }
                if ("activate".equals(action)) {
                    String sha = args.getString("sha256");
                    return store.activate(sha == null ? "" : sha);
                }
                if ("cancel".equals(action)) {
                    String sha = args.getString("sha256");
                    return store.cancel(sha == null ? "" : sha);
                }
                throw new RemoteDenied(400, "不支持的存储迁移动作");
            }
            case "bridge.read": {
                JSONObject out = new JSONObject();
                out.put("bridge", JSON.toJSON(agent.bridge.BridgeServer.INSTANCE.snapshot()));
                out.put("cmdResults", JSON.toJSON(agent.web.BridgeEvents.INSTANCE.snapshot()));
                return out;
            }
            case "bridge.cmd.write": {
                String command = trimOrEmpty(args.getString("command"));
                if (command.isEmpty()) throw new RemoteDenied(400, "命令不能为空");
                if (command.length() > 256) throw new RemoteDenied(400, "命令格式不正确");
                for (int i = 0; i < command.length(); i++) {
                    char c = command.charAt(i);
                    if (c == '\n' || c == '\r' || c == '\u0000') throw new RemoteDenied(400, "命令格式不正确");
                }
                String target = trimOrEmpty(args.getString("server"));
                Map<String, Object> snap = agent.bridge.BridgeServer.INSTANCE.snapshot();
                Object serversObj = snap.get("servers");
                List<Map<String, Object>> servers = new ArrayList<>();
                if (serversObj instanceof List) {
                    for (Object o : (List<?>) serversObj) {
                        if (o instanceof Map) servers.add((Map<String, Object>) o);
                    }
                }
                List<String> names = new ArrayList<>();
                for (Map<String, Object> s : servers) {
                    boolean connected = Boolean.TRUE.equals(s.get("connected"));
                    boolean match = target.isEmpty() || target.equals(String.valueOf(s.get("name")));
                    if (connected && match) names.add(String.valueOf(s.get("name")));
                }
                if (names.isEmpty()) {
                    throw new RemoteDenied(404, "没有已连接的桥客户端" + (target.isEmpty() ? "" : "（" + target + "）"));
                }
                String id = "w" + System.nanoTime();
                agent.bridge.BridgeServer.INSTANCE.sendCommand(names, id, command);
                JSONObject out = new JSONObject();
                out.put("sent", names);
                out.put("id", id);
                return out;
            }
            case "feedback.read": {
                RemoteDataStore store = new RemoteDataStore(directory(plugin, service));
                if (store.isLocal()) return store.feedback(args);
                JSONObject out = plugin.remoteManagementOperation(operation, args);
                if (out == null) throw new RemoteDenied(501, "当前服务器不支持反馈读取");
                return out;
            }
            case "feedback.write":
                return new RemoteDataStore(directory(plugin, service)).writeFeedback(args);
            default: {
                JSONObject out = plugin.remoteManagementOperation(operation, args);
                if (out == null) throw new RemoteDenied(501, "当前服务端不支持此功能");
                return out;
            }
        }
    }

    private static String filterLines(String text, String category) {
        StringBuilder sb = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            if (line.toLowerCase().contains(category.toLowerCase())) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
            }
        }
        return sb.toString();
    }

    private static String trimOrEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    public static String revision(HuHoBot plugin) {
        try {
            File file = plugin.getConfigFile();
            String text = file == null ? "" : new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            return RemoteCrypto.sha256(text);
        } catch (Exception e) {
            return RemoteCrypto.sha256("");
        }
    }

    private static synchronized JSONObject save(HuHoBot plugin, RemoteService service, JSONObject args, String operation) {
        File file = plugin.getConfigFile();
        if (file == null) throw new RemoteDenied(503, "配置文件不可用");
        try {
            String before = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            String revision = RemoteCrypto.sha256(before);
            if (!revision.equals(args.getString("revision"))) {
                throw new RemoteDenied(409, "配置已改变，请重新读取后再保存");
            }
            JSONObject input = args.getJSONObject("changes");
            if (input == null) throw new RemoteDenied(400, "缺少配置变更");
            JSONObject changes = new JSONObject();
            class Flattener {
                void flatten(String prefix, Object value) {
                    if (value instanceof Map) {
                        for (Map.Entry<?, ?> e : ((Map<?, ?>) value).entrySet()) {
                            flatten(prefix.isEmpty() ? String.valueOf(e.getKey()) : prefix + "." + e.getKey(), e.getValue());
                        }
                        return;
                    }
                    if (MASK.equals(value)) return;
                    if (service != null && !service.allowsPath(prefix)) {
                        throw new RemoteDenied(403, "本地配置未允许修改：" + prefix);
                    }
                    changes.put(prefix, value);
                }
            }
            Flattener flattener = new Flattener();
            for (Map.Entry<String, Object> e : input.entrySet()) flattener.flatten(e.getKey(), e.getValue());
            if (changes.isEmpty()) {
                JSONObject out = new JSONObject();
                out.put("unchanged", true);
                out.put("revision", revision);
                return out;
            }
            RemoteBackups backups = new RemoteBackups(directory(plugin, service));
            JSONObject backup = backups.prepare(before);
            // Durable, encrypted recovery record exists before the file can change. A timeout
            // must not lose the old configuration or evict the two confirmed snapshots.
            File recovery = new File(backups.directory, "save-recovery.json");
            RemoteCrypto.atomic(recovery, backup.toJSONString());

            RemoteService live = null;
            if (service != null) {
                for (RemoteService s : RemotePolicy.load(file)) {
                    if (s.getId().equals(service.getId()) && s.getKey().equals(service.getKey())
                            && s.getBaseUrl().equals(service.getBaseUrl())) {
                        live = s;
                        break;
                    }
                }
            }
            final RemoteService liveService = live;
            kotlin.jvm.functions.Function0<Boolean> guard = () -> {
                if (liveService == null || !liveService.allows(operation)) return liveService == null;
                for (String key : changes.keySet()) {
                    if (!liveService.allowsPath(key)) return false;
                }
                return true;
            };
            if (!plugin.applyManagedWebUiConfigChanges(changes, revision, guard)) {
                throw new RemoteDenied(503, "服务器未确认配置保存，请核对实际配置后重试");
            }
            if (backups.local() || service == null) {
                backups.commit(backup);
                recovery.delete();
            }
            JSONObject out = new JSONObject();
            out.put("revision", revision(plugin));
            out.put("backup", backup);
            out.put("confirmed", true);
            return out;
        } catch (RemoteDenied e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
