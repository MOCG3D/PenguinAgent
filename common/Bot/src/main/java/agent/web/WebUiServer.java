package agent.web;

import agent.HuHoBot;
import agent.MenuManager;
import agent.web.WebRequestPolicy;
import agent.QClient;
import agent.addon.AddonCenterClient;
import agent.addon.InstalledAddonStore;
import agent.provider.BotShared;
import agent.state.GroupDirectory;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * HuHoBot WebUI 管理服务器（Java 手写版，原 Kotlin object 语义 1:1）。
 *
 * 在 5678 端口提供：图形化配置界面、登录鉴权、配置读取 / 保存 / 重载 / 修改密码。
 */
public final class WebUiServer {

    private static final int DEFAULT_PORT = 5678;
    private static final long TOKEN_TTL_MILLIS = 24 * 60 * 60 * 1000L;
    private static final Pattern TTS_FILE_RE = Pattern.compile("tts-\\d+-[A-Za-z0-9_]+\\.(wav|mp3|pcm16?)");
    private static final Pattern SAFE_NAME_RE = Pattern.compile("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]");

    private static HttpServer HTTP_SERVER = null;
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    private static ExecutorService EXECUTOR = null;
    private static final Map<String, Long> TOKENS = new ConcurrentHashMap<>();

    private WebUiServer() { }

