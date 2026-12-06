package agent.state;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 插件运行数据布局：配置文件仍在插件根目录，运行状态、缓存和可恢复数据统一放在 data/。
 * 旧版本根目录文件只在目标不存在时迁移，迁移失败则保留原文件并继续运行。
 */
public final class DataLayout {
    private static final List<String> MOVABLE = Arrays.asList(
        "command-state.ini", "command-state.properties", "permission-groups.yml", "timed-tasks.yml",
        "nicknames.dat", "installed-addons.json", "group-names.dat", "webui-password",
        "server-notify-state.properties", "online-history.json", "release-state.json", "tts-cache", "tts-voices",
        "sensitive-words", "groups", "inventory", "fonts", "modules", "engines", "logs", "backups", "Markdown", "translations", "storage.db", "storage.db-wal", "storage.db-shm", "Q&A.txt", "Q&A.txt.new",
        "bindings.json", "bindings.yml", "player-bindings.json", "pending-bindings.json", "bind-codes.json",
        "bot-state.json", "group-dirs.json", "whitelist-commands.yml", "addon-registry.json",
        "avatar-cache", "skin-cache", "chat-log.dat", "chatlog", "panel-state.json", "menu-state.json"
    );
    private static final List<String> ADDON_DATA = Arrays.asList("config", "data", "files");

    private DataLayout() { }

    public static File directory(File configDirectory) {
        return configDirectory == null ? null : new File(configDirectory, "data");
    }

    public static void migrate(File configDirectory) {
        migrate(configDirectory, s -> { });
    }

    public static void migrate(File configDirectory, java.util.function.Consumer<String> log) {
        if (configDirectory == null) return;
        File root = configDirectory;
        File data = directory(root);
        if (data == null) return;
        if (!data.exists()) data.mkdirs();
        boolean databaseConflict = new File(root, "storage.db").exists() && new File(data, "storage.db").exists();
        List<String[]> moves = new ArrayList<>();
        for (String m : MOVABLE) moves.add(new String[]{m, m});
        for (String a : ADDON_DATA) moves.add(new String[]{"addons/" + a, "addons/" + a});
        for (String[] pair : moves) {
            String oldName = pair[0];
            String targetName = pair[1];
            if (databaseConflict && (oldName.equals("storage.db-wal") || oldName.equals("storage.db-shm"))) continue;
            File old = new File(root, oldName);
            File target = new File(data, targetName);
            if (!old.exists()) continue;
            if (!target.exists()) {
                try {
                    File parent = target.getParentFile();
                    if (parent != null) parent.mkdirs();
                    Files.move(old.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
                    log.accept("已将旧数据迁移到 data/" + targetName);
                    continue;
                } catch (Exception ignored) {
                    // Filesystems without atomic directory renames fall through to safe per-file migration.
                }
            }
            if (old.isDirectory() && target.isDirectory()) {
                mergeDirectoryWithoutOverwrite(old, target, log);
            } else if (target.exists()) {
                // Never overwrite a newer file in data/. Keep the legacy copy for manual recovery.
                log.accept("data/" + targetName + " 已存在；旧文件 " + oldName + " 保留为备份，未覆盖任何一方");
            } else {
                try {
                    File parent = target.getParentFile();
                    if (parent != null) parent.mkdirs();
                    Files.move(old.toPath(), target.toPath());
                    log.accept("已将旧数据迁移到 data/" + targetName);
                } catch (Exception error) {
                    log.accept("数据迁移失败，保留原路径 " + oldName + "：" + error.getMessage());
                }
            }
        }
        migrateLooseAddons(root, log);
    }

    /**
     * 极老版本（1.14~1.20 时代）的扩展是 addons/ 根上直接放 main.js / xxx.lua 单文件；
     * 现在只认目录插件。这里自动把它们逐个搬进同名目录并生成 metadata.yaml，
     * 老扩展零改动即可被 1.24 加载。
     */
    private static void migrateLooseAddons(File root, java.util.function.Consumer<String> log) {
        File addons = new File(root, "addons");
        File[] files = addons.listFiles();
        if (!addons.isDirectory() || files == null) return;
        for (File file : files) {
            if (file.isDirectory()) continue;
            String name = file.getName();
            if (name.endsWith(".metadata.yaml") || name.equals("metadata.yaml")) continue;
            String ext = null;
            for (String e : new String[]{".js", ".lua", ".py", ".java"}) {
                if (name.toLowerCase().endsWith(e)) { ext = e; break; }
            }
            if (ext == null) continue;
            String base = name.substring(0, name.length() - ext.length());
            if (base.trim().isEmpty()) return;
            File dir = new File(addons, base);
            if (dir.exists()) {
                log.accept("扩展 " + name + " 无法自动目录化：addons/" + base + "/ 已存在，请手动整理");
                continue;
            }
            try {
                dir.mkdirs();
                Files.move(file.toPath(), new File(dir, "main" + ext).toPath(), StandardCopyOption.ATOMIC_MOVE);
                File metadata = new File(dir, "metadata.yaml");
                if (!metadata.exists()) {
                    String safe = base.replaceAll("[^A-Za-z0-9_-]", "_");
                    Files.write(metadata.toPath(), ("name: " + safe + "\nversion: '1.0.0'\nauthor: 'migrated'\n"
                        + "description: '由旧版单文件扩展自动迁移'\nentry: main" + ext + "\n").getBytes("UTF-8"));
                }
                log.accept("旧版单文件扩展 " + name + " 已自动迁移为目录插件 addons/" + base + "/");
            } catch (Exception e) {
                log.accept("迁移扩展 " + name + " 失败，原文件保留：" + e.getMessage());
            }
        }
    }

    private static void mergeDirectoryWithoutOverwrite(File old, File target, java.util.function.Consumer<String> log) {
        List<File> stack = new ArrayList<>();
        stack.add(old);
        while (!stack.isEmpty()) {
            File current = stack.remove(stack.size() - 1);
            File[] children = current.listFiles();
            if (children == null) continue;
            for (File child : children) {
                try {
                    if (Files.isSymbolicLink(child.toPath())) {
                        log.accept("保留旧数据符号链接，未递归迁移：" + child.getPath());
                        continue;
                    }
                    java.nio.file.Path relative = old.toPath().relativize(child.toPath());
                    java.nio.file.Path destination = target.toPath().resolve(relative);
                    if (child.isDirectory()) {
                        try {
                            Files.createDirectories(destination);
                            stack.add(child);
                        } catch (Exception e) {
                            log.accept("目录冲突，保留旧数据：" + child.getPath());
                        }
                    } else if (!Files.exists(destination)) {
                        try {
                            Files.createDirectories(destination.getParent());
                            Files.move(child.toPath(), destination, StandardCopyOption.ATOMIC_MOVE);
                        } catch (Exception e) {
                            log.accept("迁移数据文件失败，旧文件保留：" + child.getPath() + " (" + e.getMessage() + ")");
                        }
                    } else {
                        log.accept("发现同名数据，未覆盖：" + destination);
                    }
                } catch (Exception ignored) { }
            }
        }
    }
}
