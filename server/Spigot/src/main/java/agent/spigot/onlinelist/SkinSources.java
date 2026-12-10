package agent.spigot.onlinelist;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import javax.imageio.stream.ImageInputStream;

/** 可选多来源皮肤客户端；请求有界并可取消。 */
public class SkinSources {
    private final List<Map<String, String>> sources;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final Set<HttpURLConnection> connections = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;
    private final Set<String> privateHosts;

    public SkinSources(List<Map<String, String>> sources, int connectTimeoutMs, int readTimeoutMs) {
        this.sources = sources != null ? sources : defaults();
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
        Set<String> hosts = new HashSet<>();
        for (Map<String, String> row : this.sources) {
            if (!"true".equalsIgnoreCase(row.get("allow-private"))) continue;
            for (String key : new String[]{"url", "root"}) {
                String value = row.get(key);
                if (value == null) continue;
                try {
                    hosts.add(new URL(value.replace("{name}", "Player").replace("{uuid}", "0")).getHost());
                } catch (Throwable ignored) { }
            }
        }
        this.privateHosts = hosts;
    }

    /** 测试/调用方便捷重载（还原 KT 默认超时语义）。 */
    public SkinSources(List<Map<String, String>> sources) {
        this(sources, 5000, 5000);
    }

    public SkinSources() {
        this(defaults(), 3000, 5000);
    }

    public void close() {
        closed = true;
        List<HttpURLConnection> active = new ArrayList<>(connections);
        connections.clear();
        if (!active.isEmpty()) {
            Thread thread = new Thread(() -> {
                for (HttpURLConnection connection : active) {
                    try { connection.disconnect(); } catch (Throwable ignored) { }
                }
            }, "HuHoBot-SkinDisconnect");
            thread.setDaemon(true);
            thread.start();
        }
    }

    public static List<Map<String, String>> defaults() {
        List<Map<String, String>> out = new ArrayList<>();
        out.add(new java.util.LinkedHashMap<String, String>() {{
            put("type", "csl"); put("url", "https://littleskin.cn/csl/{name}.json"); put("root", "https://littleskin.cn");
        }});
        out.add(new java.util.LinkedHashMap<String, String>() {{
            put("type", "csl"); put("url", "https://skin.prinzeugen.net/csl/{name}.json"); put("root", "https://skin.prinzeugen.net");
        }});
        out.add(new java.util.LinkedHashMap<String, String>() {{
            put("type", "mojang"); put("url", "https://api.mojang.com/users/profiles/minecraft/{name}");
        }});
        out.add(new java.util.LinkedHashMap<String, String>() {{
            put("type", "ely"); put("url", "https://skinsystem.ely.by/textures/{name}");
        }});
        out.add(new java.util.LinkedHashMap<String, String>() {{
            put("type", "ashcon"); put("url", "https://api.ashcon.app/mojang/v2/user/{name}");
        }});
        out.add(new java.util.LinkedHashMap<String, String>() {{
            put("type", "crafatar"); put("url", "https://crafatar.com/avatars/{uuid}?size=64&overlay=true");
        }});
        out.add(new java.util.LinkedHashMap<String, String>() {{
            put("type", "avatar"); put("url", "https://mc-heads.net/avatar/{name}/64");
        }});
        return out;
    }

