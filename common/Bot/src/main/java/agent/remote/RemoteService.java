package agent.remote;

import java.util.Set;

/** The server's own file is the authority. Remote calls never edit this section. */
public final class RemoteService {
    public final String id;
    public final String baseUrl;
    public final String key;
    public final Set<String> permissions;
    public final Set<String> configPaths;
    public final Set<String> commands;
    public final String username;
    public final String password;

    public RemoteService(String id, String baseUrl, String key, Set<String> permissions,
                         Set<String> configPaths, Set<String> commands, String username, String password) {
        this.id = id;
        this.baseUrl = baseUrl;
        this.key = key;
        this.permissions = permissions;
        this.configPaths = configPaths;
        this.commands = commands;
        this.username = username;
        this.password = password;
    }

    public String getId() { return id; }
    public String getBaseUrl() { return baseUrl; }
    public String getKey() { return key; }
    public Set<String> getPermissions() { return permissions; }
    public Set<String> getConfigPaths() { return configPaths; }
    public Set<String> getCommands() { return commands; }
    public String getUsername() { return username; }
    public String getPassword() { return password; }

    public boolean allows(String operation) {
        return RemotePolicy.OPERATIONS.contains(operation) && permissions.contains(operation);
    }

    public boolean allowsPath(String path) {
        String root = path.contains(".") ? path.substring(0, path.indexOf('.')).toLowerCase() : path.toLowerCase();
        if (root.equals("remote-management") || root.equals("webui-port") || root.equals("webui-bind-address")
                || root.equals("webpanel")
                || path.indexOf('/') >= 0 || path.indexOf('\\') >= 0 || path.indexOf('\u0000') >= 0) {
            return false;
        }
        for (String seg : path.split("\\.")) {
            if (seg.isEmpty() || seg.equals("__proto__") || seg.equals("constructor") || seg.equals("prototype")) {
                return false;
            }
        }
        for (String allowed : configPaths) {
            if (allowed.equals(path)) return true;
            if (allowed.endsWith(".*") && path.startsWith(allowed.substring(0, allowed.length() - 1))) return true;
        }
        return false;
    }

    public boolean allowsCommand(String command) {
        if (command.trim().isEmpty() || command.length() > 512) return false;
        for (int i = 0; i < command.length(); i++) {
            char c = command.charAt(i);
            if (c == '\n' || c == '\r' || c == '\u0000') return false;
        }
        String trimmed = command.trim();
        if (trimmed.startsWith("/")) trimmed = trimmed.substring(1);
        String name = trimmed.contains(" ") ? trimmed.substring(0, trimmed.indexOf(' ')).toLowerCase() : trimmed.toLowerCase();
        // Explicit names only; '*' and namespace/alias tricks are not blanket permissions.
        return commands.contains(name)
            && !name.equals("*") && !name.equals("execute") && !name.equals("sudo") && !name.equals("op")
            && !name.equals("deop") && !name.equals("stop") && !name.equals("restart") && !name.equals("reload");
    }
}
