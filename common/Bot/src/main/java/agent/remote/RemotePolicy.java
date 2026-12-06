package agent.remote;

import agent.state.SimpleYaml;
import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

public final class RemotePolicy {
    public static final Set<String> OPERATIONS = new LinkedHashSet<>(Arrays.asList(
        "status.read", "players.read", "inventory.read", "logs.read", "chat.read", "config.read",
        "config.write", "commands.execute", "qq.read", "qq.write", "feedback.read", "feedback.write",
        "feedback.sync", "storage.read", "storage.write", "storage.sync", "backups.read", "backups.restore",
        "status.sync", "players.sync", "chat.sync", "performance.sync", "public-chat.write",
        "ai.config.read", "ai.config.write", "memory.graph.read", "memory.graph.write",
        "bridge.read", "bridge.cmd.write"));

    private static final Pattern SERVICE_NAME = Pattern.compile("[a-z0-9_-]{1,32}");
    private static final Pattern SERVER_KEY = Pattern.compile("hk_[a-f0-9]{48}");
    private static final Pattern REMOTE_SECTION = Pattern.compile("^remote-management:\\s*(#.*)?$");

    private RemotePolicy() { }

    public static List<RemoteService> load(File file) {
        try {
            if (file == null || !file.isFile() || file.length() > 2L * 1024 * 1024) return new ArrayList<>();
            // Parse only this independent, deliberately simple configuration section. Full plugin
            // configuration can contain multiline AI prompts and is parsed by its native adapter.
            List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
            List<Integer> starts = new ArrayList<>();
            for (int i = 0; i < lines.size(); i++) {
                if (REMOTE_SECTION.matcher(lines.get(i)).matches()) starts.add(i);
            }
            if (starts.size() != 1) return new ArrayList<>();
            int start = starts.get(0);
            int end = start + 1;
            while (end < lines.size() && (lines.get(end).trim().isEmpty()
                    || lines.get(end).startsWith(" ") || lines.get(end).replaceFirst("^\\s+", "").startsWith("#"))) {
                end++;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < end; i++) sb.append(lines.get(i)).append('\n');
            Map<String, Object> parsed = SimpleYaml.parse(sb.toString());
            Object section = parsed.get("remote-management");
            @SuppressWarnings("unchecked")
            Map<String, Object> root = section instanceof Map ? (Map<String, Object>) section : new LinkedHashMap<String, Object>();
            return fromMap(root);
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    public static List<RemoteService> fromMap(Map<String, Object> root) {
        if (!Boolean.TRUE.equals(root.get("enabled"))) return new ArrayList<>();
        Object servicesObj = root.get("services");
        if (!(servicesObj instanceof Map)) return new ArrayList<>();
        List<RemoteService> out = new ArrayList<>();
        int count = 0;
        for (Map.Entry<String, Object> e : ((Map<String, Object>) servicesObj).entrySet()) {
            if (count >= 4) break;
            count++;
            String name = e.getKey() == null ? "" : e.getKey();
            if (!(e.getValue() instanceof Map)) continue;
            @SuppressWarnings("unchecked")
            Map<String, Object> v = (Map<String, Object>) e.getValue();
            if (!SERVICE_NAME.matcher(name).matches() || !Boolean.TRUE.equals(v.get("enabled"))) continue;
            URI uri = null;
            try {
                uri = new URI(String.valueOf(v.get("base-url") == null ? "" : v.get("base-url")));
            } catch (Throwable ignored) { }
            if (uri == null) continue;
            String host = uri.getHost() == null ? "" : uri.getHost();
            boolean local = (host.equals("127.0.0.1") || host.equals("localhost") || host.equals("[::1]") || host.equals("::1"))
                && Boolean.TRUE.equals(v.get("allow-loopback-http"));
            if (host.isEmpty() || uri.getUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || !(uri.getPath().equals("") || uri.getPath().equals("/"))
                    || (!"https".equals(uri.getScheme()) && !("http".equals(uri.getScheme()) && local))) {
                continue;
            }
            String key = String.valueOf(v.get("server-key") == null ? "" : v.get("server-key"));
            if (!SERVER_KEY.matcher(key).matches()) continue;
            Set<String> granted = new LinkedHashSet<>();
            Object permissionsObj = v.get("permissions");
            Map<String, Object> permissions = permissionsObj instanceof Map ? (Map<String, Object>) permissionsObj : null;
            if (permissions != null) {
                for (String action : Arrays.asList("read", "write", "sync")) {
                    Object resourcesObj = permissions.get(action);
                    if (!(resourcesObj instanceof List)) continue;
                    for (Object resourceObj : (List<?>) resourcesObj) {
                        if (!(resourceObj instanceof String)) continue;
                        String resource = (String) resourceObj;
                        String operation;
                        if (action.equals("write") && resource.equals("commands")) operation = "commands.execute";
                        else if (action.equals("write") && resource.equals("backups")) operation = "backups.restore";
                        else operation = resource + "." + action;
                        if (OPERATIONS.contains(operation)) granted.add(operation);
                    }
                }
            }
            Object credentialsObj = v.get("temporary-login");
            Map<String, Object> credentials = credentialsObj instanceof Map ? (Map<String, Object>) credentialsObj : null;
            String username = credentials != null && credentials.get("username") != null
                ? String.valueOf(credentials.get("username")) : "";
            String password = credentials != null && credentials.get("password") != null
                ? String.valueOf(credentials.get("password")) : "";
            String baseUrl = uri.toString();
            if (baseUrl.endsWith("/")) baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
            out.add(new RemoteService(name, baseUrl, key, granted,
                strings(v, "config-paths"), strings(v, "command-allowlist"), username, password));
        }
        return out;
    }

    private static Set<String> strings(Map<String, Object> v, String key) {
        Set<String> out = new LinkedHashSet<>();
        Object o = v.get(key);
        if (o instanceof List) {
            for (Object item : (List<?>) o) {
                if (item instanceof String) out.add((String) item);
            }
        }
        return out;
    }
}
