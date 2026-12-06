package agent.ai;

import java.net.InetSocketAddress;
import java.net.Proxy;

/** 全局网络代理（AI 请求 / 搜索 / 更新检查可共用）。 */
public final class ProxySupport {
    private static volatile Proxy proxy = Proxy.NO_PROXY;

    private ProxySupport() { }

    public static void configure(boolean enabled, String type, String host, int port) {
        if (!enabled || host == null || host.trim().isEmpty() || port < 1 || port > 65535) {
            proxy = Proxy.NO_PROXY;
        } else {
            String t = type == null ? "" : type.trim().toLowerCase();
            proxy = "socks".equals(t) || "socks5".equals(t)
                ? new Proxy(Proxy.Type.SOCKS, new InetSocketAddress(host, port))
                : new Proxy(Proxy.Type.HTTP, new InetSocketAddress(host, port));
        }
    }

    public static Proxy currentProxy() { return proxy; }

    public static boolean isConfigured() { return proxy != Proxy.NO_PROXY; }
}
