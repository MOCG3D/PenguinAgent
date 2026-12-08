package agent.spigot.manager;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** How this server actually schedules work. Detection is runtime-based, never inferred from plugin.yml（原 KT enum + object）。 */
public enum ServerMode {
    PAPER, FOLIA, HYBRID;

    public static ServerMode parse(String raw) {
        if (raw == null) return null;
        switch (raw.trim().toLowerCase()) {
            case "paper": case "spigot": case "bukkit": case "常规": case "普通": return PAPER;
            case "folia": return FOLIA;
            case "hybrid": case "mixed": case "兼容": case "混合": return HYBRID;
            default: return null;
        }
    }

    /** Scheduler flavour detector（原 KT object ServerModeDetector）。 */
    public static final class ServerModeDetector {
        public static final String REGION_CLASS = "io.papermc.paper.threadedregions.RegionizedServer";

        private ServerModeDetector() { }

        public static ServerMode detect(java.util.function.Predicate<String> classPresent) {
            return classPresent.test(REGION_CLASS) ? ServerMode.FOLIA : ServerMode.PAPER;
        }
    }
}
