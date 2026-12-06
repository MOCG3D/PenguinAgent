package agent.update;

import agent.provider.BotShared;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * 版本更新检查（Java 手写版，原 Kotlin object 语义 1:1）：
 * 启动时后台检查一次，/版本 命令可再次触发。
 *
 * 只认正式 Release（忽略 draft 与 Pre-Release），失败时仅记录状态，不影响插件运行。
 * 优先使用官网版本接口，失败再回退到 GitHub Releases（老旧 JDK 可能不信任 GitHub 根证书）。
 */
public final class UpdateChecker {
    private static final String GITHUB_API_PATH = "https://api.github.com/repos/HuHoBot/PenguinAgent/releases";

    /** 主站优先，加速源只做失败回退。 */
    private static final List<String> GITHUB_RELEASES_URLS = FetchRoutes.candidates(GITHUB_API_PATH);
    private static final String OFFICIAL_SITE = "https://huhobot.dpdns.org";
    private static final String PROJECT_URL = "https://github.com/HuHoBot/PenguinAgent";
    private static final String DOCS_URL = "https://docs.huhobot.dpdns.org/";
    private static final int TIMEOUT_MILLIS = 4_000;
    private static final long CACHE_MILLIS = 10 * 60 * 1000L;

    public static final String SITE_URL = OFFICIAL_SITE;
    public static final String PROJECT = PROJECT_URL;
    public static final String DOCS = DOCS_URL;

    private static volatile String latestVersion = null;
    private static volatile long checkedAt = 0L;
    private static volatile boolean notifiedOutdated = false;
    private static volatile boolean failureLogged = false;
    private static final AtomicBoolean CHECKING = new AtomicBoolean(false);
    private static volatile boolean stopping = false;
    private static volatile ExecutorService startupExecutor = null;
    private static final AtomicReference<HttpURLConnection> ACTIVE_CONNECTION = new AtomicReference<>(null);

    private UpdateChecker() { }

    /** 检查结果（原 Kotlin data class UpdateState）。 */
    public static final class UpdateState {
        public final String latest;
        public final boolean outdated;
        public final boolean checked;

        public UpdateState(String latest, boolean outdated, boolean checked) {
            this.latest = latest;
            this.outdated = outdated;
            this.checked = checked;
        }

        public static UpdateState disabled() {
            return new UpdateState(null, false, false);
        }

        public String getLatest() { return latest; }
        public boolean isOutdated() { return outdated; }
        public boolean isChecked() { return checked; }
    }

