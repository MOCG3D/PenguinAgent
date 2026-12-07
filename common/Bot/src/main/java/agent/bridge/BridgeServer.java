package agent.bridge;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 跨服务端桥接服务器（Java 手写版，原 Kotlin object 语义 1:1）。
 *
 * 协议：TCP + JSON Lines（每行一个 JSON 对象，UTF-8）。
 * 安全边界：令牌鉴权；下行指令执行必须显式开启 bridge.allow-commands（默认关闭）。
 */
public final class BridgeServer {
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static ServerSocket SERVER_SOCKET = null;
    private static final ConcurrentHashMap<String, Client> CLIENTS = new ConcurrentHashMap<>();
    /** 桥客户端指令执行器（平台注入），null 或关闭时不执行任何下行命令。 */
    private static volatile CommandRunner COMMAND_RUNNER = null;
    private static volatile boolean ALLOW_COMMANDS = false;
    private static final AtomicLong NEXT_REQ_ID = new AtomicLong(1L);
    private static volatile int PORT = 0;

    private BridgeServer() { }

    /** 桥客户端指令执行器。 */
    public interface CommandRunner {
        String run(String command);
    }

    public static final class Client {
        private volatile Socket socket;
        public final String name;
        public final ConcurrentHashMap<String, Boolean> players = new ConcurrentHashMap<>();
        public volatile long lastSeen = System.currentTimeMillis();

        public Client(Socket socket, String name) {
            this.socket = socket;
            this.name = name;
        }

        public Socket getSocket() { return socket; }
        public void setSocket(Socket socket) { this.socket = socket; }

        public void send(String line) {
            Socket s = socket;
            if (s == null) return;
            try {
                s.getOutputStream().write((line + "\n").getBytes(StandardCharsets.UTF_8));
                s.getOutputStream().flush();
            } catch (Throwable ignored) { }
        }
    }

    public static void start(int port, String token, CommandRunner runner, boolean allowCmds) {
        if (RUNNING.get()) return;
        if (port <= 0 || token == null || token.trim().isEmpty()) return;
        COMMAND_RUNNER = runner;
        ALLOW_COMMANDS = allowCmds && runner != null;
        PORT = port;
        RUNNING.set(true);
        Thread t = new Thread(() -> {
            try {
                ServerSocket socket = new ServerSocket();
                socket.bind(new InetSocketAddress(port));
                SERVER_SOCKET = socket;
                while (RUNNING.get()) {
                    Socket client = socket.accept();
                    Thread handler = new Thread(() -> handle(client, token));
                    handler.setDaemon(true);
                    handler.start();
                }
            } catch (Throwable ignored) {
                if (RUNNING.get()) RUNNING.set(false);
            }
        }, "Agent-Bridge");
        t.setDaemon(true);
        t.start();
    }

    public static void stop() {
        RUNNING.set(false);
        try { if (SERVER_SOCKET != null) SERVER_SOCKET.close(); } catch (Exception ignored) { }
        for (Client c : CLIENTS.values()) {
            try { if (c.getSocket() != null) c.getSocket().close(); } catch (Exception ignored) { }
        }
        CLIENTS.clear();
        SERVER_SOCKET = null;
    }

    /** WebUI / 状态接口用的桥状态快照。 */
    public static Map<String, Object> snapshot() {
        List<Map<String, Object>> servers = new ArrayList<>();
        List<Client> sorted = new ArrayList<>(CLIENTS.values());
        sorted.sort((a, b) -> a.name.compareTo(b.name));
        for (Client c : sorted) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", c.name);
            List<String> players = new ArrayList<>(c.players.keySet());
            players.sort(String::compareTo);
            m.put("players", players);
            Socket s = c.getSocket();
            m.put("connected", s != null && !s.isClosed());
            m.put("last-seen", c.lastSeen);
            servers.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("port", PORT);
        out.put("running", RUNNING.get());
        out.put("allow-commands", ALLOW_COMMANDS);
        out.put("servers", servers);
        return out;
    }

