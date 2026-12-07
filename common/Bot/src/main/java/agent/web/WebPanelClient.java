package agent.web;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.regex.Pattern;

/** 中心化 WebPanel（Cloudflare Workers）的通用客户端（Java 手写版）。 */
public final class WebPanelClient {
    public static final String DEFAULT_BASE_URL = "https://webpanel.huhobot.dpdns.org/";

    private static final int TIMEOUT_MS = 20_000;
    private static final int MAX_RESPONSE_BYTES = 4 * 1024 * 1024;
    private static final Pattern TOKEN_RE = Pattern.compile("^[a-z0-9]{10}$");

    private WebPanelClient() { }

    public static final class UploadResult {
        public final String token;
        public final String url;
        public final String command;

        public UploadResult(String token, String url, String command) {
            this.token = token;
            this.url = url;
            this.command = command;
        }

        public String getToken() { return token; }
        public String getUrl() { return url; }
        public String getCommand() { return command; }
    }

    public static String baseUrl(File configFile) {
        String raw = readBaseUrl(configFile);
        String value = raw != null && !raw.trim().isEmpty() ? raw.trim() : DEFAULT_BASE_URL;
        return value.endsWith("/") ? value : value + "/";
    }

    private static String readBaseUrl(File configFile) {
        if (configFile == null || !configFile.isFile()) return null;
        String text;
        try {
            text = new String(Files.readAllBytes(configFile.toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
        boolean inSection = false;
        for (String line : text.split("\n", -1)) {
            String l = line.replace("\r", "");
            if (!l.startsWith(" ") && !l.startsWith("\t")) {
                String key = l.contains(":") ? l.substring(0, l.indexOf(':')).trim() : l.trim();
                inSection = key.equals("webpanel");
                continue;
            }
            if (inSection) {
                String trimmed = l.trim();
                if (trimmed.startsWith("base-url:")) {
                    String v = trimmed.substring("base-url:".length()).trim();
                    if (v.length() >= 2 && ((v.startsWith("'") && v.endsWith("'")) || (v.startsWith("\"") && v.endsWith("\"")))) {
                        v = v.substring(1, v.length() - 1);
                    }
                    return v;
                }
            }
        }
        return null;
    }

    public static UploadResult upload(File configFile, String content, String filename) {
        return upload(baseUrl(configFile), content, filename);
    }

    public static UploadResult upload(String base, String content, String filename) {
        JSONObject payload = new JSONObject();
        payload.put("content", content);
        payload.put("filename", filename == null || filename.trim().isEmpty() ? "config.yml" : filename);
        String body = request("POST", base + "api/upload", payload.toJSONString());
        JSONObject obj;
        try {
            obj = JSON.parseObject(body);
        } catch (Exception e) {
            throw new IllegalStateException("WebPanel 返回了无法识别的响应");
        }
        if (obj == null) throw new IllegalStateException("WebPanel 返回了无法识别的响应");
        String token = obj.getString("token");
        token = token != null ? token.trim() : "";
        if (!TOKEN_RE.matcher(token).matches()) throw new IllegalStateException("WebPanel 返回的面板 ID 无效");
        String url = obj.getString("url");
        if (url == null || url.trim().isEmpty()) url = base + token;
        return new UploadResult(token, url, "hb config " + token);
    }

    public static String fetchConfig(File configFile, String token) {
        return fetchConfig(baseUrl(configFile), token);
    }

    public static String fetchConfig(String base, String token) {
        if (!TOKEN_RE.matcher(token).matches()) throw new IllegalStateException("面板 ID 应为 10 位小写字母或数字");
        return request("GET", base + "api/config/" + token, null);
    }

    /** 原子替换配置文件；调用方负责先校验 YAML 是否合法。 */
    public static boolean writeConfig(File configFile, String text) {
        if (text == null || text.length() > MAX_RESPONSE_BYTES) return false;
        File temp = new File(configFile.getParentFile(), configFile.getName() + ".webpanel.tmp");
        try {
            Files.write(temp.toPath(), text.getBytes(StandardCharsets.UTF_8));
            Files.move(temp.toPath(), configFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (Exception e) {
            try { temp.delete(); } catch (Exception ignored) { }
            return false;
        }
    }

    private static String request(String method, String url, String jsonBody) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (Exception error) {
            throw new IllegalStateException("WebPanel Base URL 无效：" + error.getMessage());
        }
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase() : "";
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalStateException("WebPanel Base URL 必须使用 http 或 https");
        }
        HttpURLConnection connection;
        try {
            connection = (HttpURLConnection) uri.toURL().openConnection();
        } catch (IOException error) {
            throw new IllegalStateException("连接 WebPanel 失败：" + error.getMessage());
        }
        try {
            connection.setRequestMethod(method);
            connection.setConnectTimeout(TIMEOUT_MS);
            connection.setReadTimeout(TIMEOUT_MS);
            connection.setUseCaches(false);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("User-Agent", "HuHoBot-Penguin-WebPanel/1.0");
            if (jsonBody != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
                connection.setFixedLengthStreamingMode(bytes.length);
                connection.getOutputStream().write(bytes);
                connection.getOutputStream().close();
            }
            int code = connection.getResponseCode();
            InputStream stream = code >= 200 && code <= 299 ? connection.getInputStream() : connection.getErrorStream();
            String text = stream != null ? readLimited(stream) : "";
            if (code < 200 || code > 299) {
                String reason = null;
                try {
                    JSONObject err = JSON.parseObject(text);
                    if (err != null) reason = err.getString("error");
                } catch (Exception ignored) { }
                if (reason != null && !reason.trim().isEmpty()) throw new IllegalStateException(reason);
                throw new IllegalStateException("WebPanel 请求失败（HTTP " + code + "）");
            }
            if (text.trim().isEmpty()) throw new IllegalStateException("WebPanel 返回了空响应");
            return text;
        } catch (SocketTimeoutException error) {
            throw new IllegalStateException("连接 WebPanel 超时，请检查网络或 Base URL");
        } catch (IOException error) {
            throw new IllegalStateException("连接 WebPanel 失败：" + error.getMessage());
        } finally {
            connection.disconnect();
        }
    }

    private static String readLimited(InputStream input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        while (true) {
            int count = input.read(buffer);
            if (count < 0) break;
            total += count;
            if (total > MAX_RESPONSE_BYTES) throw new IllegalStateException("WebPanel 响应过大（超过 4 MB）");
            out.write(buffer, 0, count);
        }
        input.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
