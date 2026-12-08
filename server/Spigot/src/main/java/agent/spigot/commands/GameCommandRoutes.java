package agent.spigot.commands;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Immutable list of paths the server actually routes to HuHoBot.
 * No alias is advertised speculatively（原 KT data class）。
 */
public final class GameCommandRoutes {
    public final String root;
    public final Set<String> handover;

    public GameCommandRoutes(String root, Set<String> handover) {
        this.root = root == null || root.isEmpty() ? "huhobot" : root;
        this.handover = handover == null ? Collections.emptySet() : handover;
    }

    public GameCommandRoutes() {
        this("huhobot", Collections.emptySet());
    }

    public String path(String command) {
        if ("huhobot".equals(command) || "hb".equals(command)) return "/" + root;
        if (handover.contains(command)) return "/" + root + " " + command;
        return "/" + command;
    }

    public static final java.util.List<String> MOVABLE = Arrays.asList("at", "send", "qqbind");

    public static GameCommandRoutes resolve(java.util.function.Predicate<String> ownsShort, String fallback) {
        String root = ownsShort.test("huhobot") ? "huhobot" : fallback;
        Set<String> handover = new HashSet<>();
        for (String command : MOVABLE) {
            if (!ownsShort.test(command)) handover.add(command);
        }
        return new GameCommandRoutes(root, handover);
    }
}