    /** 启动 WebUI 服务器；已在运行时直接返回。 */
    public static synchronized void start() {
        if (RUNNING.get()) return;
        try {
            HuHoBot plugin = BotShared.getPlugin();
            int port = plugin.getWebUiPort();
            String bind = plugin.getWebUiBindAddress();
            String bindAddress = bind != null && !bind.trim().isEmpty() ? bind.trim() : "127.0.0.1";
            HttpServer server = HttpServer.create(new InetSocketAddress(bindAddress, port), 64);
            ExecutorService pool = new java.util.concurrent.ThreadPoolExecutor(2, 4, 30L,
                java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<Runnable>(64),
                task -> { Thread thread = new Thread(task, "HuHoBot-WebUI"); thread.setDaemon(true); return thread; },
                new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
            server.setExecutor(pool);
            EXECUTOR = pool;
            server.createContext("/", WebUiServer::handle);
            server.start();
            HTTP_SERVER = server;
            RUNNING.set(true);
            plugin.log_info("网页配置UI已在" + bindAddress + ":" + port + "启动"
                + ("127.0.0.1".equals(bindAddress) ? "" : "（已绑定非回环地址，请注意安全风险）"));
            String generated = WebUiPassword.ensureGenerated();
            if (!generated.isEmpty()) {
                plugin.log_info("WebUI 管理密码（仅首次启动自动生成，可用 " + plugin.getGameCommandPath("huhobot")
                    + " password 修改）: " + generated);
            } else {
                plugin.log_info("WebUI 管理密码: 已设置（可用 " + plugin.getGameCommandPath("huhobot") + " password 修改）");
            }
        } catch (Exception error) {
            if (EXECUTOR != null) EXECUTOR.shutdownNow();
            EXECUTOR = null;
            BotShared.getPlugin().log_warning("WebUI 启动失败（端口可能被占用）: " + error.getMessage());
        }
    }

    /** 停止 WebUI 服务器。 */
    public static synchronized void stop() {
        if (!RUNNING.get()) return;
        try {
            if (HTTP_SERVER != null) HTTP_SERVER.stop(0);
        } catch (Exception ignored) { }
        HTTP_SERVER = null;
        if (EXECUTOR != null) EXECUTOR.shutdownNow();
        EXECUTOR = null;
        RUNNING.set(false);
        TOKENS.clear();
        WebRequestPolicy.clear();
    }

    /** 游戏内 /hb password 修改密码后，清除已登录的旧令牌。 */
    public static void invalidateAllTokens() {
        TOKENS.clear();
    }

    private static void handle(HttpExchange exchange) {
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("X-Frame-Options", "DENY");
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        exchange.getResponseHeaders().set("Content-Security-Policy",
            "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data: https:; "
                + "font-src 'self' data:; media-src 'self' data:; connect-src 'self'; object-src 'none'; "
                + "base-uri 'none'; frame-ancestors 'none'; form-action 'self'");
        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            // Central guard: adding a route can no longer accidentally omit authentication.
            if (path.startsWith("/api/")) {
                if (!WebRequestPolicy.sameOrigin(exchange)) {
                    respond(exchange, 403, "{\"error\":\"跨站请求被拒绝\"}");
                    return;
                }
                if (!WebRequestPolicy.allow(exchange, path.equals("/api/login"))) {
                    exchange.getResponseHeaders().set("Retry-After", "60");
                    respond(exchange, 429, "{\"error\":\"请求过于频繁，请稍后重试\"}");
                    return;
                }
                if (!path.equals("/api/login") && !authorize(exchange)) return;
            }

            if (path.equals("/") || path.equals("/index.html")) {
                serveResource(exchange, "/webui/index.html", "text/html; charset=utf-8");
            } else if (path.equals("/app.js")) {
                serveResource(exchange, "/webui/app.js", "application/javascript; charset=utf-8");
            } else if (path.equals("/agent")) {
                serveResource(exchange, "/webui/agent.html", "text/html; charset=utf-8");
            } else if (path.equals("/agent.js")) {
                serveResource(exchange, "/webui/agent.js", "application/javascript; charset=utf-8");
            } else if (path.equals("/style.css")) {
                serveResource(exchange, "/webui/style.css", "text/css; charset=utf-8");
            } else if (path.equals("/manage") && method.equals("GET")) {
                serveResource(exchange, "/management/index.html", "text/html; charset=utf-8");
            } else if (path.equals("/management/app.js") && method.equals("GET")) {
                serveResource(exchange, "/management/app.js", "application/javascript; charset=utf-8");
            } else if (path.equals("/management/style.css") && method.equals("GET")) {
                serveResource(exchange, "/management/style.css", "text/css; charset=utf-8");
            } else if (path.equals("/management/env-bg.png") && method.equals("GET")) {
                serveResource(exchange, "/assets/internal/env-bg.png", "image/png");
            } else if (path.equals("/api/agent/start") && method.equals("POST")) {
                JSONObject body = parseBody(exchange);
                String task = body != null ? body.getString("task") : null;
                if (task == null || task.trim().isEmpty() || task.length() > 16000) {
                    respond(exchange, 400, "{\"error\":\"任务不能为空且不得超过 16000 字符\"}");
                } else if (agent.ai.AgentManager.webList().stream().filter(item ->
                    !Boolean.TRUE.equals(item.get("finished")) && !Boolean.TRUE.equals(item.get("stopped"))).count() >= 4) {
                    respond(exchange, 429, "{\"error\":\"网页会话并发已达上限\"}");
                } else {
                    String id = agent.ai.AgentManager.startWebAgent(BotShared.getPlugin(), task);
                    if (!id.matches("[a-f0-9-]{36}")) {
                        respond(exchange, 503, JSON.toJSONString(java.util.Collections.singletonMap("error", id)));
                    } else {
                        JSONObject result = new JSONObject(); result.put("ok", true); result.put("sessionId", id);
                        respond(exchange, 200, result.toJSONString());
                    }
                }
            } else if (path.equals("/api/agent/session") && method.equals("GET")) {
                String id = parseQuery(exchange).get("id");
                Map<String, Object> session = id == null ? java.util.Collections.emptyMap() : agent.ai.AgentManager.webSnapshot(id);
                if (session.isEmpty()) respond(exchange, 404, "{\"error\":\"会话不存在\"}");
                else {
                    JSONObject result = new JSONObject(); result.put("ok", true); result.put("session", session);
                    respond(exchange, 200, result.toJSONString());
                }
            } else if (path.equals("/api/agent/list") && method.equals("GET")) {
                JSONObject result = new JSONObject(); result.put("ok", true); result.put("sessions", agent.ai.AgentManager.webList());
                respond(exchange, 200, result.toJSONString());
            } else if (path.equals("/api/agent/stop") && method.equals("POST")) {
                JSONObject body = parseBody(exchange);
                String id = body != null ? body.getString("sessionId") : null;
                boolean stopped = id != null && agent.ai.AgentManager.stopWebAgent(id);
                respond(exchange, stopped ? 200 : 404, stopped ? "{\"ok\":true}" : "{\"error\":\"会话不存在\"}");
            } else if (path.equals("/api/agent/sessions") && method.equals("GET")) {
                JSONObject result = new JSONObject();
                result.put("ok", true);
                result.put("sessions", agent.ai.AgentManager.webList());
                respond(exchange, 200, result.toJSONString());
            } else if (path.startsWith("/api/agent/session/") && method.equals("GET")) {
                String[] parts = path.split("/");
                String sessionId = parts.length >= 4 ? parts[3] : null;
                if (sessionId == null || sessionId.isEmpty()) {
                    respond(exchange, 400, "{\"error\":\"缺少会话 ID\"}");
                } else {
                    JSONObject result = new JSONObject();
                    result.put("ok", true);
                    result.put("sessionId", sessionId);
                    result.put("messages", agent.ai.AgentManager.webSessionMessages(sessionId));
                    respond(exchange, 200, result.toJSONString());
                }
            } else if (path.startsWith("/api/agent/session/") && method.equals("DELETE")) {
                String[] parts = path.split("/");
                String sessionId = parts.length >= 4 ? parts[3] : null;
                if (sessionId == null || sessionId.isEmpty()) {
                    respond(exchange, 400, "{\"error\":\"缺少会话 ID\"}");
                } else {
                    boolean deleted = agent.ai.AgentManager.webDeleteSession(sessionId);
                    respond(exchange, deleted ? 200 : 404, deleted ? "{\"ok\":true}" : "{\"error\":\"会话不存在\"}");
                }
            } else if (path.equals("/api/agent/config") && method.equals("GET")) {
                JSONObject result = new JSONObject();
                result.put("ok", true);
                result.put("config", agent.ai.AgentManager.webAgentConfig(BotShared.getPlugin()));
                respond(exchange, 200, result.toJSONString());
            } else if (path.equals("/api/agent/config") && method.equals("POST")) {
                JSONObject body = parseBody(exchange);
                if (body == null) {
                    respond(exchange, 400, "{\"error\":\"bad request\"}");
                } else {
                    JSONObject result = agent.ai.AgentManager.webSaveAgentConfig(BotShared.getPlugin(), body);
                    respond(exchange, 200, result.toJSONString());
                }
            } else if (path.equals("/api/agent/think") && method.equals("GET")) {
                JSONObject result = new JSONObject();
                result.put("ok", true);
                result.put("config", agent.ai.AgentManager.webThinkConfig(BotShared.getPlugin()));
                respond(exchange, 200, result.toJSONString());
            } else if (path.equals("/api/agent/think") && method.equals("POST")) {
                JSONObject body = parseBody(exchange);
                if (body == null) {
                    respond(exchange, 400, "{\"error\":\"bad request\"}");
                } else {
                    JSONObject result = agent.ai.AgentManager.webSaveThinkConfig(BotShared.getPlugin(), body);
                    respond(exchange, 200, result.toJSONString());
                }
            } else if (path.equals("/api/agent/search") && method.equals("GET")) {
                JSONObject result = new JSONObject();
                result.put("ok", true);
                result.put("config", agent.ai.AgentManager.webSearchConfig(BotShared.getPlugin()));
                respond(exchange, 200, result.toJSONString());
            } else if (path.equals("/api/agent/search") && method.equals("POST")) {
                JSONObject body = parseBody(exchange);
                if (body == null) {
                    respond(exchange, 400, "{\"error\":\"bad request\"}");
                } else {
                    JSONObject result = agent.ai.AgentManager.webSaveSearchConfig(BotShared.getPlugin(), body);
                    respond(exchange, 200, result.toJSONString());
                }
            } else if (path.equals("/api/billing/usage") && method.equals("GET")) {
                JSONObject result = new JSONObject();
                result.put("ok", true);
                result.put("config", agent.ai.AgentManager.webBillingUsage(BotShared.getPlugin()));
                respond(exchange, 200, result.toJSONString());
            } else if (path.equals("/api/billing/config") && method.equals("POST")) {
                JSONObject body = parseBody(exchange);
                if (body == null) {
                    respond(exchange, 400, "{\"error\":\"bad request\"}");
                } else {
                    JSONObject result = agent.ai.AgentManager.webSaveBillingConfig(BotShared.getPlugin(), body);
                    respond(exchange, 200, result.toJSONString());
                }
            } else if (path.equals("/api/context/stats") && method.equals("GET")) {
                JSONObject result = new JSONObject();
                result.put("ok", true);
                result.put("stats", agent.ai.AgentManager.webContextStats(BotShared.getPlugin()));
                respond(exchange, 200, result.toJSONString());
            } else if (path.equals("/api/management/state") && method.equals("GET")) {
                handleManagementState(exchange);
            } else if (path.equals("/api/management/rpc") && method.equals("POST")) {
                handleManagementRpc(exchange);
            } else if (path.equals("/api/login") && method.equals("POST")) {
                handleLogin(exchange);
            } else if (path.equals("/api/config") && method.equals("GET")) {
                handleGetConfig(exchange);
            } else if (path.equals("/api/config") && method.equals("POST")) {
                handleSaveConfig(exchange);
            } else if (path.equals("/api/group-config/reset") && method.equals("POST")) {
                handleResetGroupConfig(exchange);
            } else if (path.equals("/api/group-panel/rebuild") && method.equals("POST")) {
                handleRebuildGroupPanel(exchange);
            } else if (path.equals("/api/status") && method.equals("GET")) {
                handleStatus(exchange);
            } else if (path.equals("/api/qr/status") && method.equals("GET")) {
                handleQrStatus(exchange);
            } else if (path.equals("/api/qr/start") && method.equals("POST")) {
                handleQrStart(exchange);
            } else if (path.equals("/api/qr/cancel") && method.equals("POST")) {
                handleQrCancel(exchange);
            } else if (path.equals("/api/addons") && method.equals("GET")) {
                handleAddonList(exchange);
            } else if (path.equals("/api/addons/install") && method.equals("POST")) {
                handleAddonInstall(exchange);
            } else if (path.equals("/api/addons/remove") && method.equals("POST")) {
                handleAddonRemove(exchange);
            } else if (path.equals("/api/password") && method.equals("POST")) {
                handlePassword(exchange);
            } else if (path.startsWith("/tts-cache/")) {
                serveTtsCache(exchange, path.substring("/tts-cache/".length()));
            } else {
                respond(exchange, 404, "{\"error\":\"Not Found\"}");
            }
        } catch (agent.remote.RemoteDenied error) {
            try {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("error", error.getMessage());
                respond(exchange, error.code, JSON.toJSONString(m));
            } catch (Throwable ignored) { }
        } catch (Throwable error) {
            try {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("error", error.getMessage() != null ? error.getMessage() : "internal error");
                respond(exchange, 500, JSON.toJSONString(m));
            } catch (Throwable ignored) { }
        } finally {
            exchange.close();
        }
    }

