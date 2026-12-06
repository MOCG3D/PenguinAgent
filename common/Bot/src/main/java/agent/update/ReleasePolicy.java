package agent.update;

import java.util.regex.Pattern;

/** 严格数字版本与 prerelease 比较；1.23 等同于 1.23.0，绝不隐式降级。 */
public final class ReleasePolicy {
    private static final Pattern PATTERN = Pattern.compile(
        "^v?(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)(?:\\.(0|[1-9][0-9]*))?(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?$");

    private ReleasePolicy() { }

    /** 返回 null 表示任一版本不符合严格形态。 */
    public static Integer compare(String a, String b) {
        java.util.regex.Matcher x = PATTERN.matcher(a.trim());
        if (!x.matches()) return null;
        java.util.regex.Matcher y = PATTERN.matcher(b.trim());
        if (!y.matches()) return null;
        for (int i = 1; i <= 3; i++) {
            long l = parseGroupOrZero(x.group(i));
            if (l < 0) return null;
            long r = parseGroupOrZero(y.group(i));
            if (r < 0) return null;
            if (l != r) return Long.compare(l, r);
        }
        String p = x.group(4);
        String q = y.group(4);
        if (p == null) p = "";
        if (q == null) q = "";
        if (p.equals(q)) return 0;
        if (p.isEmpty()) return 1;
        if (q.isEmpty()) return -1;
        String[] ps = p.split("\\.");
        String[] qs = q.split("\\.");
        for (int i = 0; i < Math.min(ps.length, qs.length); i++) {
            String u = ps[i];
            String v = qs[i];
            if (u.equals(v)) continue;
            Long un = tryLong(u);
            Long vn = tryLong(v);
            if (un != null && vn != null) return Long.compare(un, vn);
            if (un != null) return -1;
            if (vn != null) return 1;
            return u.compareTo(v);
        }
        return Integer.compare(ps.length, qs.length);
    }

    private static long parseGroupOrZero(String g) {
        if (g == null || g.isEmpty()) return 0;
        Long v = tryLong(g);
        return v != null ? v : -1;
    }

    private static Long tryLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static boolean needs(String current, String minimum, String target) {
        Integer curMin = compare(current, minimum);
        if (curMin == null || curMin >= 0) return false;
        Integer tgtMin = compare(target, minimum);
        if (tgtMin == null || tgtMin < 0) return false;
        Integer tgtCur = compare(target, current);
        return tgtCur != null && tgtCur > 0;
    }
}
