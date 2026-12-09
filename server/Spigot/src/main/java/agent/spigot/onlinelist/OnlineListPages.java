package agent.spigot.onlinelist;

import agent.text.McTextParser;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** 管理员/称号玩家优先；每一层都按名字首字母、完整名称稳定排序（原 KT object）。 */
public final class OnlineListPages {
    private OnlineListPages() { }

    public static boolean hasTitle(OnlineListPlayer player) {
        return !McTextParser.plainText(player.prefix).trim().isEmpty();
    }

    public static boolean hasSuffix(OnlineListPlayer player) {
        return !McTextParser.plainText(player.suffix).trim().isEmpty();
    }

    /** Eight explicit tiers: the six requested categories, plus suffix-only after each no-title tier. */
    public static int priorityTier(OnlineListPlayer player) {
        boolean title = hasTitle(player);
        boolean suffix = hasSuffix(player);
        int local = title && suffix ? 0 : title ? 1 : !suffix ? 2 : 3;
        return (player.administrator ? 0 : 4) + local;
    }

    public static char initialKey(String name) {
        if (name == null || name.trim().isEmpty()) return '￿';
        return Character.toLowerCase(name.trim().charAt(0));
    }

    public static Comparator<OnlineListPlayer> comparator() {
        return Comparator
            .comparingInt(OnlineListPages::priorityTier)
            .thenComparing(player -> String.valueOf(initialKey(player.name)))
            .thenComparing(player -> player.name.trim().toLowerCase(Locale.ROOT))
            .thenComparing(player -> player.uuid);
    }

    public static List<OnlineListPlayer> sorted(List<OnlineListPlayer> players) {
        List<OnlineListPlayer> out = new ArrayList<>(players);
        out.sort(comparator());
        return out;
    }

    public static int totalPages(int playerCount, int pageSize) {
        int count = Math.max(playerCount, 0);
        int size = Math.max(pageSize, 1);
        return Math.max(1, (count + size - 1) / size);
    }

    public static ServerSnapshot page(ServerSnapshot complete, int requestedPage, int pageSize) {
        int size = Math.max(pageSize, 1);
        int pages = totalPages(complete.players.size(), size);
        if (requestedPage < 1 || requestedPage > pages) {
            throw new IllegalArgumentException("页码超出范围: " + requestedPage);
        }
        int from = Math.min((requestedPage - 1) * size, complete.players.size());
        int to = Math.min(from + size, complete.players.size());
        return complete.withPage(new ArrayList<>(complete.players.subList(from, to)), requestedPage, pages);
    }
}