    // ---------------------------------------------------------------- 静态资源

    /** TTS 语音缓存文件服务：文件名严格校验，防路径穿越。 */
    private static void serveTtsCache(HttpExchange exchange, String fileName) {
        if (!TTS_FILE_RE.matcher(fileName).matches()) {
            respond(exchange, 404, "Not Found");
            return;
        }
        HuHoBot plugin = BotShared.getPluginOrNull();
        File dir = null;
        try {
            File dataDir = plugin.getDataDirectory();
            dir = dataDir != null ? new File(dataDir, "tts-cache") : null;
        } catch (Throwable ignored) { }
        File file = dir != null ? new File(dir, fileName) : null;
        if (file == null || !file.isFile()) {
            respond(exchange, 404, "Not Found");
            return;
        }
        try {
            byte[] bytes = Files.readAllBytes(file.toPath());
            exchange.getResponseHeaders().set("Content-Type",
                fileName.endsWith(".mp3") ? "audio/mpeg" : "audio/wav");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, bytes.length);
            OutputStream os = exchange.getResponseBody();
            os.write(bytes);
            os.close();
        } catch (Exception ignored) { }
    }

    private static void serveResource(HttpExchange exchange, String resourcePath, String contentType) {
        InputStream stream = WebUiServer.class.getResourceAsStream(resourcePath);
        if (stream == null) {
            respond(exchange, 404, "Not Found");
            return;
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) > 0) out.write(buf, 0, n);
            stream.close();
            byte[] bytes = out.toByteArray();
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, bytes.length);
            OutputStream os = exchange.getResponseBody();
            os.write(bytes);
            os.close();
        } catch (Exception ignored) { }
    }

    // ---------------------------------------------------------------- API

    private static void handleLogin(HttpExchange exchange) {
        JSONObject body = parseBody(exchange);
        if (body == null) {
            respond(exchange, 400, "{\"error\":\"bad request\"}");
            return;
        }
        String password = body.getString("password");
        if (!WebUiPassword.verify(password != null ? password : "")) {
            respond(exchange, 401, "{\"error\":\"密码错误\"}");
            return;
        }
        String token = generateToken();
        TOKENS.put(token, System.currentTimeMillis() + TOKEN_TTL_MILLIS);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("token", token);
        respond(exchange, 200, JSON.toJSONString(m));
    }

    private static void handleManagementState(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        HuHoBot plugin = BotShared.getPlugin();
        Map<String, Object> payload = new LinkedHashMap<>();
        Map<String, Object> server = new LinkedHashMap<>();
        server.put("name", plugin.getServerName());
        payload.put("ok", true);
        payload.put("server", server);
        payload.put("connected", true);
        payload.put("platform", plugin.getPlatform());
        payload.put("version", plugin.getPluginVersion());
        payload.put("capabilities", agent.remote.RemotePolicy.OPERATIONS);
        payload.put("snapshot", agent.remote.RemoteOperations.status(plugin));
        payload.put("services", agent.remote.RemoteManagement.status());
        respond(exchange, 200, JSON.toJSONString(payload));
    }

    private static void handleManagementRpc(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        JSONObject body = parseBody(exchange);
        if (body == null) {
            respond(exchange, 400, "{\"ok\":false,\"error\":\"请求格式不正确\"}");
            return;
        }
        String operation = body.getString("operation");
        operation = operation != null ? operation : "";
        if (operation.equals("commands.execute") && !body.getBooleanValue("confirm")) {
            respond(exchange, 400, "{\"ok\":false,\"error\":\"执行前需要确认\"}");
            return;
        }
        try {
            JSONObject args = body.getJSONObject("arguments");
            JSONObject data = agent.remote.RemoteOperations.execute(BotShared.getPlugin(), null, operation,
                args != null ? args : new JSONObject());
            data.remove("backup");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", true);
            m.put("data", data);
            respond(exchange, 200, JSON.toJSONString(m));
        } catch (agent.remote.RemoteDenied error) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", false);
            m.put("error", error.getMessage());
            respond(exchange, error.code, JSON.toJSONString(m));
        } catch (Exception ignored) {
            respond(exchange, 503, "{\"ok\":false,\"error\":\"服务器未确认操作，请查看实际状态\"}");
        }
    }

    private static void handleGetConfig(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        HuHoBot plugin = BotShared.getPlugin();
        String group = parseQuery(exchange).get("group");
        group = group != null ? group.trim() : "";
        JSONObject payload = new JSONObject();
        JSONArray schema = JSON.parseArray(WebUiSchema.toJson());
        payload.put("schema", schema);
        payload.put("platform", plugin.getPlatform());
        scheduleGroupNameRefresh(plugin);
        payload.put("groupNames", JSON.toJSON(GroupDirectory.snapshot()));
        payload.put("groups", JSON.toJSON(plugin.getGroupOpenIdList()));
        if (!group.isEmpty()) {
            payload.put("scope", "group");
            payload.put("groupId", group);
            payload.put("values", JSON.toJSON(
                agent.remote.RemoteOperations.safeValues(plugin.getWebUiGroupConfigValues(group), false)));
        } else {
            payload.put("scope", "global");
            payload.put("values", JSON.toJSON(
                agent.remote.RemoteOperations.safeValues(plugin.getWebUiConfigValues(), false)));
        }
        respond(exchange, 200, payload.toJSONString());
    }

    /** 群名称走网络查询，后台刷新，本次先用缓存名称返回。 */
    private static void scheduleGroupNameRefresh(HuHoBot plugin) {
        List<String> stale = new ArrayList<>();
        for (String openId : plugin.getGroupOpenIdList()) {
            if (GroupDirectory.isStale(openId)) stale.add(openId);
        }
        if (stale.isEmpty()) return;
        plugin.submitAsync(() -> QClient.refreshGroupNames(stale));
    }

    private static void handleSaveConfig(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        String group = parseQuery(exchange).get("group");
        group = group != null ? group.trim() : "";
        JSONObject body = parseBody(exchange);
        if (body == null) {
            respond(exchange, 400, "{\"error\":\"bad request\"}");
            return;
        }
        JSONObject changes = body.getJSONObject("changes");
        if (changes == null) {
            respond(exchange, 400, "{\"error\":\"changes required\"}");
            return;
        }
        changes.entrySet().removeIf(e -> agent.remote.RemoteOperations.MASK.equals(e.getValue()));
        boolean applied = !group.isEmpty()
            ? BotShared.getPlugin().applyWebUiGroupConfigChanges(group, changes)
            : BotShared.getPlugin().applyWebUiConfigChanges(changes);
        if (applied) {
            respond(exchange, 200, "{\"ok\":true}");
        } else {
            respond(exchange, 500, "{\"error\":\"配置保存失败\"}");
        }
    }

    private static void handleResetGroupConfig(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        JSONObject body = parseBody(exchange);
        if (body == null) {
            respond(exchange, 400, "{\"error\":\"bad request\"}");
            return;
        }
        String g = body.getString("group");
        String group = g != null && !g.trim().isEmpty() ? g.trim() : "";
        if (group.isEmpty()) {
            String qg = parseQuery(exchange).get("group");
            group = qg != null ? qg.trim() : "";
        }
        if (group.isEmpty()) {
            respond(exchange, 400, "{\"error\":\"group required\"}");
            return;
        }
        boolean ok = BotShared.getPlugin().resetWebUiGroupConfig(group);
        if (ok) respond(exchange, 200, "{\"ok\":true}");
        else respond(exchange, 500, "{\"error\":\"重置群配置失败\"}");
    }

    /** 删掉并重建某个群的 QQ 指令面板。 */
    private static void handleRebuildGroupPanel(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        JSONObject body = parseBody(exchange);
        if (body == null) {
            respond(exchange, 400, "{\"error\":\"bad request\"}");
            return;
        }
        String g = body.getString("group");
        String group = g != null ? g.trim() : "";
        if (group.isEmpty()) {
            respond(exchange, 400, "{\"error\":\"group required\"}");
            return;
        }
        MenuManager.RebuildResult result = QClient.rebuildGroupPanel(group);
        if (result.isOk()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", true);
            m.put("message", result.getMessage());
            respond(exchange, 200, JSON.toJSONString(m));
        } else {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("error", result.getMessage());
            respond(exchange, 409, JSON.toJSONString(m));
        }
    }

    private static void handleStatus(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        HuHoBot plugin = BotShared.getPlugin();
        JSONObject payload = new JSONObject();
        payload.put("platform", plugin.getPlatform());
        payload.put("version", plugin.getPluginVersion());
        payload.put("serverName", plugin.getServerName());
        payload.put("botName", plugin.getBotName());
        payload.put("appId", plugin.getBotAppId());
        payload.put("qqConnected", QClient.getStarter() != null);
        payload.put("online", plugin.getOnlineList());
        payload.put("bridge", JSON.toJSON(agent.bridge.BridgeServer.snapshot()));
        payload.put("bridgeCmdResults", JSON.toJSON(BridgeEvents.snapshot()));
        List<String> groupOpenIds = plugin.getGroupOpenIdList();
        scheduleGroupNameRefresh(plugin);
        List<Map<String, Object>> groups = new ArrayList<>();
        for (String openId : groupOpenIds) {
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("openId", openId);
            String name = GroupDirectory.nameOf(openId);
            g.put("name", name != null ? name : "");
            g.put("suffix", openId.length() > 6 ? openId.substring(openId.length() - 6) : openId);
            groups.add(g);
        }
        payload.put("groups", groups);
        payload.put("agentEnabled", plugin.getAgentEnabled());
        respond(exchange, 200, payload.toJSONString());
    }

    // ---------------------------------------------------------------- 扫码授权

    private static void handleQrStatus(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        QrAuthState qr = BotShared.getPlugin().getQrAuthState();
        JSONObject payload = new JSONObject();
        payload.put("supported", qr.isSupported());
        payload.put("state", qr.getState());
        payload.put("qrUrl", qr.getQrUrl());
        payload.put("qrImage", qr.getQrImageBase64());
        payload.put("message", qr.getMessage());
        payload.put("refreshCount", qr.getRefreshCount());
        payload.put("appId", qr.getAppId());
        payload.put("qqConnected", QClient.getStarter() != null);
        respond(exchange, 200, payload.toJSONString());
    }

    private static void handleQrStart(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        boolean ok = BotShared.getPlugin().startQrAuth();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", ok);
        respond(exchange, 200, JSON.toJSONString(m));
    }

    private static void handleQrCancel(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        boolean ok = BotShared.getPlugin().cancelQrAuth();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", ok);
        respond(exchange, 200, JSON.toJSONString(m));
    }

    /** 附属插件中心列表（仅 Spigot / Paper）。 */
    private static void handleAddonList(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        Map<String, String> query = parseQuery(exchange);
        String search = query.get("search");
        List<AddonCenterClient.AddonEntry> addons = AddonCenterClient.listAddons(search);
        List<String> loaded = new ArrayList<>(BotShared.getPlugin().getServerPluginList());
        List<String> installedFiles = new ArrayList<>(InstalledAddonStore.files());
        List<InstalledAddonStore.Record> records = new ArrayList<>(InstalledAddonStore.all());
        for (InstalledAddonStore.Record record : records) {
            if (!record.getFile().trim().isEmpty() && !installedFiles.contains(record.getFile())) installedFiles.add(record.getFile());
            if (!record.getName().trim().isEmpty() && !loaded.contains(record.getName())) loaded.add(record.getName());
        }

        // 扫描 plugins 目录下的 jar，为手动安装的插件补充合成记录，让前端能显示删除按钮
        File configFile = BotShared.getPlugin().getConfigFile();
        File pluginsDir = configFile != null && configFile.getParentFile() != null
            ? configFile.getParentFile().getParentFile() : null;
        List<String> jarFiles = new ArrayList<>();
        if (pluginsDir != null && pluginsDir.isDirectory()) {
            File[] files = pluginsDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.isFile() && f.getName().toLowerCase().endsWith(".jar")) jarFiles.add(f.getName());
                }
            }
        }
        java.util.Set<String> recordNames = new java.util.HashSet<>();
        for (InstalledAddonStore.Record r : records) recordNames.add(r.getName().toLowerCase());
        java.util.Set<String> loadedLower = new java.util.HashSet<>();
        for (String l : loaded) loadedLower.add(l.toLowerCase());
        for (AddonCenterClient.AddonEntry entry : addons) {
            String name = entry.getName().toLowerCase();
            if (loadedLower.contains(name) && !recordNames.contains(name)) {
                String matchedFile = null;
                List<String> candidates = new ArrayList<>(installedFiles);
                candidates.addAll(jarFiles);
                for (String file : candidates) {
                    if (file.toLowerCase().contains(name)) { matchedFile = file; break; }
                }
                if (matchedFile != null) {
                    records.add(new InstalledAddonStore.Record(entry.getId(), entry.getName(), entry.getVersion(), matchedFile, 0L));
                }
            }
        }
        JSONObject payload = new JSONObject();
        payload.put("center", AddonCenterClient.CENTER_URL);
        payload.put("total", addons.size());
        payload.put("installed", JSON.toJSON(loaded));
        List<Map<String, Object>> installedRecords = new ArrayList<>();
        for (InstalledAddonStore.Record record : records) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", record.getId());
            r.put("name", record.getName());
            r.put("version", record.getVersion());
            r.put("file", record.getFile());
            installedRecords.add(r);
        }
        payload.put("installedRecords", installedRecords);
        List<Map<String, Object>> plugins = new ArrayList<>();
        for (AddonCenterClient.AddonEntry entry : addons) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("id", entry.getId());
            p.put("name", entry.getName());
            p.put("version", entry.getVersion());
            p.put("author", entry.getAuthor());
            p.put("description", entry.getDescription());
            p.put("tags", entry.getTags());
            p.put("serverType", entry.getServerType());
            p.put("fileName", entry.getJarName());
            p.put("fileSize", entry.getJarSize());
            p.put("downloads", entry.getDownloads());
            p.put("readme", entry.getReadme().length() > 4000 ? entry.getReadme().substring(0, 4000) : entry.getReadme());
            plugins.add(p);
        }
        payload.put("plugins", plugins);
        respond(exchange, 200, payload.toJSONString());
    }

    /** 下载插件到服务端插件目录；不热加载，需重启生效。 */
    private static void handleAddonInstall(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        JSONObject body = parseBody(exchange);
        if (body == null) {
            respond(exchange, 400, "{\"error\":\"bad request\"}");
            return;
        }
        String idRaw = body.getString("id");
        String id = idRaw != null ? idRaw.trim() : "";
        if (id.isEmpty()) {
            respond(exchange, 400, "{\"error\":\"缺少插件 ID\"}");
            return;
        }
        HuHoBot plugin = BotShared.getPlugin();
        AddonCenterClient.AddonEntry detail = AddonCenterClient.detail(id);
        AddonCenterClient.DownloadedAddon downloaded = AddonCenterClient.download(id);
        if (downloaded == null) {
            respond(exchange, 502, "{\"error\":\"下载失败，请稍后重试\"}");
            return;
        }
        String target = safeFileName(downloaded.getFileName(), id);
        if (!plugin.installAddon(target, downloaded.getBytes())) {
            respond(exchange, 500, "{\"error\":\"写入插件目录失败\"}");
            return;
        }
        InstalledAddonStore.record(id,
            detail != null && detail.getName() != null ? detail.getName() : "",
            detail != null && detail.getVersion() != null ? detail.getVersion() : "",
            target);
        plugin.log_info("已从附属插件中心下载 " + target + "，重启服务器后生效");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", true);
        m.put("file", target);
        m.put("restart", true);
        respond(exchange, 200, JSON.toJSONString(m));
    }

    /** 删除已下载的附属插件文件；同样需要重启服务器。 */
    private static void handleAddonRemove(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        JSONObject body = parseBody(exchange);
        if (body == null) {
            respond(exchange, 400, "{\"error\":\"bad request\"}");
            return;
        }
        String fRaw = body.getString("file");
        String file = fRaw != null ? fRaw.trim() : "";
        if (file.isEmpty()) {
            respond(exchange, 400, "{\"error\":\"缺少文件名\"}");
            return;
        }
        InstalledAddonStore.Record record = InstalledAddonStore.removeByFile(file);
        if (record == null) {
            respond(exchange, 404, "{\"error\":\"未找到该插件的安装记录\"}");
            return;
        }
        boolean deleted = BotShared.getPlugin().removeAddon(record.getFile());
        if (!deleted) {
            InstalledAddonStore.record(record.getId(), record.getName(), record.getVersion(), record.getFile());
            respond(exchange, 500, "{\"error\":\"删除文件失败\"}");
            return;
        }
        BotShared.getPlugin().log_info("已删除附属插件 " + record.getFile() + "，重启服务器后生效");
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", true);
        m.put("file", record.getFile());
        m.put("restart", true);
        respond(exchange, 200, JSON.toJSONString(m));
    }

    /** 只保留文件名，避免远端返回的路径影响写入位置。 */
    private static String safeFileName(String rawName, String id) {
        String base = rawName;
        int slash = base.lastIndexOf('/');
        if (slash >= 0) base = base.substring(slash + 1);
        int back = base.lastIndexOf('\\');
        if (back >= 0) base = base.substring(back + 1);
        base = base.trim();
        String cleaned = SAFE_NAME_RE.matcher(base).replaceAll("_");
        if (cleaned.trim().isEmpty() || cleaned.contains("..")) return "addon-" + id + ".jar";
        String lower = cleaned.toLowerCase();
        if (lower.endsWith(".jar") || lower.endsWith(".zip")) return cleaned;
        return cleaned + ".jar";
    }

    private static Map<String, String> parseQuery(HttpExchange exchange) {
        String raw = exchange.getRequestURI().getRawQuery();
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String part : raw.split("&")) {
            if (part.trim().isEmpty()) continue;
            String key = part.contains("=") ? part.substring(0, part.indexOf('=')) : part;
            String value = part.contains("=") ? part.substring(part.indexOf('=') + 1) : "";
            try {
                out.put(URLDecoder.decode(key, "UTF-8"), URLDecoder.decode(value, "UTF-8"));
            } catch (Exception ignored) { }
        }
        return out;
    }

    private static void handlePassword(HttpExchange exchange) {
        if (!authorize(exchange)) return;
        JSONObject body = parseBody(exchange);
        if (body == null) {
            respond(exchange, 400, "{\"error\":\"bad request\"}");
            return;
        }
        String newPassword = body.getString("newPassword");
        if (WebUiPassword.changePassword(newPassword != null ? newPassword : "")) {
            invalidateAllTokens();
            respond(exchange, 200, "{\"ok\":true}");
        } else {
            respond(exchange, 400, "{\"error\":\"密码需至少 6 位\"}");
        }
    }

    // ---------------------------------------------------------------- 工具方法

    private static JSONObject parseBody(HttpExchange exchange) {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try {
            InputStream input = exchange.getRequestBody();
            byte[] buffer = new byte[8192];
            while (true) {
                int n = input.read(buffer);
                if (n < 0) break;
                if (output.size() + n > 1048576) throw new agent.remote.RemoteDenied(413, "提交内容超过安全上限");
                output.write(buffer, 0, n);
            }
            input.close();
        } catch (agent.remote.RemoteDenied denied) {
            throw denied;
        } catch (Exception ignored) { }
        byte[] bytes = output.toByteArray();
        if (bytes.length == 0) return null;
        try {
            JSONObject obj = JSON.parseObject(new String(bytes, StandardCharsets.UTF_8));
            return obj != null ? obj : new JSONObject();
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static boolean authorize(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        String h = header != null ? header : "";
        String token = h.startsWith("Bearer ") ? h.substring("Bearer ".length()).trim() : h.trim();
        if (!token.isEmpty()) {
            Long expiry = TOKENS.get(token);
            if (expiry != null && expiry > System.currentTimeMillis()) return true;
        }
        respond(exchange, 401, "{\"error\":\"未授权\"}");
        return false;
    }

    private static String generateToken() {
        StringBuilder sb = new StringBuilder(64);
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        java.security.SecureRandom random = new java.security.SecureRandom();
        for (int i = 0; i < 64; i++) sb.append(alphabet.charAt(random.nextInt(alphabet.length())));
        return sb.toString();
    }

    private static void respond(HttpExchange exchange, int code, String body) {
        try {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(code, bytes.length);
            OutputStream os = exchange.getResponseBody();
            os.write(bytes);
            os.close();
        } catch (Exception ignored) { }
    }
}