    /** 启动后调用：异步检查一次，发现新版时控制台提示一次。 */
    public static synchronized void checkOnStartup(agent.HuHoBot plugin) {
        stopping = false;
        if (!plugin.isUpdateCheckEnabled()) return;
        ExecutorService prev = startupExecutor;
        if (prev != null) prev.shutdownNow();
        ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Agent-UpdateCheck");
            t.setDaemon(true);
            return t;
        });
        startupExecutor = exec;
        exec.execute(() -> {
            if (stopping) return;
            UpdateState state = null;
            try {
                state = check(plugin, true);
            } catch (Throwable ignored) { }
            if (state == null) return;
            if (!stopping && state.outdated && !notifiedOutdated) {
                notifiedOutdated = true;
                try {
                    if (!stopping) plugin.log_info("发现新版本 " + state.latest + "，请前往官网 " + OFFICIAL_SITE + " 下载更新");
                } catch (Throwable ignored) { }
            }
        });
    }

    /** 停止联网检查并等待当前读取退出，避免服务器卸载插件 JAR 后仍访问资源。 */
    public static synchronized void shutdown() {
        stopping = true;
        HttpURLConnection conn = ACTIVE_CONNECTION.getAndSet(null);
        if (conn != null) conn.disconnect();
        ExecutorService prev = startupExecutor;
        if (prev != null) prev.shutdownNow();
        try {
            if (prev != null) prev.awaitTermination(3, TimeUnit.SECONDS);
        } catch (Throwable ignored) { }
        startupExecutor = null;
    }

    /** 10 分钟内已检查过则直接返回缓存结果，否则返回 null。 */
    public static UpdateState cachedState(agent.HuHoBot plugin) {
        if (stopping) return null;
        String cached = latestVersion;
        if (cached == null) return null;
        if (System.currentTimeMillis() - checkedAt >= CACHE_MILLIS) return null;
        return new UpdateState(cached, isOutdated(plugin, cached), true);
    }

    /** 执行一次检查；10 分钟内复用缓存，force=true 时忽略缓存。 */
    public static UpdateState check(agent.HuHoBot plugin, boolean force) {
        if (stopping || !plugin.isUpdateCheckEnabled()) return UpdateState.disabled();
        long now = System.currentTimeMillis();
        String cached = latestVersion;
        if (!force && cached != null && now - checkedAt < CACHE_MILLIS) {
            return new UpdateState(cached, isOutdated(plugin, cached), true);
        }
        if (!CHECKING.compareAndSet(false, true)) {
            boolean outdated = cached != null && isOutdated(plugin, cached);
            return new UpdateState(cached, outdated, cached != null);
        }
        try {
            String latest = fetchLatestRelease();
            if (latest == null) {
                return new UpdateState(cached, false, false);
            }
            latestVersion = latest;
            checkedAt = System.currentTimeMillis();
            failureLogged = false;
            return new UpdateState(latest, isOutdated(plugin, latest), true);
        } finally {
            CHECKING.set(false);
        }
    }

    public static boolean isStopping() {
        return stopping;
    }

    private static boolean isOutdated(agent.HuHoBot plugin, String latest) {
        return compareVersion(latest, plugin.getPluginVersion()) > 0;
    }

    /** 依次尝试配置的数据源、gh-proxy 代理的 GitHub API、GitHub API 直连。 */
    private static String fetchLatestRelease() {
        List<String> urls = new ArrayList<>();
        List<SourceKind> kinds = new ArrayList<>();
        urls.add(GITHUB_API_PATH);
        kinds.add(SourceKind.GITHUB_LIST);
        for (String s : configuredSources()) {
            urls.add(s);
            kinds.add(SourceKind.AUTO);
        }
        for (int i = 1; i < GITHUB_RELEASES_URLS.size(); i++) {
            urls.add(GITHUB_RELEASES_URLS.get(i));
            kinds.add(SourceKind.GITHUB_LIST);
        }
        List<String> failures = new ArrayList<>();
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < urls.size(); i++) {
            String url = urls.get(i);
            SourceKind kind = kinds.get(i);
            if (!seen.add(url)) continue;
            if (stopping || Thread.currentThread().isInterrupted()) return null;
            String label = shortLabel(url);
            String body;
            try {
                body = readBody(url);
            } catch (Exception error) {
                failures.add(label + "=" + error.getClass().getSimpleName());
                continue;
            }
            if (body == null) {
                failures.add(label + "=HTTP 失败");
                continue;
            }
            String version;
            try {
                version = kind == SourceKind.GITHUB_LIST ? parseGithubReleases(body) : parseAuto(body);
            } catch (Exception error) {
                failures.add(label + "=解析失败");
                version = null;
            }
            if (version != null) return version;
            failures.add(label + "=无有效版本");
        }
        if (!failures.isEmpty() && !failureLogged) {
            failureLogged = true;
            BotLog.debug("检查更新失败（已降级为不提示）: " + String.join("; ", failures));
        }
        return null;
    }

    private static String shortLabel(String url) {
        if (url.contains("gh-proxy.org")) return "gh-proxy";
        if (url.contains("api.github.com")) return "github";
        return url.length() > 48 ? url.substring(0, 48) : url;
    }

    private enum SourceKind { GITHUB_LIST, AUTO }

    /** update-check.url 中配置的自定义数据源，逗号分隔。 */
    private static List<String> configuredSources() {
        try {
            List<String> out = new ArrayList<>();
            for (String s : BotShared.getPlugin().getUpdateCheckUrls().split(",")) {
                String t = s.trim();
                if (t.startsWith("http://") || t.startsWith("https://")) out.add(t);
            }
            return out;
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    /**
     * 通用解析：兼容 JSON（{"version"/"tag"/"tag_name"}）与纯文本版本号（如 version.txt 内容 1.12.0）。
     */
    private static String parseAuto(String body) {
        String trimmed = body.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.startsWith("{")) {
            JSONObject json = JSON.parseObject(trimmed);
            if (json == null) return null;
            String v = json.getString("version");
            if (v == null) v = json.getString("tag");
            if (v == null) v = json.getString("tag_name");
            return normalize(v);
        }
        java.util.regex.Matcher m = Pattern.compile("\\d+(?:\\.\\d+)*").matcher(trimmed);
        return m.find() ? normalize(m.group()) : null;
    }

    /** GitHub releases 列表：取最新的非 draft、非 Pre-Release。 */
    private static String parseGithubReleases(String body) {
        String trimmed = body.trim();
        if (!trimmed.startsWith("[")) return null;
        JSONArray releases = JSON.parseArray(trimmed);
        if (releases == null) releases = new JSONArray();
        String bestPublished = null;
        String bestTag = null;
        for (int i = 0; i < releases.size(); i++) {
            JSONObject obj = releases.getJSONObject(i);
            if (obj == null) continue;
            if (obj.getBooleanValue("draft") || obj.getBooleanValue("prerelease")) continue;
            String published = obj.getString("published_at");
            if (published == null) published = "";
            if (bestPublished == null || published.compareTo(bestPublished) > 0) {
                bestPublished = published;
                bestTag = obj.getString("tag_name");
            }
        }
        return normalize(bestTag);
    }

    private static String normalize(String tag) {
        if (tag == null) return null;
        String t = tag.trim();
        if (t.startsWith("v")) t = t.substring(1);
        return t.isEmpty() ? null : t;
    }

    private static String readBody(String url) throws Exception {
        if (stopping) return null;
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        ACTIVE_CONNECTION.set(connection);
        connection.setRequestMethod("GET");
        connection.setConnectTimeout(TIMEOUT_MILLIS);
        connection.setReadTimeout(TIMEOUT_MILLIS);
        connection.setRequestProperty("User-Agent", "PenguinAgent-UpdateCheck");
        connection.setRequestProperty("Accept", "application/vnd.github+json, application/json");
        try {
            int code = connection.getResponseCode();
            if (code < 200 || code > 299) return null;
            java.io.InputStream in = connection.getInputStream();
            try {
                byte[] bytes = readAll(in);
                return new String(bytes, StandardCharsets.UTF_8);
            } finally {
                in.close();
            }
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] readAll(java.io.InputStream in) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    /** 比较两个版本号，返回 1 表示 left 更新，-1 表示 right 更新，0 表示相同。 */
    private static int compareVersion(String left, String right) {
        List<Integer> a = versionParts(left);
        List<Integer> b = versionParts(right);
        for (int i = 0; i < Math.max(a.size(), b.size()); i++) {
            int x = i < a.size() ? a.get(i) : 0;
            int y = i < b.size() ? b.get(i) : 0;
            if (x != y) return Integer.compare(x, y);
        }
        return 0;
    }

    private static List<Integer> versionParts(String value) {
        String v = value.trim();
        if (v.startsWith("v")) v = v.substring(1);
        List<Integer> out = new ArrayList<>();
        for (String part : v.split("[._-]")) {
            Integer n = null;
            try {
                n = Integer.parseInt(part);
            } catch (NumberFormatException ignored) { }
            out.add(n != null ? n : 0);
        }
        return out;
    }

    private static final class BotLog {
        static void debug(String message) {
            try {
                if (UpdateChecker.isStopping()) return;
                BotShared.getPlugin().log_debug("更新检查：" + message);
            } catch (Exception ignored) { }
        }
    }
}
