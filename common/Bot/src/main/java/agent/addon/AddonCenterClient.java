package agent.addon;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 附属插件中心客户端：拉取插件列表与下载文件（只做下载，下载后需重启生效）。 */
public final class AddonCenterClient {
    public static final String CENTER_URL = "https://addon.txssb.cn";
    private static final String API_BASE = "https://addon.txssb.cn/api.php";
    private static final int TIMEOUT_MILLIS = 20_000;
    private static final long MAX_FILE_BYTES = 64L * 1024 * 1024;
    private static final List<String> ALLOWED_PLATFORMS = Arrays.asList("spigot", "paper");

    private AddonCenterClient() { }

    /** 插件列表条目（原 KT data class）。 */
    public static final class AddonEntry {
        public final String id;
        public final String name;
        public final String version;
        public final String author;
        public final String description;
        public final List<String> tags;
        public final String serverType;
        public final String jarName;
        public final long jarSize;
        public final long downloads;
        public final String readme;

        public AddonEntry(String id, String name, String version, String author, String description,
                          List<String> tags, String serverType, String jarName, long jarSize,
                          long downloads, String readme) {
            this.id = id; this.name = name; this.version = version == null ? "" : version;
            this.author = author == null ? "" : author;
            this.description = description == null ? "" : description;
            this.tags = tags == null ? new ArrayList<>() : tags;
            this.serverType = serverType == null ? "" : serverType;
            this.jarName = jarName == null ? "" : jarName;
            this.jarSize = jarSize; this.downloads = downloads;
            this.readme = readme == null ? "" : readme;
        }

        public String getId() { return id; }
        public String getName() { return name; }
        public String getVersion() { return version; }
        public String getAuthor() { return author; }
        public String getDescription() { return description; }
        public List<String> getTags() { return tags; }
        public String getServerType() { return serverType; }
        public String getJarName() { return jarName; }
        public long getJarSize() { return jarSize; }
        public long getDownloads() { return downloads; }
        public String getReadme() { return readme; }
    }

    /** 下载结果（原 KT data class）。 */
    public static final class DownloadedAddon {
        public final String fileName;
        public final byte[] bytes;

        public DownloadedAddon(String fileName, byte[] bytes) {
            this.fileName = fileName; this.bytes = bytes;
        }

        public String getFileName() { return fileName; }
        public byte[] getBytes() { return bytes; }
    }

    /** 拉取插件列表，只保留 Spigot / Paper 平台。 */
    public static List<AddonEntry> listAddons(String search) {
        StringBuilder query = new StringBuilder("?action=list");
        try {
            if (search != null && !search.trim().isEmpty()) {
                query.append("&search=").append(URLEncoder.encode(search.trim(), "UTF-8"));
            }
            String body = readText(API_BASE + query);
            if (body == null) return new ArrayList<>();
            JSONObject root = JSON.parseObject(body);
            if (root == null) return new ArrayList<>();
            JSONArray plugins = root.getJSONArray("plugins");
            if (plugins == null) return new ArrayList<>();
            List<AddonEntry> out = new ArrayList<>();
            for (int i = 0; i < plugins.size(); i++) {
                JSONObject item = plugins.getJSONObject(i);
                if (item == null) continue;
                AddonEntry entry = toEntry(item);
                if (entry != null && isAllowedPlatform(entry.serverType)) out.add(entry);
            }
            return out;
        } catch (Exception e) {
            return new ArrayList<>();
        }
    }

    public static List<AddonEntry> listAddons() { return listAddons(null); }

    /** 获取单个插件详情（含 readme）。 */
    public static AddonEntry detail(String id) {
        try {
            String body = readText(API_BASE + "?action=detail&id=" + URLEncoder.encode(id, "UTF-8"));
            if (body == null) return null;
            JSONObject json = JSON.parseObject(body);
            return json != null ? toEntry(json) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 下载插件文件，返回建议的文件名与内容。 */
    public static DownloadedAddon download(String id) {
        HttpURLConnection connection = null;
        try {
            String encoded = URLEncoder.encode(id, "UTF-8");
            connection = (HttpURLConnection) new URL(API_BASE + "?action=fetch&id=" + encoded).openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setRequestProperty("User-Agent", "PenguinAgent-WebUI");
            int code = connection.getResponseCode();
            if (code < 200 || code > 299) return null;
            long declared = connection.getContentLengthLong();
            if (declared > MAX_FILE_BYTES) return null;
            InputStream stream = connection.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) > 0) out.write(buf, 0, n);
            stream.close();
            byte[] bytes = out.toByteArray();
            if (bytes.length == 0 || bytes.length > MAX_FILE_BYTES) return null;
            String name = null;
            String disposition = connection.getHeaderField("Content-Disposition");
            if (disposition != null) name = parseFileName(disposition);
            if (name == null || name.trim().isEmpty()) name = "addon-" + id + ".jar";
            return new DownloadedAddon(name, bytes);
        } catch (Exception e) {
            return null;
        } finally {
            if (connection != null) try { connection.disconnect(); } catch (Exception ignored) { }
        }
    }

    private static boolean isAllowedPlatform(String serverType) {
        String value = serverType == null ? "" : serverType.toLowerCase();
        for (String platform : ALLOWED_PLATFORMS) if (value.contains(platform)) return true;
        return false;
    }

    private static AddonEntry toEntry(JSONObject json) {
        String id = json.getString("id");
        if (id == null || id.trim().isEmpty()) return null;
        String name = json.getString("name");
        if (name == null || name.trim().isEmpty()) return null;
        List<String> tags = new ArrayList<>();
        JSONArray tagsArr = json.getJSONArray("tags");
        if (tagsArr != null) {
            for (int i = 0; i < tagsArr.size(); i++) {
                String tag = tagsArr.getString(i);
                if (tag != null && !tag.trim().isEmpty()) tags.add(tag);
            }
        }
        return new AddonEntry(id, name,
            orEmpty(json.getString("version")), orEmpty(json.getString("author")),
            orEmpty(json.getString("description")), tags,
            orEmpty(json.getString("server_type")), orEmpty(json.getString("jar_name")),
            json.getLongValue("jar_size"), json.getLongValue("downloads"),
            orEmpty(json.getString("readme")));
    }

    private static String parseFileName(String contentDisposition) {
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("filename\\*=UTF-8''([^;]+)").matcher(contentDisposition);
        if (m.find()) {
            try { return URLDecoder.decode(m.group(1), "UTF-8"); } catch (Exception ignored) { }
        }
        m = java.util.regex.Pattern.compile("filename=\"?([^\";]+)\"?").matcher(contentDisposition);
        return m.find() ? m.group(1) : "";
    }

    private static String readText(String url) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setRequestProperty("User-Agent", "PenguinAgent-WebUI");
            connection.setRequestProperty("Accept", "application/json");
            int code = connection.getResponseCode();
            if (code < 200 || code > 299) return null;
            InputStream stream = connection.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) > 0) out.write(buf, 0, n);
            stream.close();
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        } finally {
            if (connection != null) try { connection.disconnect(); } catch (Exception ignored) { }
        }
    }

    private static String orEmpty(String s) { return s == null ? "" : s; }
}
