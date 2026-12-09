package agent.spigot.manager;

import agent.spigot.HuHoBotSpigot;
import agent.web.QrAuthState;
import com.alibaba.fastjson2.JSON;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * QQ Bot 扫码登录管理器（会话制）。
 *
 * 一次 start 创建一个后台授权会话：轮询扫码结果、过期自动刷新、
 * 成功后写入 config.yml 并启动 QQ 客户端。控制台启动流程与 WebUI
 * 扫码入口共用同一个会话——两边看到的是同一张二维码、同一个任务，
 * 任一端扫码成功或取消，另一端状态同步。
 */
public final class QrLoginManager {
    private static final String CREATE_URL = "https://q.qq.com/lite/create_bind_task";
    private static final String POLL_URL = "https://q.qq.com/lite/poll_bind_result";
    private static final String CONNECT_URL = "https://q.qq.com/qqbot/openclaw/connect.html";
    private static final long POLL_INTERVAL_MS = 2000L;
    private static final long HTTP_TIMEOUT_MS = 10000L;
    /** 二维码自动刷新上限；超出后停在 failed，等 WebUI「重试」或重启。 */
    private static final int MAX_REFRESH_COUNT = 6;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /** 原 KT data class QrCredentials。 */
    public static final class QrCredentials {
        private final String appId;
        private final String appSecret;
        private final String userOpenid;

        public QrCredentials(String appId, String appSecret, String userOpenid) {
            this.appId = appId;
            this.appSecret = appSecret;
            this.userOpenid = userOpenid;
        }

        public String getAppId() { return appId; }
        public String getAppSecret() { return appSecret; }
        public String getUserOpenid() { return userOpenid; }
    }

    public enum State { IDLE, WAITING, EXPIRED, SUCCESS, FAILED, CANCELLED }

    private static final class AuthSession {
        final HuHoBotSpigot plugin;
        volatile State state = State.WAITING;
        volatile String qrUrl = "";
        volatile String qrImageBase64 = "";
        volatile String message = "正在创建授权任务...";
        volatile int refreshCount;
        volatile String appId = "";
        volatile boolean cancelled;
        volatile Thread worker;
        volatile HttpURLConnection connection;

        AuthSession(HuHoBotSpigot plugin) { this.plugin = plugin; }
    }

    private static volatile AuthSession session;

    private QrLoginManager() { }

    /** 当前（或最近一次）授权任务的状态快照，供 WebUI 透传给前端。 */
    public static QrAuthState state() {
        AuthSession active = session;
        if (active == null) {
            return new QrAuthState(true, State.IDLE.name().toLowerCase(),
                "", "", "尚未开始扫码授权", 0, "");
        }
        return new QrAuthState(true, active.state.name().toLowerCase(),
            active.qrUrl, active.qrImageBase64, active.message, active.refreshCount, active.appId);
    }

    /**
     * 开启一次扫码授权任务；已有进行中的任务时直接复用（控制台与 WebUI 共用）。
     * 在后台守护线程运行，不阻塞调用方（因此也不再阻塞 Bukkit 主线程）。
     */
    public static synchronized boolean start(HuHoBotSpigot plugin) {
        AuthSession current = session;
        boolean running = current != null && !current.cancelled
            && (current.state == State.WAITING || current.state == State.EXPIRED);
        if (running) return true;

        AuthSession created = new AuthSession(plugin);
        session = created;
        Thread worker = new Thread(() -> runSession(created), "Agent-QrAuth");
        worker.setDaemon(true);
        created.worker = worker;
        worker.start();
        return true;
    }

    /** 取消进行中的授权任务；没有进行中的任务时返回 false。 */
    public static synchronized boolean cancel() {
        AuthSession active = session;
        if (active == null) return false;
        if (active.state != State.WAITING && active.state != State.EXPIRED) return false;
        synchronized (active) {
            active.cancelled = true;
            active.state = State.CANCELLED;
            active.message = "已取消扫码授权";
        }
        disconnectAsync(active);
        try { active.plugin.log_info("已取消扫码授权"); } catch (Throwable ignored) { }
        return true;
    }