    /** 向指定桥客户端下发控制台指令（WebUI / QQ 触发）。 */
    public static void sendCommand(Iterable<String> serverNames, String id, String command) {
        if (!RUNNING.get()) return;
        for (String name : serverNames) {
            Client c = CLIENTS.get(name);
            if (c == null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", "cmd");
            m.put("id", id);
            m.put("command", command);
            c.send(JSON.toJSONString(m));
        }
    }

    /** 向所有桥客户端请求一次在线列表。 */
    public static void requestLists() {
        if (!RUNNING.get()) return;
        for (Client c : CLIENTS.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", "list-req");
            m.put("id", "r" + NEXT_REQ_ID.incrementAndGet());
            c.send(JSON.toJSONString(m));
        }
    }

    private static void handle(Socket socket, String expectedToken) {
        String serverName = "";
        Client client = null;
        try {
            BufferedReader reader = new BufferedReader(
                new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            socket.getOutputStream().write((JSON.toJSONString(mapOf("type", "hello-ok")) + "\n").getBytes());
            socket.getOutputStream().flush();
            while (RUNNING.get()) {
                String line = reader.readLine();
                if (line == null) break;
                JSONObject msg;
                try {
                    msg = JSON.parseObject(line);
                } catch (Exception e) {
                    continue;
                }
                if (msg == null) continue;
                String type = msg.getString("type");
                if ("hello".equals(type)) {
                    if (!expectedToken.equals(msg.getString("token"))) {
                        Map<String, Object> err = mapOf("type", "error", "message", "令牌无效");
                        socket.getOutputStream().write((JSON.toJSONString(err) + "\n").getBytes());
                        return;
                    }
                    String rawName = msg.getString("server");
                    serverName = rawName != null ? rawName.trim() : "";
                    if (serverName.length() > 32) serverName = serverName.substring(0, 32);
                    if (serverName.isEmpty()) serverName = "unnamed";
                    client = new Client(socket, serverName);
                    CLIENTS.put(serverName, client);
                    Map<String, Object> req = mapOf("type", "list-req", "id", "r" + NEXT_REQ_ID.incrementAndGet());
                    client.send(JSON.toJSONString(req));
                } else if ("chat".equals(type)) {
                    String player = orEmpty(msg.getString("player")).trim();
                    String message = orEmpty(msg.getString("message"));
                    if (!player.isEmpty() && !message.isEmpty() && !serverName.isEmpty()) {
                        agent.QClient.broadcastGameMessage(player, message);
                    }
                } else if ("join".equals(type)) {
                    String player = orEmpty(msg.getString("player")).trim();
                    if (!player.isEmpty() && !serverName.isEmpty()) {
                        if (client != null) client.players.putIfAbsent(player, Boolean.TRUE);
                        agent.QClient.broadcastPlayerJoin(player);
                    }
                } else if ("quit".equals(type)) {
                    String player = orEmpty(msg.getString("player")).trim();
                    if (!player.isEmpty() && !serverName.isEmpty()) {
                        if (client != null) client.players.remove(player);
                        agent.QClient.broadcastPlayerQuit(player);
                    }
                } else if ("list".equals(type)) {
                    if (client != null) {
                        client.lastSeen = System.currentTimeMillis();
                        client.players.clear();
                        com.alibaba.fastjson.JSONArray players = msg.getJSONArray("players");
                        if (players != null) {
                            for (int i = 0; i < players.size(); i++) {
                                String p = orEmpty(players.getString(i)).trim();
                                if (!p.isEmpty()) client.players.putIfAbsent(p, Boolean.TRUE);
                            }
                        }
                    }
                } else if ("cmd-result".equals(type)) {
                    if (client != null) client.lastSeen = System.currentTimeMillis();
                    String id = orEmpty(msg.getString("id"));
                    String output = orEmpty(msg.getString("output"));
                    if (output.length() > 500) output = output.substring(0, 500);
                    agent.web.BridgeEvents.onCmdResult(id, Boolean.TRUE.equals(msg.getBoolean("ok")), output, serverName);
                } else if ("cmd".equals(type)) {
                    if (client != null) client.lastSeen = System.currentTimeMillis();
                    String id = orEmpty(msg.getString("id"));
                    if (id.isEmpty()) id = "c" + NEXT_REQ_ID.incrementAndGet();
                    runCommand(client, id, orEmpty(msg.getString("command")));
                } else if ("ping".equals(type)) {
                    socket.getOutputStream().write((JSON.toJSONString(mapOf("type", "pong")) + "\n").getBytes());
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (!serverName.isEmpty()) CLIENTS.remove(serverName);
            try { socket.close(); } catch (Exception ignored) { }
        }
    }

    /** 处理一条下行指令（桥客户端发起）：鉴权 + 开关 + 执行 + 回执。 */
    private static void runCommand(Client client, String id, String command) {
        if (!ALLOW_COMMANDS) {
            client.send(JSON.toJSONString(mapOf("type", "cmd-result", "id", id, "ok", false,
                "output", "桥指令执行未开启（bridge.allow-commands）")));
            return;
        }
        String cmd = command.trim();
        if (cmd.isEmpty() || cmd.length() > 256) {
            client.send(JSON.toJSONString(mapOf("type", "cmd-result", "id", id, "ok", false, "output", "空命令或超长")));
            return;
        }
        Thread t = new Thread(() -> {
            CommandRunner runner = COMMAND_RUNNER;
            String output;
            try {
                output = runner != null ? runner.run(cmd) : "";
            } catch (Throwable thr) {
                output = "执行异常: " + thr.getMessage();
            }
            if (output == null) output = "";
            if (output.length() > 500) output = output.substring(0, 500);
            client.send(JSON.toJSONString(mapOf("type", "cmd-result", "id", id, "ok", true, "output", output)));
        }, "Agent-Bridge-Cmd");
        t.setDaemon(true);
        t.start();
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(String.valueOf(kv[i]), kv[i + 1]);
        return m;
    }

    private static String orEmpty(String s) { return s == null ? "" : s; }
}
