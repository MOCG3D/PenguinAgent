package agent.remote;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/** Outbound HTTPS only: no public game port, remote shell, inbound listener or WebPanel upload. */
public final class RemoteManagement {
    private static final Pattern TASK_ID = Pattern.compile("[A-Za-z0-9_-]{16,80}");
    private static final Map<String, Worker> WORKERS = new ConcurrentHashMap<>();
    private static volatile ScheduledExecutorService scheduler = null;

    private RemoteManagement() { }

    public static synchronized void start(agent.HuHoBot plugin) {
        if (scheduler != null) return;
        scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "HuHoBot-RemotePolicy");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleWithFixedDelay(() -> {
            try {
                reconcile(plugin);
            } catch (Throwable ignored) { }
        }, 0, 2, TimeUnit.SECONDS);
    }

    private static void reconcile(agent.HuHoBot plugin) {
        Map<String, RemoteService> allowed = new LinkedHashMap<>();
        for (RemoteService s : RemotePolicy.load(plugin.getConfigFile())) allowed.put(s.getId(), s);
        for (Map.Entry<String, Worker> e : new ArrayList<>(WORKERS.entrySet())) {
            RemoteService next = allowed.get(e.getKey());
            Worker worker = e.getValue();
            if (next == null || !next.getBaseUrl().equals(worker.service.getBaseUrl())
                    || !next.getKey().equals(worker.service.getKey())) {
                WORKERS.remove(e.getKey());
                worker.close(false);
            }
        }
        for (Map.Entry<String, RemoteService> e : allowed.entrySet()) {
            WORKERS.computeIfAbsent(e.getKey(), id -> {
                Worker w = new Worker(plugin, e.getValue());
                w.start();
                return w;
            });
        }
    }

    public static synchronized void stop() {
        ScheduledExecutorService sched = scheduler;
        if (sched != null) sched.shutdownNow();
        scheduler = null;
        List<Thread> closers = new ArrayList<>();
        for (Worker w : WORKERS.values()) {
            Thread t = w.close(true);
            if (t != null) closers.add(t);
        }
        WORKERS.clear();
        for (Thread t : closers) {
            try {
                t.join(1200);
            } catch (InterruptedException ignored) { }
        }
    }

    public static CompletableFuture<String> temporaryLink() {
        return temporaryLink("primary");
    }

    public static CompletableFuture<String> temporaryLink(String serviceId) {
        Worker worker = WORKERS.get(serviceId);
        if (worker == null) {
            CompletableFuture<String> f = new CompletableFuture<>();
            f.completeExceptionally(new IllegalStateException("该管理服务尚未在本地启用"));
            return f;
        }
        return worker.mint();
    }

    public static void sendTemporaryLink(agent.HuHoBot plugin, String serviceId, java.util.function.Consumer<String> send) {
        plugin.submitAsync(() -> {
            String message;
            try {
                message = temporaryLink(serviceId).get(45, TimeUnit.SECONDS);
            } catch (Throwable t) {
                message = "未能生成临时链接；请检查本地服务配置、连接和临时访问凭据。";
            }
            final String msg = message;
            plugin.submit(() -> send.accept(msg));
        });
    }

    public static List<Map<String, Object>> status() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Worker w : WORKERS.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", w.service.getId());
            m.put("connected", System.currentTimeMillis() - w.lastSeen < 45000);
            m.put("lastSeen", w.lastSeen);
            m.put("lastError", w.lastError);
            out.add(m);
        }
        return out;
    }

    private static final class Worker {
        final agent.HuHoBot plugin;
        final RemoteService service;
        volatile boolean stopped = false;
        volatile HttpURLConnection connection = null;
        volatile long lastSeen = 0L;
        volatile String lastError = "";
        private final RemoteBackups store;
        private String credentialFingerprint = "";
        private JSONObject credentials = new JSONObject();
        private final AtomicReference<CompletableFuture<String>> temporary = new AtomicReference<>(null);
        private final Thread thread;

        Worker(agent.HuHoBot plugin, RemoteService service) {
            this.plugin = plugin;
            this.service = service;
            this.store = new RemoteBackups(RemoteOperations.directory(plugin, service));
            this.thread = new Thread(this::run, "HuHoBot-Remote-" + service.getId());
            this.thread.setDaemon(true);
        }

        CompletableFuture<String> mint() {
            RemoteService active = current();
            if (active == null || active.getUsername().trim().isEmpty() || active.getPassword().length() < 12) {
                CompletableFuture<String> f = new CompletableFuture<>();
                f.completeExceptionally(new IllegalStateException("请先在本地配置临时访问用户名和至少 12 位密码"));
                return f;
            }
            CompletableFuture<String> future = new CompletableFuture<>();
            if (!temporary.compareAndSet(null, future)) {
                CompletableFuture<String> existing = temporary.get();
                if (existing != null) return existing;
                future.completeExceptionally(new IllegalStateException("请重试"));
                return future;
            }
            return future;
        }

        void start() {
            thread.start();
        }

        Thread close(boolean notify) {
            stopped = true;
            HttpURLConnection conn = connection;
            if (conn != null) conn.disconnect();
            thread.interrupt();
            if (!notify) return null;
            Thread closer = new Thread(() -> {
                try {
                    JSONObject body = new JSONObject();
                    body.put("goodbye", true);
                    body.put("platform", plugin.getPlatform());
                    body.put("version", plugin.getPluginVersion());
                    body.put("credentials", credentials);
                    body.put("capabilities", new ArrayList<String>());
                    body.put("wait_ms", 0);
                    request(service, body);
                } catch (Throwable ignored) { }
            }, "HuHoBot-RemoteClose-" + service.getId());
            closer.setDaemon(true);
            closer.start();
            return closer;
        }

        RemoteService current() {
            for (RemoteService s : RemotePolicy.load(plugin.getConfigFile())) {
                if (s.getId().equals(service.getId()) && s.getKey().equals(service.getKey())
                        && s.getBaseUrl().equals(service.getBaseUrl())) {
                    return s;
                }
            }
            return null;
        }

        void run() {
            int failures = 0;
            while (!stopped) {
                RemoteService active = current();
                if (active == null) break;
                try {
                    poll(active);
                    failures = 0;
                    lastError = "";
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    if (stopped) break;
                    failures = Math.min(failures + 1, 6);
                    lastError = "连接未确认，等待重试";
                    try {
                        Thread.sleep(Math.min(1000L << failures, 60000L));
                    } catch (InterruptedException ie) {
                        break;
                    }
                }
            }
        }

        void poll(RemoteService active) throws Exception {
            String fingerprint = RemoteCrypto.sha256(active.getUsername() + "\u0000" + active.getPassword());
            if (!fingerprint.equals(credentialFingerprint)) {
                credentials = store.crypto.credentials(active);
                credentialFingerprint = fingerprint;
            }
            JSONObject status = (active.allows("status.sync") || active.allows("performance.sync"))
                ? RemoteOperations.status(plugin) : new JSONObject();
            if (active.allows("status.sync")) status.put("online", plugin.getOnlineList().size());
            if (active.allows("players.sync")) status.put("players", plugin.getOnlineList().subList(0, Math.min(200, plugin.getOnlineList().size())));
            if (active.allows("chat.sync")) {
                try {
                    JSONObject q = new JSONObject();
                    q.put("limit", 30);
                    JSONObject result = plugin.remoteManagementOperation("chat.read", q);
                    if (result != null && result.get("entries") != null) status.put("chat", result.get("entries"));
                } catch (Throwable ignored) { }
            }
            RemoteDataStore dataStore = new RemoteDataStore(RemoteOperations.directory(plugin, active));
            JSONObject body = new JSONObject();
            body.put("protocol", 2);
            body.put("platform", plugin.getPlatform());
            body.put("version", plugin.getPluginVersion());
            List<String> caps = new ArrayList<>(active.getPermissions());
            caps.sort(String::compareTo);
            body.put("capabilities", caps);
            body.put("snapshot", RemoteSync.select(status, active.getPermissions()));
            if (active.allows("storage.sync")) body.put("storage", dataStore.report());
            if (active.allows("feedback.sync") && dataStore.isLocal()) body.put("publicFeedback", dataStore.publicFeedback());
            body.put("credentials", credentials);
            body.put("completed", store.pending());
            body.put("wait_ms", 15000);
            body.put("temporary_requested", temporary.get() != null);
            JSONObject response = request(active, body);
            lastSeen = System.currentTimeMillis();
            String temporaryUrl = response.getString("temporary_url");
            if (temporaryUrl != null && temporaryUrl.startsWith(active.getBaseUrl() + "/remote/")) {
                CompletableFuture<String> f = temporary.getAndSet(null);
                if (f != null) f.complete(temporaryUrl);
            }
            JSONArray acknowledged = response.getJSONArray("acknowledged");
            if (acknowledged != null) {
                for (Object o : acknowledged) store.acknowledge(String.valueOf(o));
            }
            JSONArray tasks = response.getJSONArray("tasks");
            if (tasks == null) return;
            for (Object rawTask : tasks) {
                if (stopped) return;
                if (!(rawTask instanceof JSONObject)) continue;
                JSONObject task = (JSONObject) rawTask;
                String id = task.getString("id") == null ? "" : task.getString("id");
                String delivery = task.getString("delivery") == null ? "" : task.getString("delivery");
                if (!TASK_ID.matcher(id).matches() || !delivery.matches("[a-f0-9]{32}")) continue;
                if (store.receipt(id) != null) continue;
                JSONObject result = new JSONObject();
                result.put("id", id);
                result.put("delivery", delivery);
                result.put("ok", false);
                result.put("error", "执行结果尚未确认；为避免重复执行，重启后不会自动重放此操作");
                store.record(id, result); // write-ahead receipt: a crash must never replay a command
                try {
                    RemoteService live = current();
                    if (live == null) return;
                    JSONObject envelope = task.getJSONObject("envelope");
                    if (envelope == null) throw new IllegalArgumentException();
                    JSONObject request = store.crypto.decrypt(id, envelope);
                    if (!request.getString("operation").equals(task.getString("operation"))) {
                        throw new IllegalArgumentException("操作不匹配");
                    }
                    if (request.getLongValue("expires_at") < System.currentTimeMillis()) {
                        throw new IllegalArgumentException("操作已过期");
                    }
                    JSONObject arguments = request.getJSONObject("arguments");
                    JSONObject output = RemoteOperations.execute(plugin, live, request.getString("operation"),
                        arguments == null ? new JSONObject() : arguments);
                    Object backup = output.remove("backup");
                    if (backup != null) result.put("backup", backup);
                    result.put("ok", true);
                    result.remove("error");
                    result.put("data", output);
                } catch (Exception error) {
                    result.put("error", error instanceof RemoteDenied
                        ? error.getMessage() : "服务器未确认操作，请核对连接与实际状态");
                }
                store.record(id, result);
                if (result.getBooleanValue("ok") && result.containsKey("backup")) {
                    new File(store.directory, "save-recovery.json").delete();
                }
            }
        }

        JSONObject request(RemoteService active, JSONObject body) throws Exception {
            String path = "/api/remote/poll";
            URL url = new URL(active.getBaseUrl() + path);
            Proxy proxy = Proxy.NO_PROXY;
            if (plugin.getProxyEnabled()) {
                Proxy.Type type = plugin.getProxyType().equalsIgnoreCase("socks") ? Proxy.Type.SOCKS : Proxy.Type.HTTP;
                proxy = new Proxy(type, new InetSocketAddress(plugin.getProxyHost(), plugin.getProxyPort()));
            }
            HttpURLConnection conn = (HttpURLConnection) url.openConnection(proxy);
            connection = conn;
            try {
                boolean goodbye = body.getBooleanValue("goodbye");
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(goodbye ? 1000 : 8000);
                conn.setReadTimeout(goodbye ? 1000 : 25000);
                conn.setInstanceFollowRedirects(false);
                conn.setUseCaches(false);
                conn.setDoOutput(true);
                byte[] bytes = body.toJSONString().getBytes(StandardCharsets.UTF_8);
                if (bytes.length > 1048576) throw new IllegalArgumentException("请求体超限");
                String time = String.valueOf(System.currentTimeMillis());
                String nonce = RemoteCrypto.nonce();
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setRequestProperty("Authorization", "HH-HMAC " + active.getKey());
                conn.setRequestProperty("X-HH-Time", time);
                conn.setRequestProperty("X-HH-Nonce", nonce);
                conn.setRequestProperty("X-HH-Signature",
                    RemoteCrypto.signature(active.getKey(), "POST", path, time, nonce, body.toJSONString()));
                conn.setFixedLengthStreamingMode(bytes.length);
                java.io.OutputStream out = conn.getOutputStream();
                out.write(bytes);
                out.close();
                if (conn.getResponseCode() != 200) throw new IllegalStateException("连接未确认");
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                java.io.InputStream input = conn.getInputStream();
                byte[] buffer = new byte[8192];
                while (true) {
                    int n = input.read(buffer);
                    if (n < 0) break;
                    if (output.size() + n > 1048576) throw new IllegalArgumentException("响应超限");
                    output.write(buffer, 0, n);
                }
                input.close();
                return JSON.parseObject(new String(output.toByteArray(), StandardCharsets.UTF_8));
            } finally {
                conn.disconnect();
                connection = null;
            }
        }
    }
}
