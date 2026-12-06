package agent.update;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** 固定 GitHub 加速路由：主站始终排首位，不把任意第三方 URL 转发给代理。 */
public final class FetchRoutes {
    private FetchRoutes() { }

    public static List<String> candidates(String address) {
        URI uri = null;
        try {
            uri = new URI(address);
        } catch (Throwable ignored) { }
        if (uri == null || !"https".equals(uri.getScheme()) || uri.getUserInfo() != null) {
            return single(address);
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        String host = uri.getHost();
        if ("raw.githubusercontent.com".equals(host)) {
            String path = uri.getPath();
            if (path.startsWith("/")) path = path.substring(1);
            String[] parts = path.split("/");
            if (parts.length < 4) return single(address);
            StringBuilder tail = new StringBuilder();
            for (int i = 3; i < parts.length; i++) {
                if (i > 3) tail.append('/');
                tail.append(parts[i]);
            }
            String cdn = "https://cdn.jsdelivr.net/gh/" + parts[0] + "/" + parts[1] + "@" + parts[2] + "/" + tail;
            out.add(address);
            out.add(cdn);
            out.add("https://gh-proxy.org/" + address);
            out.add("https://ghfast.top/" + address);
        } else if ("github.com".equals(host) || "api.github.com".equals(host)) {
            out.add(address);
            out.add("https://gh-proxy.org/" + address);
            out.add("https://ghfast.top/" + address);
        } else {
            out.add(address);
        }
        return new ArrayList<>(out);
    }

    private static List<String> single(String address) {
        List<String> out = new ArrayList<>();
        out.add(address);
        return out;
    }

    public static boolean releaseAsset(String address) {
        try {
            URI u = new URI(address);
            return "https".equals(u.getScheme()) && u.getUserInfo() == null
                && "github.com".equals(u.getHost())
                && u.getPath().startsWith("/HuHoBot/PenguinAgent/releases/download/")
                && !u.getPath().contains("..");
        } catch (Throwable t) {
            return false;
        }
    }
}