    /** 只发出取消信号；HTTP disconnect 可能等待底层读锁，不在游戏线程执行。 */
    public static boolean stop() {
        AuthSession active = session;
        if (active == null) return false;
        cancel();
        active.cancelled = true;
        disconnectAsync(active);
        return true;
    }

    private static void disconnectAsync(AuthSession active) {
        Thread worker = active.worker;
        if (worker != null) worker.interrupt();
        HttpURLConnection connection = active.connection;
        if (connection == null) return;
        active.connection = null;
        Thread thread = new Thread(() -> {
            try { connection.disconnect(); } catch (Throwable ignored) { }
        }, "HuHoBot-QrDisconnect");
        thread.setDaemon(true);
        thread.start();
    }

    /** 将扫码获得的凭据写入 config.yml。 */
    public static void writeCredentials(HuHoBotSpigot plugin, QrCredentials credentials) {
        com.alibaba.fastjson.JSONObject changes = new com.alibaba.fastjson.JSONObject();
        changes.put("bot.app-id", credentials.appId);
        changes.put("bot.secret", credentials.appSecret);
        if (plugin.applyWebUiConfigChanges(changes)) {
            plugin.log_info("已将 AppID 和 Secret 安全写入 config.yml");
        } else {
            plugin.log_warning("扫码凭据写入配置失败；原配置保持不变");
        }
    }

    // ── 会话主体 ──────────────────────────────────────────

    private static void runSession(AuthSession active) {
        HuHoBotSpigot plugin = active.plugin;
        if (active.cancelled) return;
        plugin.log_info("========== QQ Bot 扫码登录 ==========");
        plugin.log_info("请使用手机 QQ 扫描以下二维码完成机器人绑定");
        plugin.log_info("也可在 WebUI「QQ 机器人」页面扫码，无需调整终端窗口");
        plugin.log_info("");

        try {
            while (!active.cancelled) {
                // 1. 生成 key 并创建绑定任务
                String key = generateBindKey();
                String taskId = createBindTask(key, active);
                if (active.cancelled) return;

                // 2. 生成二维码：同时给控制台打印和 WebUI 展示
                String qrUrl = buildConnectUrl(taskId);
                active.qrUrl = qrUrl;
                active.qrImageBase64 = renderPngBase64(qrUrl);
                active.state = State.WAITING;
                active.message = "等待扫码授权（二维码过期会自动刷新）";
                printQrToConsole(qrUrl);
                plugin.log_info("扫码链接: " + qrUrl);
                plugin.log_info("（扫码后自动继续，过期会自动刷新）");
                plugin.log_info("");

                // 3. 轮询扫码结果
                QrCredentials credentials = pollUntilResult(active, taskId, key);
                if (credentials != null) {
                    synchronized (active) {
                        if (active.cancelled) return;
                        writeCredentials(plugin, credentials);
                    }
                    active.appId = credentials.appId;
                    active.state = State.SUCCESS;
                    active.message = "授权成功，正在连接机器人...";
                    plugin.log_info("");
                    plugin.log_info("========== 扫码成功 ==========");
                    plugin.log_info("机器人凭据已保存（内容不显示）");
                    // 凭据已写入，走正常启动路径（异步拉起客户端）
                    plugin.launchQqClient();
                    return;
                }
                if (active.cancelled) break;

                // 过期：自动刷新二维码
                active.refreshCount = active.refreshCount + 1;
                if (active.refreshCount > MAX_REFRESH_COUNT) {
                    active.state = State.FAILED;
                    active.message = "二维码多次过期，请点击「重新获取二维码」重试";
                    plugin.log_warning(active.message);
                    return;
                }
                active.state = State.EXPIRED;
                active.message = "二维码已过期，正在刷新...";
                plugin.log_warning("二维码已过期，正在刷新...");
                plugin.log_info("");
            }
            active.state = State.CANCELLED;
            active.message = "已取消扫码授权";
        } catch (Exception error) {
            if (active.cancelled || Thread.currentThread().isInterrupted()) {
                active.state = State.CANCELLED;
                active.message = "已取消扫码授权";
                return;
            }
            active.state = State.FAILED;
            active.message = "扫码授权失败: " + error.getMessage();
            try { plugin.log_error(active.message); } catch (Throwable ignored) { }
        }
    }

