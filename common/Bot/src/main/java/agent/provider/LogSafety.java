package agent.provider;

import java.util.regex.Pattern;

/** Best-effort redaction of common credentials in SDK diagnostics; never log raw config objects. */
public final class LogSafety {
    private static final Pattern VALUE = Pattern.compile(
        "(?i)([\"']?(?:access[_-]?token|refresh[_-]?token|authorization|api[_-]?key|app[_-]?secret|secret|password)[\"']?\\s*[:=]\\s*[\"']?)([^\"'\\s,}&]+)");
    private static final Pattern BEARER = Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9._~+/-]+");

    private LogSafety() { }

    public static String clean(String text) {
        String auth = BEARER.matcher(text).replaceAll("$1[REDACTED]");
        return VALUE.matcher(auth).replaceAll("$1[REDACTED]");
    }
}
