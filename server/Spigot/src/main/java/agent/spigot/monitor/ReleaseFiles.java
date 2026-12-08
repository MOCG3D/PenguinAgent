package agent.spigot.monitor;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;
import org.bukkit.configuration.file.YamlConfiguration;

/** Match the real installed JAR, not Paper's remapped classloader cache. Ambiguity fails closed（原 KT object）。 */
public final class ReleaseFiles {
    private ReleaseFiles() { }

    public static File installedJar(File folder, String pluginName, String currentVersion) {
        List<File> matches = new ArrayList<>();
        File[] files = folder.listFiles(f -> f.isFile() && f.getName().toLowerCase().endsWith(".jar"));
        if (files == null) return null;
        for (File file : files) {
            boolean match = false;
            JarFile jar = null;
            try {
                jar = new JarFile(file);
                JarFile jarRef = jar;
                java.util.jar.JarEntry entry = jarRef.getJarEntry("plugin.yml");
                if (entry != null && entry.getSize() <= 65536) {
                    String text = new String(jarRef.getInputStream(entry).readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
                    YamlConfiguration config = new YamlConfiguration();
                    config.loadFromString(text);
                    match = pluginName.equals(config.getString("name"))
                        && currentVersion.equals(config.getString("version"));
                }
            } catch (Exception ignored) {
                match = false;
            } finally {
                try { if (jar != null) jar.close(); } catch (Exception ignored) { }
            }
            if (match) matches.add(file);
        }
        return matches.size() == 1 ? matches.get(0) : null;
    }
}
