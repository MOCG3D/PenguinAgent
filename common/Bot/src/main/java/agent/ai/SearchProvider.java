package agent.ai;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.io.ByteArrayOutputStream;
import java.util.regex.Pattern;

/**
 * AI 联网搜索（Java 手写版，原 Kotlin object 语义 1:1）。
 * 支持服务商：exa/brave/jina/pmeta/zhipu/doubao/deepseek/custom/js
 */
public final class SearchProvider {
    private static final Map<String, String> DEFAULT_URLS = new LinkedHashMap<>();
    static {
        DEFAULT_URLS.put("exa", "https://api.exa.ai/search");
        DEFAULT_URLS.put("brave", "https://api.search.brave.com/res/v1/web/search");
        DEFAULT_URLS.put("jina", "https://r.jina.ai/");
        DEFAULT_URLS.put("pmeta", "https://metaphor.sogou.com/v1/search");
        DEFAULT_URLS.put("zhipu", "https://open.bigmodel.cn/api/paas/v4/web_search");
        DEFAULT_URLS.put("doubao", "https://ark.cn-beijing.volces.com/api/v3/search");
        DEFAULT_URLS.put("deepseek", "https://api.deepseek.com/v1/search");
    }

    private static final Pattern TAG_PATTERN = Pattern.compile("<[^>]*>");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    /** 搜索结果（原 Kotlin data class）。 */
    public static final class Result {
        public final String title;
        public final String url;
        public final String snippet;

        public Result(String title, String url, String snippet) {
            this.title = title;
            this.url = url;
            this.snippet = snippet;
        }

        public String getTitle() { return title; }
        public String getUrl() { return url; }
        public String getSnippet() { return snippet; }
    }

    /** 抓取的网页（原 Kotlin data class）。 */
    public static final class Page {
        public final String url;
        public final String title;
        public final String content;

        public Page(String url, String title, String content) {
            this.url = url;
            this.title = title;
            this.content = content;
        }

        public String getUrl() { return url; }
        public String getTitle() { return title; }
        public String getContent() { return content; }
    }

    /** 搜索配置（原 Kotlin data class）。 */
    public static final class Config {
        public final String provider;
        public final String apiUrl;
        public final String apiKey;
        public final int resultCount;
        public final boolean fetchPages;
        public final String jsCode;

        public Config(String provider, String apiUrl, String apiKey, int resultCount,
                      boolean fetchPages, String jsCode) {
            this.provider = provider;
            this.apiUrl = apiUrl;
            this.apiKey = apiKey;
            this.resultCount = resultCount;
            this.fetchPages = fetchPages;
            this.jsCode = jsCode;
        }

        public String getProvider() { return provider; }
        public String getApiUrl() { return apiUrl; }
        public String getApiKey() { return apiKey; }
        public int getResultCount() { return resultCount; }
        public boolean isFetchPages() { return fetchPages; }
        public String getJsCode() { return jsCode; }
    }

    private SearchProvider() { }

    public static List<Result> search(Config config, String query) {
        // 多关键词拆分：查询含空格时按空格分成多个单关键词分别搜索，结果合并去重
        if (config.provider.trim().equalsIgnoreCase("bing") && query != null && query.contains(" ")) {
            String[] keywords = query.trim().split("\\s+");
            if (keywords.length > 1) {
                java.util.LinkedHashMap<String, Result> merged = new java.util.LinkedHashMap<>();
                int per = Math.max(3, config.resultCount / keywords.length);
                for (String kw : keywords) {
                    for (Result r : searchBing(config, kw)) {
                        merged.putIfAbsent(r.url, r);
                        if (merged.size() >= config.resultCount) break;
                    }
                    if (merged.size() >= config.resultCount) break;
                }
                return new ArrayList<>(merged.values());
            }
        }
        switch (config.provider.trim().toLowerCase()) {
            case "exa": return searchExa(config, query);
            case "brave": return searchBrave(config, query);
            case "jina": return searchJina(config, query);
            case "pmeta": return searchPmeta(config, query);
            case "zhipu": return searchZhipu(config, query);
            case "doubao": return searchDoubao(config, query);
            case "deepseek": return searchDeepseek(config, query);
            case "custom": return searchCustom(config, query);
            case "bing": return searchBing(config, query);
            default: return new ArrayList<>();
        }
    }

