package agent.provider;

import java.util.ArrayList;
import java.util.List;

/** Log-friendly, fixed-width HuHoBot wordmark, shared by the server and proxy adapters. */
public final class StartupBanner {
    private static final java.util.Map<Character, String[]> GLYPHS = new java.util.LinkedHashMap<>();
    static {
        GLYPHS.put('H', new String[]{"#   #", "#   #", "#   #", "#####", "#   #", "#   #", "#   #"});
        GLYPHS.put('u', new String[]{"     ", "     ", "#   #", "#   #", "#   #", "#  ##", " ## #"});
        GLYPHS.put('o', new String[]{"     ", "     ", " ### ", "#   #", "#   #", "#   #", " ### "});
        GLYPHS.put('B', new String[]{"#### ", "#   #", "#   #", "#### ", "#   #", "#   #", "#### "});
        GLYPHS.put('t', new String[]{"  #  ", "  #  ", "#####", "  #  ", "  #  ", "  #  ", "   ##"});
    }
    private static final String NAME = "HuHoBot";

    private StartupBanner() { }

    public static List<String> lines(String version, String adapter, boolean reloading) {
        List<String> out = new ArrayList<>();
        String[] rows = new String[7];
        for (int row = 0; row < 7; row++) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < NAME.length(); i++) {
                if (i > 0) sb.append(' ');
                sb.append(GLYPHS.get(NAME.charAt(i))[row]);
            }
            rows[row] = sb.toString().replace('#', '█');
        }
        StringBuilder line = new StringBuilder("+");
        for (int i = 0; i < rows[0].length() + 4; i++) line.append('-');
        line.append('+');
        String action = reloading ? "重载" : "启动";
        out.add(line.toString());
        for (String r : rows) out.add("|  " + r + "  |");
        out.add(line.toString());
        out.add("HuHoBot Penguin v" + version + " · " + adapter + " · " + action);
        return out;
    }
}