    // ── 内部实现 ──────────────────────────────────────────

    private static void printQrToConsole(String url) {
        try {
            Map<EncodeHintType, Object> hints = new LinkedHashMap<>();
            hints.put(EncodeHintType.MARGIN, 4);
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            com.google.zxing.common.BitMatrix matrix = new MultiFormatWriter()
                .encode(url, BarcodeFormat.QR_CODE, 0, 0, hints);
            for (int y = 0; y < matrix.getHeight(); y++) {
                StringBuilder line = new StringBuilder();
                for (int x = 0; x < matrix.getWidth(); x++) {
                    line.append(matrix.get(x, y) ? "██" : "  ");
                }
                System.out.println(line);
            }
        } catch (Exception e) {
            System.out.println("无法渲染二维码，请扫描以下链接:");
            System.out.println(url);
        }
    }

    /** 渲染二维码 PNG 的 Base64，供 WebUI <img> 直接展示；失败返回空串。 */
    private static String renderPngBase64(String url) {
        try {
            Map<EncodeHintType, Object> hints = new LinkedHashMap<>();
            hints.put(EncodeHintType.MARGIN, 2);
            hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
            com.google.zxing.common.BitMatrix matrix = new MultiFormatWriter()
                .encode(url, BarcodeFormat.QR_CODE, 320, 320, hints);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            MatrixToImageWriter.writeToStream(matrix, "PNG", out);
            return Base64.getEncoder().encodeToString(out.toByteArray());
        } catch (Exception ignored) {
            return "";
        }
    }

    private static String generateBindKey() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static String createBindTask(String key, AuthSession active) {
        Map<String, String> bodyMap = new LinkedHashMap<>();
        bodyMap.put("key", key);
        String response = httpPost(CREATE_URL, JSON.toJSONString(bodyMap), active);
        com.alibaba.fastjson2.JSONObject json = JSON.parseObject(response);
        int retcode = json.getIntValue("retcode");
        if (retcode != 0) {
            throw new RuntimeException("create_bind_task failed: " + json.getString("msg"));
        }
        com.alibaba.fastjson2.JSONObject data = json.getJSONObject("data");
        String taskId = data != null ? data.getString("task_id") : null;
        if (taskId == null || taskId.trim().isEmpty()) {
            throw new RuntimeException("create_bind_task: missing task_id");
        }
        return taskId;
    }

