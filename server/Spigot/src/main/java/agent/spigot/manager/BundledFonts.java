package agent.spigot.manager;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.tukaani.xz.XZInputStream;

/** Packed resources decode to the original sfnt bytes. No temporary plugin file, disk cache or network（原 KT object）。 */
public final class BundledFonts {
    private static final Map<String, Integer> PACKED = new LinkedHashMap<>();

    static {
        PACKED.put("HuHoCJK.otf", 8785260);
        PACKED.put("HuHoSans.ttf", 374792);
        PACKED.put("HuHoSymbolsWide.ttf", 677104);
        PACKED.put("HuHoEmoji.ttf", 863164);
    }

    public static final List<String> NAMES;

    static {
        List<String> names = new ArrayList<>(PACKED.keySet());
        names.add("HuHoSymbols.ttf");
        NAMES = Collections.unmodifiableList(names);
    }

    private BundledFonts() { }

    public static List<String> getNames() { return NAMES; }

    public static InputStream open(String name) {
        Integer length = PACKED.get(name);
        if (length == null) {
            return "HuHoSymbols.ttf".equals(name)
                ? BundledFonts.class.getResourceAsStream("/fonts/" + name) : null;
        }
        InputStream resource = BundledFonts.class.getResourceAsStream("/fonts/" + name + ".xz");
        if (resource == null) return null;
        byte[] bytes = new byte[length];
        try (DataInputStream stream = new DataInputStream(new XZInputStream(resource, 8192))) {
            stream.readFully(bytes);
            // Read through the stream footer/CRC and reject unexpected trailing decompressed data.
            if (stream.read() != -1) throw new IOException("Unexpected bundled font size: " + name);
        } catch (IOException e) {
            return null;
        }
        return new ByteArrayInputStream(bytes);
    }
}
