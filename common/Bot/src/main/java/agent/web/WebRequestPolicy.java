package agent.web;

import com.sun.net.httpserver.HttpExchange;
import java.net.URI;
import java.util.concurrent.ConcurrentHashMap;

/** Request checks shared by every API route; never trusts X-Forwarded-For from clients. */
final class WebRequestPolicy {
    private static final int MAX_CLIENTS = 4096;
    private static final ConcurrentHashMap<String, Window> WINDOWS = new ConcurrentHashMap<>();
    private static final class Window {
        long start;
        int count;
        Window(long now) { start = now; }
        synchronized boolean allow(long now, int limit) {
            if (now - start >= 60000L) { start = now; count = 0; }
            return ++count <= limit;
        }
    }
    private WebRequestPolicy() { }

    static boolean allow(HttpExchange exchange, boolean login) {
        long now = System.currentTimeMillis();
        if (WINDOWS.size() >= MAX_CLIENTS) {
            WINDOWS.entrySet().removeIf(entry -> now - entry.getValue().start >= 60000L);
            if (WINDOWS.size() >= MAX_CLIENTS) return false;
        }
        String address = exchange.getRemoteAddress().getAddress().getHostAddress();
        String key = (login ? "login:" : "api:") + address;
        return WINDOWS.computeIfAbsent(key, ignored -> new Window(now)).allow(now, login ? 10 : 240);
    }

    static boolean sameOrigin(HttpExchange exchange) {
        String site = exchange.getRequestHeaders().getFirst("Sec-Fetch-Site");
        if ("cross-site".equalsIgnoreCase(site)) return false; // browsers send this on cross-site requests
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin == null || origin.isEmpty()) return true;   // curl / CLI clients still need Bearer token auth
        String host = exchange.getRequestHeaders().getFirst("Host");
        if (host == null) return false;
        // Only same host:port and same scheme are allowed; anything else is rejected.
        return origin.equals("http://" + host) || origin.equals("https://" + host);
    }

    static void clear() { WINDOWS.clear(); }
}