    private static String buildConnectUrl(String taskId) {
        String encodedTaskId;
        String encodedSource;
        try {
            encodedTaskId = URLEncoder.encode(taskId, "UTF-8").replace("+", "%20");
            encodedSource = URLEncoder.encode("openclaw", "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return CONNECT_URL + "?task_id=" + encodedTaskId + "&source=" + encodedSource + "&_wv=2";
    }

    /**
     * 轮询单次授权任务。
     *
     * @return 扫码成功返回凭据；二维码过期或会话被取消返回 null（用 cancelled 区分）
     */
    private static QrCredentials pollUntilResult(AuthSession active, String taskId, String key) {
        while (!active.cancelled) {
            try {
                Thread.sleep(POLL_INTERVAL_MS);
            } catch (InterruptedException ignored) {
                return null;
            }
            if (active.cancelled) return null;
            try {
                Map<String, String> bodyMap = new LinkedHashMap<>();
                bodyMap.put("task_id", taskId);
                String response = httpPost(POLL_URL, JSON.toJSONString(bodyMap), active);
                com.alibaba.fastjson2.JSONObject json = JSON.parseObject(response);
                int retcode = json.getIntValue("retcode");
                if (retcode != 0) {
                    active.plugin.log_warning("轮询失败: " + json.getString("msg") + "，继续重试...");
                    continue;
                }
                com.alibaba.fastjson2.JSONObject data = json.getJSONObject("data");
                if (data == null) continue;
                int status = data.getIntValue("status");
                if (status == 2) {
                    // COMPLETED
                    String appId = data.get("bot_appid") != null ? data.get("bot_appid").toString() : "";
                    String encryptedSecret = data.getString("bot_encrypt_secret") != null
                        ? data.getString("bot_encrypt_secret") : "";
                    String userOpenid = data.getString("user_openid");
                    String appSecret = decryptSecret(encryptedSecret, key);
                    return new QrCredentials(appId, appSecret, userOpenid);
                }
                // 3 = EXPIRED → null；0=NONE, 1=PENDING → 继续轮询
                if (status == 3) return null;
            } catch (Exception e) {
                if (active.cancelled || Thread.currentThread().isInterrupted()) return null;
                try { active.plugin.log_warning("轮询异常: " + e.getMessage() + "，继续重试..."); }
                catch (Throwable ignored) { }
            }
        }
        return null;
    }

    /**
     * AES-256-GCM 解密 AppSecret。
     * 密文布局：IV(12) || ciphertext || AuthTag(16)
     */
    private static String decryptSecret(String encryptedBase64, String keyBase64) {
        byte[] key = Base64.getDecoder().decode(keyBase64);
        byte[] blob = Base64.getDecoder().decode(encryptedBase64);

        if (key.length != 32) {
            throw new IllegalArgumentException("key must be 32 bytes (AES-256), got " + key.length);
        }
        if (blob.length <= 12 + 16) {
            throw new IllegalArgumentException("ciphertext too short: " + blob.length);
        }

        byte[] iv = java.util.Arrays.copyOfRange(blob, 0, 12);
        byte[] tag = java.util.Arrays.copyOfRange(blob, blob.length - 16, blob.length);
        byte[] cipherText = java.util.Arrays.copyOfRange(blob, 12, blob.length - 16);

        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, iv));
            byte[] combined = new byte[cipherText.length + tag.length];
            System.arraycopy(cipherText, 0, combined, 0, cipherText.length);
            System.arraycopy(tag, 0, combined, cipherText.length, tag.length);
            byte[] plain = cipher.doFinal(combined);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException("解密 AppSecret 失败", e);
        }
    }

    private static String httpPost(String url, String body, AuthSession active) {
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            if (active != null) active.connection = conn;
            if (active != null && active.cancelled) {
                conn.disconnect();
                throw new InterruptedException("QR session cancelled");
            }
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Accept", "application/json");
            conn.setConnectTimeout((int) HTTP_TIMEOUT_MS);
            conn.setReadTimeout((int) HTTP_TIMEOUT_MS);
            conn.setDoOutput(true);

            try (java.io.OutputStream os = conn.getOutputStream()) {
                os.write(body.getBytes(StandardCharsets.UTF_8));
            }

            try {
                int statusCode = conn.getResponseCode();
                String responseBody;
                if (statusCode >= 200 && statusCode <= 299) {
                    byte[] bytes;
                    try (java.io.InputStream in = conn.getInputStream()) {
                        bytes = readAll(in);
                    }
                    responseBody = new String(bytes, StandardCharsets.UTF_8);
                } else {
                    String error = null;
                    java.io.InputStream errorStream = conn.getErrorStream();
                    if (errorStream != null) {
                        try (java.io.InputStream in = errorStream) {
                            error = new String(readAll(in), StandardCharsets.UTF_8);
                        }
                    }
                    throw new RuntimeException("HTTP " + statusCode + ": " + error);
                }

                if (active != null && active.cancelled) {
                    throw new InterruptedException("QR session cancelled");
                }
                return responseBody;
            } finally {
                if (active != null && active.connection == conn) active.connection = null;
                conn.disconnect();
            }
        } catch (java.io.IOException | InterruptedException e) {
            throw new RuntimeException(e instanceof InterruptedException
                ? (InterruptedException) e : new RuntimeException(e));
        }
    }

    private static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int n;
        while ((n = in.read(buffer)) >= 0) out.write(buffer, 0, n);
        return out.toByteArray();
    }
}