    public static boolean textureIsSlim(String value) {
        try {
            if (value == null || value.trim().isEmpty()) return false;
            String raw = value.startsWith("{")
                ? value : new String(java.util.Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
            JSONObject json = JSON.parseObject(raw);
            JSONObject textures = json.getJSONObject("textures");
            JSONObject skin = textures != null ? textures.getJSONObject("SKIN") : json.getJSONObject("SKIN");
            JSONObject metadata = skin != null ? skin.getJSONObject("metadata") : null;
            String model = metadata != null ? metadata.getString("model") : null;
            return "slim".equalsIgnoreCase(model);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** The inventory renderer has a 64px UV map; retain 64x32 legacy skins, reduce HD safely. */
    public static BufferedImage normaliseFullSkin(BufferedImage image) {
        if (image == null || image.getWidth() < 64 || image.getWidth() > 2048
            || image.getWidth() % 64 != 0
            || (image.getHeight() != image.getWidth() && image.getHeight() * 2 != image.getWidth())) return null;
        if (image.getWidth() == 64) return image;
        BufferedImage result = new BufferedImage(64,
            image.getHeight() == image.getWidth() ? 64 : 32, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = result.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR);
            g.drawImage(image, 0, 0, result.getWidth(), result.getHeight(), null);
        } finally {
            g.dispose();
        }
        return result;
    }

    public static BufferedImage image(byte[] bytes) {
        if (bytes == null) return null;
        try {
            ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes));
            if (stream == null) return null;
            try {
                java.util.Iterator<javax.imageio.ImageReader> readers = ImageIO.getImageReaders(stream);
                if (!readers.hasNext()) return null;
                javax.imageio.ImageReader reader = readers.next();
                try {
                    reader.setInput(stream);
                    int width = reader.getWidth(0);
                    int height = reader.getHeight(0);
                    if (width < 8 || width > 2048 || height < 8 || height > 2048) return null;
                    return reader.read(0);
                } finally {
                    reader.dispose();
                }
            } finally {
                try { stream.close(); } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 每次重定向都重新校验，拒绝内网/回环地址，避免远程皮肤配置变成 SSRF。 */
    public byte[] fetchUrl(String address, int limit) {
        String current = address;
        for (int attempt = 0; attempt < 3; attempt++) {
            if (closed || Thread.currentThread().isInterrupted()) return null;
            URL url;
            try { url = new URL(current); } catch (Throwable ignored) { return null; }
            if (!"http".equals(url.getProtocol()) && !"https".equals(url.getProtocol())) return null;
            if (url.getUserInfo() != null) return null;
            InetAddress[] ips;
            try { ips = InetAddress.getAllByName(url.getHost()); } catch (Throwable ignored) { return null; }
            if (!privateHosts.contains(url.getHost())) {
                for (InetAddress ip : ips) {
                    if (ip.isAnyLocalAddress() || ip.isLoopbackAddress() || ip.isSiteLocalAddress()
                        || ip.isLinkLocalAddress() || ip.isMulticastAddress()) return null;
                }
            }
            HttpURLConnection connection;
            try { connection = (HttpURLConnection) url.openConnection(); } catch (Throwable ignored) { return null; }
            connections.add(connection);
            try {
                if (closed) return null;
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(Math.min(Math.max(connectTimeoutMs, 250), 15000));
                connection.setReadTimeout(Math.min(Math.max(readTimeoutMs, 250), 15000));
                connection.setRequestProperty("User-Agent", "PenguinAgent/2.2.0");
                int status = connection.getResponseCode();
                if (status >= 300 && status <= 399) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) return null;
                    current = new URL(url, location).toString();
                    continue;
                }
                if (status < 200 || status > 299 || connection.getContentLengthLong() > limit) return null;
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                try (java.io.InputStream input = connection.getInputStream()) {
                    while (true) {
                        if (closed || Thread.currentThread().isInterrupted()) return null;
                        int count = input.read(buffer);
                        if (count < 0) break;
                        if (output.size() + count > limit) return null;
                        output.write(buffer, 0, count);
                    }
                }
                return output.toByteArray();
            } catch (Throwable ignored) {
                return null;
            } finally {
                connections.remove(connection);
                connection.disconnect();
            }
        }
        return null;
    }

    public byte[] fetchUrl(String address) {
        return fetchUrl(address, 4 * 1024 * 1024);
    }

    public static final class FullSkin {
        private final BufferedImage image;
        private final boolean slim;
        private final String address;

        FullSkin(BufferedImage image, boolean slim, String address) {
            this.image = image;
            this.slim = slim;
            this.address = address;
        }

        public BufferedImage getImage() { return image; }
        public boolean getSlim() { return slim; }
        public String getAddress() { return address; }
    }

    private static final class Located {
        final BufferedImage image;
        final boolean avatar;
        final boolean slim;
        final String address;

        Located(BufferedImage image, boolean avatar, boolean slim, String address) {
            this.image = image;
            this.avatar = avatar;
            this.slim = slim;
            this.address = address;
        }
    }

    /** Online-list compatibility API: second value indicates an avatar-only result. */
    public kotlin.Pair<BufferedImage, Boolean> find(OnlineListPlayer player, java.util.function.Function<String, byte[]> fetcher) {
        Located located = locate(player, false, fetcher);
        return located != null ? new kotlin.Pair<>(located.image, located.avatar) : null;
    }

    public kotlin.Pair<BufferedImage, Boolean> find(OnlineListPlayer player) {
        return find(player, url -> fetchUrl(url, 4 * 1024 * 1024));
    }

    /** Body previews must skip avatar endpoints instead of painting a face over a whole player. */
    public FullSkin findFullSkin(OnlineListPlayer player, java.util.function.Function<String, byte[]> fetcher) {
        Located located = locate(player, true, fetcher);
        return located != null ? new FullSkin(located.image, located.slim, located.address) : null;
    }

    public FullSkin findFullSkin(OnlineListPlayer player) {
        return findFullSkin(player, url -> fetchUrl(url, 4 * 1024 * 1024));
    }

    private Located locate(OnlineListPlayer player, boolean fullOnly, java.util.function.Function<String, byte[]> fetcher) {
        String name;
        try {
            name = URLEncoder.encode(player.getName(), "UTF-8");
        } catch (Throwable ignored) {
            name = player.getName();
        }
        String uuid = player.getUuid().replace("-", "");
        for (Map<String, String> source : sources) {
            if (closed || Thread.currentThread().isInterrupted()) return null;
            String template = source.get("url");
            if (template == null) continue;
            String endpoint = template.replace("{name}", name).replace("{uuid}", uuid);
            String type = source.get("type") != null ? source.get("type") : "skin";
            boolean directAvatar = "avatar".equals(type) || "crafatar".equals(type);
            if (fullOnly && directAvatar) continue;
            boolean[] slim = {source.get("slim") != null && "true".equalsIgnoreCase(source.get("slim"))};
            byte[] body = fetcher.apply(endpoint);
            if (body == null) continue;
            String texture = resolveTexture(type, body, source, endpoint, slim, fetcher);
            byte[] bytes = (directAvatar || "skin".equals(type)) ? body
                : texture != null ? fetcher.apply(texture) : null;
            BufferedImage decoded = image(bytes);
            if (decoded == null) continue;
            BufferedImage bitmap;
            if (fullOnly) {
                bitmap = normaliseFullSkin(decoded);
                if (bitmap == null) continue;
            } else {
                bitmap = decoded;
            }
            return new Located(bitmap, directAvatar, slim[0], texture != null ? texture : endpoint);
        }
        return null;
    }

    /** 原 KT when(type) 各来源的贴图地址解析。 */
    private String resolveTexture(String type, byte[] body, Map<String, String> source,
                                  String endpoint, boolean[] slim, java.util.function.Function<String, byte[]> fetcher) {
        switch (type) {
            case "avatar": case "skin":
                return null;
            case "csl": {
                try {
                    JSONObject skins = JSON.parseObject(new String(body, StandardCharsets.UTF_8))
                        .getJSONObject("skins");
                    String classic = skins != null ? skins.getString("default") : null;
                    if (classic != null && classic.trim().isEmpty()) classic = null;
                    String hash = classic != null ? classic
                        : skins != null ? skins.getString("slim") : null;
                    slim[0] = classic == null && skins != null && skins.getString("slim") != null
                        && !skins.getString("slim").trim().isEmpty();
                    if (hash == null || hash.trim().isEmpty()) return null;
                    if (hash.startsWith("https://")) return hash;
                    if (hash.matches("[0-9a-fA-F]{32,64}")) {
                        String root = source.get("root") != null ? source.get("root")
                            : endpoint.contains("/csl/")
                                ? endpoint.substring(0, endpoint.indexOf("/csl/")) : endpoint;
                        if (root.endsWith("/")) root = root.substring(0, root.length() - 1);
                        return root + "/textures/" + hash;
                    }
                    return null;
                } catch (Throwable ignored) {
                    return null;
                }
            }
            case "yggdrasil": case "profile": {
                try {
                    JSONObject profile = JSON.parseObject(new String(body, StandardCharsets.UTF_8));
                    JSONArray properties = profile.getJSONArray("properties");
                    if (properties != null) {
                        for (int i = 0; i < properties.size(); i++) {
                            JSONObject p = properties.getJSONObject(i);
                            if ("textures".equals(p.getString("name"))) {
                                slim[0] = textureIsSlim(p.getString("value"));
                                return SkinResolver.textureUrl(p.getString("value"));
                            }
                        }
                        return null;
                    }
                    slim[0] = textureIsSlim(profile.toJSONString());
                    return SkinResolver.textureUrl(profile.toJSONString());
                } catch (Throwable ignored) {
                    return null;
                }
            }
            case "ashcon": {
                try {
                    JSONObject json = JSON.parseObject(new String(body, StandardCharsets.UTF_8));
                    JSONObject textures = json.getJSONObject("textures");
                    slim[0] = textures != null && textures.getBooleanValue("slim");
                    JSONObject skinObject = textures != null ? textures.getJSONObject("skin") : null;
                    String url = skinObject != null ? skinObject.getString("url") : null;
                    if (url == null) {
                        JSONObject skinTop = json.getJSONObject("skin");
                        url = skinTop != null ? skinTop.getString("url") : null;
                    }
                    return url;
                } catch (Throwable ignored) {
                    return null;
                }
            }
            case "ely": case "uniskin": {
                try {
                    JSONObject json = JSON.parseObject(new String(body, StandardCharsets.UTF_8));
                    slim[0] = textureIsSlim(json.toJSONString());
                    JSONObject skin = json.getJSONObject("SKIN");
                    String url = skin != null ? skin.getString("url") : null;
                    if (url == null) {
                        JSONObject textures = json.getJSONObject("textures");
                        JSONObject skinNested = textures != null ? textures.getJSONObject("SKIN") : null;
                        url = skinNested != null ? skinNested.getString("url") : null;
                    }
                    return url;
                } catch (Throwable ignored) {
                    return null;
                }
            }
            case "mojang": {
                try {
                    String id = JSON.parseObject(new String(body, StandardCharsets.UTF_8)).getString("id");
                    if (id == null || id.trim().isEmpty() || !id.matches("[0-9a-fA-F]{32}")) return null;
                    byte[] profileBytes = fetcher.apply(
                        "https://sessionserver.mojang.com/session/minecraft/profile/" + id);
                    if (profileBytes == null) return null;
                    JSONArray properties = JSON.parseObject(new String(profileBytes, StandardCharsets.UTF_8))
                        .getJSONArray("properties");
                    if (properties == null) return null;
                    for (int index = 0; index < properties.size(); index++) {
                        JSONObject property = properties.getJSONObject(index);
                        if ("textures".equals(property.getString("name"))) {
                            slim[0] = textureIsSlim(property.getString("value"));
                            return SkinResolver.textureUrl(property.getString("value"));
                        }
                    }
                    return null;
                } catch (Throwable ignored) {
                    return null;
                }
            }
            default:
                return null;
        }
    }
}
