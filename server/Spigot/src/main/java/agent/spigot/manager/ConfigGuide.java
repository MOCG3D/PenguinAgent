package agent.spigot.manager;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Properties;

/** Inactive examples; a digest records what we generated, not merely an editable heading. */
public final class ConfigGuide {
    private static final String[] GUIDE_FILES = {
        "README.txt", "permission-groups.example.yml", "timed-tasks.example.yml",
        "metadata.example.yaml", "addons-README.txt", "addons-js.example",
        "addons-lua.example", "addons-java.example", "sensitive-words.example.txt"
    };

    private ConfigGuide() { }

    public static void ensure(File dataFolder) {
        File root = dataFolder.getParentFile() != null ? dataFolder.getParentFile() : dataFolder;
        File manifest = new File(dataFolder, "guide/generated-files.properties");
        if (!inside(root, manifest)) return;
        Properties generated = new Properties();
        if (manifest.isFile() && manifest.length() < 65536L) {
            try (InputStream in = Files.newInputStream(manifest.toPath())) {
                generated.load(in);
            } catch (Exception ignored) { }
        }
        Properties before = new Properties();
        before.putAll(generated);
        install(root, new File(dataFolder, "Q&A.md"), "/Q&A.md", generated);
        install(root, new File(dataFolder, "Q&A.txt"), "/Q&A.txt", generated);
        for (String name : GUIDE_FILES) {
            install(root, new File(dataFolder, "guide/" + name), "/guide/" + name, generated);
        }
        if (dataFolder.getParentFile() != null) {
            install(root, new File(root, "addons/README.txt"), "/guide/addons-README.txt", generated);
        }
        if (!before.equals(generated) || !manifest.isFile()) {
            File parent = manifest.getParentFile();
            if (parent != null) parent.mkdirs();
            try (var out = Files.newOutputStream(manifest.toPath())) {
                generated.store(out, "Generated guide digests only; no configuration or user content");
            } catch (Exception ignored) { }
        }
    }

    private static void install(File root, File file, String resource, Properties generated) {
        if (!inside(root, file)) return;
        String text;
        try (InputStream in = ConfigGuide.class.getResourceAsStream(resource)) {
            if (in == null) return;
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return;
        }
        String relative = root.toPath().relativize(file.toPath()).toString().replace('\\', '/');
        String currentDigest = digest(text);
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        if (!file.exists()) {
            try {
                Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
                generated.setProperty(relative, currentDigest);
            } catch (Exception ignored) { }
            return;
        }
        if (!file.isFile()) return;
        String old;
        try {
            old = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (Exception ignored) {
            return;
        }
        if (old.equals(text)) {
            generated.setProperty(relative, currentDigest);
            return;
        }
        if (digest(old).equals(generated.getProperty(relative))) {
            try {
                Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
                generated.setProperty(relative, currentDigest);
            } catch (Exception ignored) { }
        } else {
            // An unknown or modified copy belongs to the owner, even with our original heading.
            File next = new File(file.getParentFile(), file.getName() + ".new");
            if (inside(root, next)) {
                try {
                    Files.write(next.toPath(), text.getBytes(StandardCharsets.UTF_8));
                } catch (Exception ignored) { }
            }
        }
    }

    private static boolean inside(File root, File file) {
        try {
            return file.getCanonicalPath().startsWith(root.getCanonicalPath() + File.separator);
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String digest(String text) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : bytes) sb.append(String.format("%02x", b & 255));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }
}
