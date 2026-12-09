package agent.spigot.onlinelist;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Calendar;
import java.util.concurrent.ConcurrentHashMap;

/** One download per skin per day; deleting the directory forces an immediate refresh. */
public final class SkinDiskCache {
    private static volatile File directory;
    private static final ConcurrentHashMap<String, Long> FAILED = new ConcurrentHashMap<>();

    private SkinDiskCache() { }

    public static void configure(File dataFolder) {
        // 缓存统一放 data/skin-cache；旧版把 skin-cache 放在插件主目录，这里自动迁移后删除旧目录
        File data = dataFolder != null ? new File(new File(dataFolder, "data"), "skin-cache") : null;
        if (data != null) data.mkdirs();
        File legacy = dataFolder != null ? new File(dataFolder, "skin-cache") : null;
        if (legacy != null && legacy.isDirectory() && data != null) {
            try {
                File[] files = legacy.listFiles();
                if (files != null) {
                    for (File file : files) {
                        File target = new File(data, file.getName());
                        if (!target.exists()) {
                            Files.move(file.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                        }
                    }
                }
                deleteRecursively(legacy);
            } catch (Exception ignored) { }
        }
        directory = data;
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        file.delete();
    }

    private static String key(String url) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(url.getBytes());
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) sb.append(String.format("%02x", b & 255));
            return sb.toString();
        } catch (Exception e) {
            return "fallback";
        }
    }

    private static boolean sameDay(File file) {
        Calendar a = Calendar.getInstance();
        a.setTimeInMillis(file.lastModified());
        Calendar b = Calendar.getInstance();
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
            && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }

    public static byte[] get(String url) {
        File dir = directory;
        if (dir == null) return null;
        Long failedAt = FAILED.get(url);
        if (failedAt != null && System.currentTimeMillis() - failedAt < 60_000L) return null;
        File file = new File(dir, key(url) + ".bin");
        if (!file.isFile() || file.length() > 4L * 1024 * 1024) return null;
        if (!sameDay(file)) return null;
        try {
            return Files.readAllBytes(file.toPath());
        } catch (Exception ignored) {
            return null;
        }
    }

    public static void put(String url, byte[] bytes) {
        File dir = directory;
        if (dir == null) return;
        if (bytes == null || bytes.length == 0 || bytes.length > 4 * 1024 * 1024) return;
        try {
            File target = new File(dir, key(url) + ".bin");
            File temp = new File(dir, target.getName() + ".tmp");
            Files.write(temp.toPath(), bytes);
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            target.setLastModified(System.currentTimeMillis());
            // Keep the cache bounded: drop entries older than a week.
            long cutoff = System.currentTimeMillis() - 7L * 24 * 3600 * 1000;
            File[] files = dir.listFiles();
            if (files != null) {
                for (File file : files) {
                    if (file.isFile() && file.lastModified() < cutoff) file.delete();
                }
            }
        } catch (Exception ignored) {
            FAILED.put(url, System.currentTimeMillis());
        }
    }
}