    /**
     * 必应网页搜索（免 key）：GET https://www.bing.com/search?q=…，
     * 解析 HTML 结果列表（<li class="b_algo"> 标题/链接/摘要）。
     * 免费可用；被风控时返回空列表。
     */
    private static java.util.List<Result> searchBing(Config config, String query) {
        java.util.List<Result> out = new java.util.ArrayList<>();
        try {
            String url = "https://www.bing.com/search?q="
                + java.net.URLEncoder.encode(query, "UTF-8")
                + "&setlang=zh-hans&count=" + Math.min(20, Math.max(3, config.resultCount));
            HttpURLConnection conn = openHttp(url, "GET");
            conn.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            int code = conn.getResponseCode();
            if (code < 200 || code > 299) { conn.disconnect(); return out; }
            String html = readStream(conn.getInputStream());
            conn.disconnect();
            // 解析 <li class="b_algo">…<h2><a href="URL">TITLE</a></h2>…<p>SNIPPET</p>
            java.util.regex.Matcher li = java.util.regex.Pattern
                .compile("<li class=\"b_algo\"[^>]*>(.*?)</li>", java.util.regex.Pattern.DOTALL)
                .matcher(html);
            while (li.find() && out.size() < config.resultCount) {
                String block = li.group(1);
                java.util.regex.Matcher a = java.util.regex.Pattern
                    .compile("<h2[^>]*><a[^>]*href=\"([^\"]+)\"[^>]*>(.*?)</a>", java.util.regex.Pattern.DOTALL)
                    .matcher(block);
                if (!a.find()) continue;
                String link = a.group(1).replaceAll("&amp;", "&");
                String title = a.group(2).replaceAll("<[^>]+>", "").trim();
                String snippet = "";
                java.util.regex.Matcher p = java.util.regex.Pattern
                    .compile("<p[^>]*>(.*?)</p>", java.util.regex.Pattern.DOTALL)
                    .matcher(block);
                if (p.find()) snippet = p.group(1).replaceAll("<[^>]+>", "").trim();
                if (title.isEmpty()) continue;
                out.add(new Result(title, link, snippet));
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** 抓取指定网页内容，返回标题和正文（Markdown 形式）。 */
    public static Page fetchPage(String url) {
        try {
            HttpURLConnection conn = openHttp(url, "GET");
            int code = conn.getResponseCode();
            if (code < 200 || code > 299) { conn.disconnect(); return null; }
            String html = readStream(conn.getInputStream());
            conn.disconnect();
            return new Page(url, extractTitle(html), htmlToMarkdown(html).substring(0, Math.min(5000, htmlToMarkdown(html).length())));
        } catch (Throwable t) {
            return null;
        }
    }

    public static String summarize(List<Result> results) {
        return summarize(results, 5);
    }

    public static String summarize(List<Result> results, int limit) {
        if (results.isEmpty()) return "（无搜索结果）";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(limit, results.size()); i++) {
            Result r = results.get(i);
            if (i > 0) sb.append('\n');
            sb.append(i + 1).append(". ").append(r.title).append("\n   ").append(r.url)
              .append("\n   ").append(r.snippet, 0, Math.min(300, r.snippet.length()));
        }
        return sb.toString();
    }

    // ── 各家服务商实现 ──

    private static List<Result> searchExa(Config config, String query) {
        if (config.apiKey.trim().isEmpty()) return new ArrayList<>();
        JSONObject body = new JSONObject();
        body.put("query", query);
        body.put("numResults", Math.min(Math.max(config.resultCount, 1), 10));
        JSONObject contents = new JSONObject();
        contents.put("snippet", true);
        contents.put("summary", config.fetchPages);
        body.put("contents", contents);
        String text = postJson(DEFAULT_URLS.get("exa"), config.apiKey, body.toJSONString());
        return text == null ? new ArrayList<>() : parseExaResponse(text, config.resultCount);
    }

    private static List<Result> searchBrave(Config config, String query) {
        if (config.apiKey.trim().isEmpty()) return new ArrayList<>();
        try {
            String url = DEFAULT_URLS.get("brave") + "?q=" + URLEncoder.encode(query, "UTF-8")
                + "&count=" + Math.min(Math.max(config.resultCount, 1), 20);
            String text = getWithHeader(url, config.apiKey, "X-Subscription-Token");
            return text == null ? new ArrayList<>() : parseBraveResponse(text, config.resultCount);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private static List<Result> searchJina(Config config, String query) {
        if (config.apiKey.trim().isEmpty()) return new ArrayList<>();
        try {
            String url = "https://s.jina.ai/" + URLEncoder.encode(query, "UTF-8");
            String text = getWithHeader(url, config.apiKey, "Authorization");
            return text == null ? new ArrayList<>() : parseJinaResponse(text, config.resultCount);
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    private static List<Result> searchPmeta(Config config, String query) {
        if (config.apiKey.trim().isEmpty()) return new ArrayList<>();
        JSONObject body = new JSONObject();
        body.put("query", query);
        body.put("count", Math.min(Math.max(config.resultCount, 1), 10));
        String text = postJson(DEFAULT_URLS.get("pmeta"), config.apiKey, body.toJSONString());
        return text == null ? new ArrayList<>() : parseFlexibleJson(text, config.resultCount);
    }

    private static List<Result> searchZhipu(Config config, String query) {
        if (config.apiKey.trim().isEmpty()) return new ArrayList<>();
        JSONObject body = new JSONObject();
        body.put("query", query);
        body.put("count", Math.min(Math.max(config.resultCount, 1), 10));
        String text = postJson(DEFAULT_URLS.get("zhipu"), config.apiKey, body.toJSONString());
        return text == null ? new ArrayList<>() : parseFlexibleJson(text, config.resultCount);
    }

    private static List<Result> searchDoubao(Config config, String query) {
        if (config.apiKey.trim().isEmpty()) return new ArrayList<>();
        JSONObject body = new JSONObject();
        body.put("query", query);
        body.put("count", Math.min(Math.max(config.resultCount, 1), 10));
        String text = postJson(DEFAULT_URLS.get("doubao"), config.apiKey, body.toJSONString());
        return text == null ? new ArrayList<>() : parseFlexibleJson(text, config.resultCount);
    }

    private static List<Result> searchDeepseek(Config config, String query) {
        if (config.apiKey.trim().isEmpty()) return new ArrayList<>();
        JSONObject body = new JSONObject();
        body.put("query", query);
        body.put("count", Math.min(Math.max(config.resultCount, 1), 10));
        String text = postJson(DEFAULT_URLS.get("deepseek"), config.apiKey, body.toJSONString());
        return text == null ? new ArrayList<>() : parseFlexibleJson(text, config.resultCount);
    }

    private static List<Result> searchCustom(Config config, String query) {
        if (config.apiUrl.trim().isEmpty()) return new ArrayList<>();
        String body;
        try {
            if (config.apiUrl.contains("{query}")) {
                String filled = config.apiUrl
                    .replace("{query}", URLEncoder.encode(query, "UTF-8"))
                    .replace("{count}", String.valueOf(config.resultCount))
                    .replace("{apikey}", URLEncoder.encode(config.apiKey, "UTF-8"));
                body = httpGetWithHeader(filled, config.apiKey);
                if (body == null) return new ArrayList<>();
            } else {
                HttpURLConnection conn = openHttp(config.apiUrl, "POST");
                if (!config.apiKey.trim().isEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer " + config.apiKey);
                    conn.setRequestProperty("X-API-KEY", config.apiKey);
                }
                conn.setRequestProperty("Content-Type", "application/json");
                conn.setDoOutput(true);
                JSONObject reqBody = new JSONObject();
                reqBody.put("query", query);
                reqBody.put("count", config.resultCount);
                conn.getOutputStream().write(reqBody.toJSONString().getBytes(StandardCharsets.UTF_8));
                int code = conn.getResponseCode();
                body = code >= 200 && code <= 299 ? readStream(conn.getInputStream()) : "";
                conn.disconnect();
                if (code < 200 || code > 299) return new ArrayList<>();
            }
        } catch (Throwable t) {
            return new ArrayList<>();
        }
        return parseFlexibleJson(body, config.resultCount);
    }

    // ── 响应解析 ──

    private static List<Result> parseExaResponse(String text, int count) {
        JSONObject json = parseJson(text);
        if (json == null) return new ArrayList<>();
        JSONArray array = json.getJSONArray("results");
        if (array == null) return new ArrayList<>();
        List<Result> out = new ArrayList<>();
        for (int i = 0; i < array.size() && out.size() < count; i++) {
            JSONObject item = array.getJSONObject(i);
            if (item == null || item.getString("title") == null) continue;
            out.add(new Result(stripTags(item.getString("title")),
                item.getString("url") == null ? "" : item.getString("url"),
                stripTags(item.getString("snippet") != null ? item.getString("snippet")
                    : item.getString("summary") != null ? item.getString("summary") : "")));
        }
        return out;
    }

    private static List<Result> parseBraveResponse(String text, int count) {
        JSONObject json = parseJson(text);
        if (json == null) return new ArrayList<>();
        JSONArray array = null;
        JSONObject web = json.getJSONObject("web");
        if (web != null) array = web.getJSONArray("results");
        if (array == null) array = json.getJSONArray("results");
        if (array == null) return new ArrayList<>();
        List<Result> out = new ArrayList<>();
        for (int i = 0; i < array.size() && out.size() < count; i++) {
            JSONObject item = array.getJSONObject(i);
            if (item == null || item.getString("title") == null) continue;
            out.add(new Result(stripTags(item.getString("title")),
                item.getString("url") == null ? "" : item.getString("url"),
                stripTags(item.getString("description") != null ? item.getString("description")
                    : item.getString("snippet") != null ? item.getString("snippet") : "")));
        }
        return out;
    }

    private static List<Result> parseJinaResponse(String text, int count) {
        List<Result> out = new ArrayList<>();
        for (String line : text.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("- [") || trimmed.startsWith("* [")) {
                int idx1 = trimmed.indexOf("](");
                int idx2 = trimmed.lastIndexOf(")");
                if (idx1 > 0 && idx2 > idx1) {
                    out.add(new Result(trimmed.substring(3, idx1), trimmed.substring(idx1 + 2, idx2), ""));
                    if (out.size() >= count) break;
                }
            }
        }
        return out;
    }

    private static List<Result> parseFlexibleJson(String body, int count) {
        JSONObject json = parseJson(body);
        if (json == null) return new ArrayList<>();
        JSONArray array = firstNonNull(
            json.getJSONArray("results"),
            json.getJSONObject("data") != null ? json.getJSONObject("data").getJSONArray("results") : null,
            json.getJSONObject("data") != null ? json.getJSONObject("data").getJSONArray("items") : null,
            json.getJSONArray("data"), json.getJSONArray("items"), json.getJSONArray("organic"),
            json.getJSONArray("news"), json.getJSONArray("list"), json.getJSONArray("webPages"));
        if (array == null) return new ArrayList<>();
        List<Result> out = new ArrayList<>();
        for (int i = 0; i < array.size() && out.size() < count; i++) {
            JSONObject item = array.getJSONObject(i);
            if (item == null) continue;
            String title = item.getString("title") != null ? item.getString("title") : item.getString("name");
            if (title == null) continue;
            String url = item.getString("url") != null ? item.getString("url") : item.getString("link");
            String snippet = firstNonNullStr(item.getString("snippet"), item.getString("content"),
                item.getString("summary"), item.getString("description"));
            out.add(new Result(stripTags(title), url != null ? url : "", stripTags(snippet)));
        }
        return out;
    }

    private static String stripTags(String html) {
        return WHITESPACE.matcher(TAG_PATTERN.matcher(html)
            .replaceAll("").replace("&nbsp;", " ").replace("&amp;", "&")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\""))
            .replaceAll(" ").trim();
    }

    private static String extractTitle(String html) {
        java.util.regex.Matcher m = Pattern.compile("<title[^>]*>(.*?)</title>",
            Pattern.DOTALL).matcher(html);
        return m.find() ? m.group(1) : stripTags(html.substring(0, Math.min(200, html.length())));
    }

    private static String htmlToMarkdown(String html) {
        String text = html
            .replaceAll("(?s)<script.*?</script>", "")
            .replaceAll("(?s)<style.*?</style>", "")
            .replaceAll("<[^>]*>", "\n")
            .replaceAll("\\n{3,}", "\n\n")
            .replaceAll("\\s+", " ")
            .trim();
        return text.substring(0, Math.min(5000, text.length()));
    }

    // ── HTTP ──

    private static String postJson(String url, String apiKey, String body) {
        try {
            HttpURLConnection conn = openHttp(url, "POST");
            conn.setRequestProperty("Authorization", "Bearer " + apiKey);
            conn.setRequestProperty("X-API-KEY", apiKey);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setDoOutput(true);
            conn.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
            int code = conn.getResponseCode();
            String text = code >= 200 && code <= 299 ? readStream(conn.getInputStream()) : null;
            conn.disconnect();
            return code >= 200 && code <= 299 ? text : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String getWithHeader(String url, String apiKey, String headerName) {
        try {
            HttpURLConnection conn = openHttp(url, "GET");
            conn.setRequestProperty(headerName, apiKey);
            int code = conn.getResponseCode();
            String text = code >= 200 && code <= 299 ? readStream(conn.getInputStream()) : null;
            conn.disconnect();
            return code >= 200 && code <= 299 ? text : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String httpGetWithHeader(String url, String apiKey) {
        try {
            HttpURLConnection conn = openHttp(url, "GET");
            if (!apiKey.trim().isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + apiKey);
                conn.setRequestProperty("X-API-KEY", apiKey);
            }
            int code = conn.getResponseCode();
            String text = code >= 200 && code <= 299 ? readStream(conn.getInputStream()) : null;
            conn.disconnect();
            return code >= 200 && code <= 299 ? text : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static HttpURLConnection openHttp(String url, String method) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection(ProxySupport.currentProxy());
        conn.setRequestMethod(method);
        conn.setConnectTimeout(8_000);
        conn.setReadTimeout(15_000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (compatible; HuHoBot-Penguin)");
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        return conn;
    }

    private static String readStream(java.io.InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static JSONObject parseJson(String text) {
        try { return JSON.parseObject(text); } catch (Throwable t) { return null; }
    }

    @SafeVarargs
    private static <T> T firstNonNull(T... values) {
        for (T v : values) if (v != null) return v;
        return null;
    }

    private static String firstNonNullStr(String... values) {
        for (String v : values) if (v != null) return v;
        return "";
    }
}
