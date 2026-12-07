package agent.render;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;

/** 内置默认玩家皮肤（原 KT object 语义 1:1）。 */
public final class DefaultPlayerSkinProvider {
    private static final String[] NAMES = {"alex", "ari", "efe", "kai", "makena", "noor", "steve", "sunny", "zuri"};
    private static final int SKIN_COUNT = 18;
    private static final int WIDE_STEVE_INDEX = 15;
    private static final Map<Integer, PlayerSkin> SKINS = new ConcurrentHashMap<>();

    private DefaultPlayerSkinProvider() { }

    public static PlayerSkin defaultSkin(UUID uuid, String bukkitVersion) {
        return skinAt(indexFor(uuid, bukkitVersion));
    }

    public static PlayerSkin defaultSkin(String uuid, String bukkitVersion) {
        return skinAt(indexFor(uuid, bukkitVersion));
    }

    public static PlayerSkin defaultSkin() { return skinAt(WIDE_STEVE_INDEX); }

    public static int indexFor(UUID uuid, String bukkitVersion) {
        if (uuid == null) return WIDE_STEVE_INDEX;
        if (usesLegacyDefaults(bukkitVersion)) {
            return (uuid.hashCode() & 1) == 0 ? WIDE_STEVE_INDEX : 0;
        }
        return Math.floorMod(uuid.hashCode(), SKIN_COUNT);
    }

    public static int indexFor(String uuid, String bukkitVersion) {
        if (uuid == null) return WIDE_STEVE_INDEX;
        if (usesLegacyDefaults(bukkitVersion)) {
            return (uuid.hashCode() & 1) == 0 ? WIDE_STEVE_INDEX : 0;
        }
        return Math.floorMod(uuid.hashCode(), SKIN_COUNT);
    }

    private static boolean usesLegacyDefaults(String version) {
        java.util.regex.Matcher match = java.util.regex.Pattern
            .compile("^1\\.(\\d+)(?:\\.(\\d+))?").matcher(version == null ? "" : version);
        if (!match.find()) return false;
        int minor;
        try { minor = Integer.parseInt(match.group(1)); } catch (Exception e) { return false; }
        int patch = 0;
        if (match.group(2) != null) {
            try { patch = Integer.parseInt(match.group(2)); } catch (Exception ignored) { }
        }
        return minor < 19 || (minor == 19 && patch < 3);
    }

    private static PlayerSkin skinAt(int index) {
        PlayerSkin cached = SKINS.get(index);
        if (cached != null) return cached;
        boolean slim = index < NAMES.length;
        String model = slim ? "slim" : "wide";
        String name = NAMES[index % NAMES.length];
        String resource = "inventory/default-skins/" + model + "/" + name + ".png";
        byte[] bytes;
        try (InputStream input = DefaultPlayerSkinProvider.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) throw new IllegalStateException("缺少默认玩家皮肤: " + resource);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = input.read(buf)) > 0) out.write(buf, 0, n);
            bytes = out.toByteArray();
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("缺少默认玩家皮肤: " + resource, e);
        }
        java.awt.image.BufferedImage image;
        try {
            image = ImageIO.read(new java.io.ByteArrayInputStream(bytes));
        } catch (Exception e) {
            image = null;
        }
        if (image == null) throw new IllegalStateException("默认玩家皮肤无法读取: " + resource);
        StringBuilder digest = new StringBuilder();
        try {
            for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
                digest.append(String.format("%02x", b & 0xff));
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        PlayerSkin skin = new PlayerSkin(image, digest.toString(), "BUNDLED_DEFAULT_" + name, slim);
        SKINS.put(index, skin);
        return skin;
    }
}
