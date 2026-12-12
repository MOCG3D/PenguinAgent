package agent.migration;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import kotlin.Pair;
import kotlin.jvm.functions.Function1;

/**
 * 分支迁移：把其它发行版/分支的配置平滑迁入本分支（Java 手写版，原 KT object 语义 1:1）。
 * 三条铁律：只读复制；URL 矫正；branch.id 幂等标记。
 */
public final class BranchMigration {
    public static final String CURRENT_BRANCH = "agent";
    public static final String BACKUP_DIR = "migration-backup";

    /** 已知旧发行版默认地址表。 */
    public static final Map<String, Set<String>> KNOWN_FOREIGN_URL_DEFAULTS;
    /** 本分支各 URL 字段的出厂默认值。 */
    public static final Map<String, String> AGENT_URL_DEFAULTS;
    /** 旧发行版特征档案。 */
    public static final List<SourceProfile> PROFILES;

    /** 平台注入的 YAML 读取器：文件 → 扁平化 key → 值。 */
    private static volatile Function1<File, Map<String, String>> flatYamlLoader;

    static {
        Map<String, Set<String>> foreign = new LinkedHashMap<>();
        foreign.put("motd.api", new LinkedHashSet<>(Arrays.asList(
            "https://motdbe.blackbe.work/status_img/java?host={server_ip}:{server_port}",
            "https://motdbe.blackbe.work/status_img?host={server_ip}:{server_port}")));
        foreign.put("connect.url", new LinkedHashSet<>(Arrays.asList(
            "native", "ws://127.0.0.1:12345")));
        KNOWN_FOREIGN_URL_DEFAULTS = foreign;
        Map<String, String> agentDefaults = new LinkedHashMap<>();
        agentDefaults.put("motd.api", "https://motd.minebbs.com/api/status?ip={ip}&stype=auto");
        AGENT_URL_DEFAULTS = agentDefaults;
        List<SourceProfile> profiles = new ArrayList<>();
        profiles.add(new SourceProfile("official-spigot-adapter",
            new LinkedHashSet<>(Arrays.asList("HuHoBot")),
            new LinkedHashSet<>(Arrays.asList("config.yml", "config_old.yml"))));
        profiles.add(new SourceProfile("official-architectury-adapter",
            new LinkedHashSet<>(Arrays.asList("huhobot")),
            new LinkedHashSet<>(Arrays.asList("config.yml"))));
        profiles.add(new SourceProfile("official-pocketmine-adapter",
            new LinkedHashSet<>(Arrays.asList("HuHoBot")),
            new LinkedHashSet<>(Arrays.asList("config.yml"))));
        // 本插件主干/旧版本：目录就是本目录，但 config 无 branch.id
        profiles.add(new SourceProfile("agent-legacy",
            new LinkedHashSet<>(Arrays.asList("HuHoBotPenguin")),
            new LinkedHashSet<>(Arrays.asList("config.yml"))));
        PROFILES = profiles;
    }

    private BranchMigration() { }

    public static void setFlatYamlLoader(Function1<File, Map<String, String>> loader) {
        flatYamlLoader = loader;
    }

    public static Function1<File, Map<String, String>> getFlatYamlLoader() {
        return flatYamlLoader;
    }

    /** 发行版特征档案（原 KT data class）。 */
    public static final class SourceProfile {
        public final String id;
        public final Set<String> dirs;
        public final Set<String> configs;

        public SourceProfile(String id, Set<String> dirs, Set<String> configs) {
            this.id = id;
            this.dirs = dirs;
            this.configs = configs;
        }

        public String getId() { return id; }
        public Set<String> getDirs() { return dirs; }
        public Set<String> getConfigs() { return configs; }
    }

    /** 执行迁移检测与迁移，返回是否发生了迁移。 */
    public static boolean run(File dataFolder, File configFile, Function1<String, kotlin.Unit> log) {
        String existing = readFile(configFile);
        Pattern branchId = Pattern.compile("(?m)^\\s*id:\\s*['\"]?" + CURRENT_BRANCH);
        if (existing.contains("branch:") && branchId.matcher(existing).find()) {
            return false;
        }
        Pair<SourceProfile, File> detected = detectSource(dataFolder, existing);
        if (detected == null) {
            // 全新安装：只写分支标记
            if (!existing.isEmpty() && !existing.contains("branch:")) {
                writeBranchMarker(configFile, "fresh-install", log);
            }
            return false;
        }
        SourceProfile migratedFrom = detected.getFirst();
        File sourceDir = detected.getSecond();

        File backupDir = new File(dataFolder, BACKUP_DIR + "/" + System.currentTimeMillis());
        try {
            copyRecursively(sourceDir, new File(backupDir, sourceDir.getName()));
        } catch (IOException error) {
            log.invoke("分支迁移备份失败，未修改配置或写入迁移标记：" + error.getClass().getSimpleName());
            return false;
        }
        log.invoke("已备份旧发行版文件（只读复制，跳过历史备份及符号链接）: " + sourceDir.getName());

        int applied = migrateValues(migratedFrom, sourceDir, configFile, log);
        correctUrls(configFile, log);
        writeBranchMarker(configFile, migratedFrom.id, log);
        log.invoke("分支迁移完成：来自 " + migratedFrom.id + "，共迁入 " + applied
            + " 项；原文件备份于 " + backupDir.getName());
        if (migratedFrom.id.startsWith("official")) {
            log.invoke("提示：旧发行版的 QQ 绑定关系保存在其中心服务器上，本分支为本地绑定，请在 WebUI 重新扫码授权后重新绑定玩家。");
        }
        return true;
    }

    /** 识别数据目录旁的旧发行版；返回 (特征档案, 其数据目录)。 */
    public static Pair<SourceProfile, File> detectSource(File dataFolder, String existingConfig) {
        File parent = dataFolder.getParentFile();
        if (parent == null) return null;
        // 优先级：官方适配器目录 > 本目录旧版（无 branch 标记）
        for (SourceProfile profile : PROFILES) {
            if ("agent-legacy".equals(profile.id)) continue;
            for (String dirName : profile.dirs) {
                File dir = new File(parent, dirName);
                if (!dir.isDirectory() || dir.getAbsolutePath().equals(dataFolder.getAbsolutePath())) continue;
                boolean hasConfig = false;
                for (String cfg : profile.configs) {
                    if (new File(dir, cfg).exists()) { hasConfig = true; break; }
                }
                if (hasConfig) return new Pair<>(profile, dir);
            }
        }
        // 本目录旧版本：有配置但无 branch 标记，且含旧字段特征
        if (!existingConfig.isEmpty() && !existingConfig.contains("branch:")
            && (existingConfig.contains("agent.memory-graph") || existingConfig.contains("chat-format"))) {
            return new Pair<>(PROFILES.get(PROFILES.size() - 1), dataFolder);
        }
        return null;
    }

    /** 值映射：官方/旧版字段 → 本分支字段。 */
    private static int migrateValues(SourceProfile profile, File sourceDir, File configFile,
                                     Function1<String, kotlin.Unit> log) {
        Function1<File, Map<String, String>> loader = flatYamlLoader;
        if (loader == null) return 0;
        int[] applied = { 0 };
        JSONObject patch = new JSONObject();
        for (String cfgPath : profile.configs) {
            File f = new File(sourceDir, cfgPath);
            if (!f.exists()) continue;
            Map<String, String> flat;
            try {
                flat = loader.invoke(f);
            } catch (Throwable ignored) {
                continue;
            }
            if (flat == null) continue;
            String chatFromGame = flat.get("chatFormat.from_game");
            if (chatFromGame != null) put(patch, applied, "chat-format.from-game", chatFromGame);
            String chatFromGroup = flat.get("chatFormat.from_group");
            if (chatFromGroup != null) put(patch, applied, "chat-format.from-group", chatFromGroup);
            String postChat = flat.get("chatFormat.post_chat");
            if (postChat != null) put(patch, applied, "chat-format.post-chat", parseBoolean(postChat));
            String postPrefix = flat.get("chatFormat.post_prefix");
            if (postPrefix != null && !postPrefix.trim().isEmpty()) {
                put(patch, applied, "chat-format.start-with", postPrefix);
            }
            String motdApi = flat.get("motd.api");
            if (motdApi != null) put(patch, applied, "motd.api", motdApi);
            String motdIp = flat.get("motd.server_ip");
            if (motdIp != null) put(patch, applied, "motd.server-ip", motdIp);
            String motdPort = flat.get("motd.server_port");
            Integer port = null;
            try { port = Integer.parseInt(motdPort); } catch (Exception ignored) { }
            if (port != null) put(patch, applied, "motd.server-port", port);
            String motdText = flat.get("motd.text");
            if (motdText != null && !motdText.trim().isEmpty()) put(patch, applied, "motd.text", motdText);
            String postImg = flat.get("motd.post_img");
            if (postImg != null) put(patch, applied, "motd.post-img", parseBoolean(postImg));
            String onlineList = flat.get("motd.output_online_list");
            if (onlineList != null) put(patch, applied, "motd.output-online-list", parseBoolean(onlineList));
            String wlAdd = flat.get("whiteList.add");
            if (wlAdd != null) put(patch, applied, "binding.whitelist.add-command", wlAdd);
            String wlDel = flat.get("whiteList.del");
            if (wlDel != null) put(patch, applied, "binding.whitelist.remove-command", wlDel);
            String joinEnable = flat.get("postEvent.onJoin.enable");
            if (joinEnable != null) put(patch, applied, "player-events.join.enabled", parseBoolean(joinEnable));
            String joinFormat = flat.get("postEvent.onJoin.formatString");
            if (joinFormat != null && !joinFormat.trim().isEmpty()) {
                put(patch, applied, "player-events.join.format", joinFormat);
            }
            String quitEnable = flat.get("postEvent.onLeft.enable");
            if (quitEnable != null) put(patch, applied, "player-events.quit.enabled", parseBoolean(quitEnable));
            String quitFormat = flat.get("postEvent.onLeft.formatString");
            if (quitFormat != null && !quitFormat.trim().isEmpty()) {
                put(patch, applied, "player-events.quit.format", quitFormat);
            }
            // customCommand 列表 → custom-commands
            String custom = flat.get("customCommand");
            if (custom != null && custom.startsWith("[")) {
                try {
                    JSONArray arr = JSON.parseArray(custom);
                    JSONArray out = new JSONArray();
                    for (int i = 0; i < arr.size(); i++) {
                        JSONObject m = arr.getJSONObject(i);
                        if (m == null) continue;
                        String key = m.getString("key");
                        if (key == null) continue;
                        String cmd = m.getString("command");
                        cmd = (cmd == null ? "" : cmd).replace("&1", "{arg1}");
                        JSONObject item = new JSONObject();
                        item.put("key", key);
                        item.put("command", cmd);
                        item.put("permission", m.getIntValue("permission"));
                        item.put("push-menu", true);
                        out.add(item);
                    }
                    if (!out.isEmpty()) setNested(patch, "custom-commands", out);
                } catch (Throwable ignored) { }
            }
            // 官方中心服务器凭据：不迁入运行字段，仅记录说明
            if (flat.containsKey("serverId") || flat.containsKey("hashKey")) {
                log.invoke("检测到旧发行版中心服务器凭据（serverId/hashKey），本分支使用 QQ 直连模式，无需迁移；原值已保留在备份中。");
            }
            String connectUrl = flat.get("connectUrl");
            if (connectUrl != null) {
                log.invoke("检测到旧发行版 WebSocket 地址（connectUrl=" + connectUrl + "），本分支无需中心服务器，已忽略。");
            }
        }
        if (applied[0] == 0) return 0;
        // 把 patch 合并进 config.yml：以 YAML 键值行追加（原 KT 版追加裸 JSON 块会让
        // 下一次启动的 YAML 解析直接失败，属上游既有缺陷，这里改为合法 YAML）。
        StringBuilder merged = new StringBuilder("\n# -- 分支迁移自动写入（来自 "
            + profile.id + "；可手工修改） --\n");
        flattenYaml("", patch, merged);
        appendText(configFile, merged + "\n");
        return applied[0];
    }

    private static void put(JSONObject patch, int[] applied, String path, Object value) {
        if (value == null) return;
        setNested(patch, path, value);
        applied[0]++;
    }

    private static Object parseBoolean(String value) {
        if ("false".equalsIgnoreCase(value)) return Boolean.FALSE;
        return Boolean.TRUE;
    }

    /** fastjson 嵌套 JSONObject 展平为点路径，输出合法 YAML 键值行。 */
    private static void flattenYaml(String prefix, Object node, StringBuilder out) {
        if (node instanceof com.alibaba.fastjson.JSONObject) {
            for (String key : ((com.alibaba.fastjson.JSONObject) node).keySet()) {
                flattenYaml(prefix.isEmpty() ? key : prefix + "." + key,
                    ((com.alibaba.fastjson.JSONObject) node).get(key), out);
            }
        } else if (node instanceof com.alibaba.fastjson.JSONArray) {
            StringBuilder items = new StringBuilder("[");
            com.alibaba.fastjson.JSONArray arr = (com.alibaba.fastjson.JSONArray) node;
            for (int i = 0; i < arr.size(); i++) {
                if (i > 0) items.append(',');
                items.append(yamlScalar(arr.get(i)));
            }
            out.append(prefix).append(": ").append(items).append("]\n");
        } else {
            out.append(prefix).append(": ").append(yamlScalar(node)).append('\n');
        }
    }

    private static String yamlScalar(Object value) {
        if (value == null) return "''";
        if (value instanceof Boolean || value instanceof Number) return value.toString();
        return "'" + value.toString().replace("'", "''") + "'";
    }

    /** URL 矫正：命中旧发行版默认地址 → 改写为本分支默认值。 */
    private static void correctUrls(File configFile, Function1<String, kotlin.Unit> log) {
        String text = readFile(configFile);
        boolean changed = false;
        for (Map.Entry<String, Set<String>> entry : KNOWN_FOREIGN_URL_DEFAULTS.entrySet()) {
            for (String foreign : entry.getValue()) {
                if (!text.contains(foreign)) continue;
                String agent = AGENT_URL_DEFAULTS.get(entry.getKey());
                if (agent != null) {
                    text = text.replace(foreign, agent);
                    changed = true;
                    log.invoke("URL 矫正：" + entry.getKey() + " 的旧发行版默认地址已替换为本分支默认值。");
                } else {
                    // 无本分支对应值：整行注释掉，避免残留失效地址
                    StringBuilder sb = new StringBuilder();
                    String[] lines = text.split("\n", -1);
                    for (int i = 0; i < lines.length; i++) {
                        String line = lines[i];
                        if (line.contains(foreign)) {
                            sb.append("# [分支迁移] 旧发行版地址已停用: ").append(line);
                        } else {
                            sb.append(line);
                        }
                        if (i < lines.length - 1) sb.append('\n');
                    }
                    text = sb.toString();
                    changed = true;
                    log.invoke("URL 矫正：" + entry.getKey() + " 的旧发行版默认地址已停用（本分支无对应字段）。");
                }
            }
        }
        if (changed) writeText(configFile, text);
    }

    /** 写入分支标记（幂等）。 */
    private static void writeBranchMarker(File configFile, String from, Function1<String, kotlin.Unit> log) {
        String text = readFile(configFile);
        Pattern branchSection = Pattern.compile("(?m)^branch:");
        if (branchSection.matcher(text).find()) {
            // 已有 branch 段：仅更新 migrated-from
            Pattern fromPattern = Pattern.compile("(?m)^(\\s*migrated-from:).*$");
            Matcher m = fromPattern.matcher(text);
            String updated = m.replaceAll("$1 '" + from + "'");
            writeText(configFile, updated);
        } else {
            String marker = "\n# -- 分支标识（迁移系统使用，请勿删除） --\n"
                + "branch:\n"
                + "  id: " + CURRENT_BRANCH + "\n"
                + "  migrated-from: '" + from + "'\n";
            writeText(configFile, marker + text);
        }
        log.invoke("分支标记已写入：id=" + CURRENT_BRANCH + " migrated-from=" + from);
    }

    private static void setNested(JSONObject obj, String path, Object value) {
        String[] parts = path.split("\\.");
        JSONObject cur = obj;
        for (int i = 0; i < parts.length - 1; i++) {
            String key = parts[i];
            JSONObject next = cur.getJSONObject(key);
            if (next == null) {
                next = new JSONObject();
                cur.put(key, next);
            }
            cur = next;
        }
        cur.put(parts[parts.length - 1], value);
    }

    private static String readFile(File file) {
        try {
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static void writeText(File file, String text) {
        try (BufferedWriter writer = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
            writer.write(text);
        } catch (IOException ignored) { }
    }

    private static void appendText(File file, String text) {
        try (FileOutputStream out = new FileOutputStream(file, true)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) { }
    }

    private static void copyRecursively(File source, File target) throws IOException {
        final java.nio.file.Path root = source.toPath().toRealPath();
        final java.nio.file.Path destination = target.getCanonicalFile().toPath();
        if (root.equals(destination)) throw new IOException("Backup destination equals source");
        // 目标一定在源目录内部（data/migration-backup/ts/源名），必须明确跳过，
        // 否则递归会把刚创建的备份再备份一次，嵌套无限，产生数万重复文件。
        final java.nio.file.Path migrationRoot = root.resolve(BACKUP_DIR);
        final long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30);
        final long[] budget = {0L, 0L};
        Files.walkFileTree(root, java.util.EnumSet.noneOf(java.nio.file.FileVisitOption.class), 64,
            new java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                private void check() throws IOException {
                    if (Thread.currentThread().isInterrupted() || System.nanoTime() > deadline)
                        throw new IOException("Migration backup cancelled or exceeded 30 second budget");
                }
                @Override public java.nio.file.FileVisitResult preVisitDirectory(java.nio.file.Path dir,
                    java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                    check();
                    // 跳过目标备份目录本身，以及任何 migration-backup 子树（历史备份与新备份都不复制）
                    if (!dir.equals(root) && (dir.startsWith(destination)
                        || dir.startsWith(migrationRoot)
                        || BACKUP_DIR.equals(dir.getFileName().toString())))
                        return java.nio.file.FileVisitResult.SKIP_SUBTREE;
                    Files.createDirectories(destination.resolve(root.relativize(dir)));
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
                @Override public java.nio.file.FileVisitResult visitFile(java.nio.file.Path file,
                    java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                    check();
                    if (attrs.isSymbolicLink()) return java.nio.file.FileVisitResult.CONTINUE;
                    if (!attrs.isRegularFile()) throw new IOException("Unsupported file in migration backup");
                    if (++budget[0] > 10000 || (budget[1] += attrs.size()) > 512L * 1024 * 1024)
                        throw new IOException("Migration backup exceeds file or size budget");
                    java.nio.file.Path out = destination.resolve(root.relativize(file));
                    try (java.io.InputStream in = Files.newInputStream(file, java.nio.file.LinkOption.NOFOLLOW_LINKS);
                         java.io.OutputStream stream = Files.newOutputStream(out)) {
                        byte[] buffer = new byte[65536];
                        for (int n; (n = in.read(buffer)) >= 0;) {
                            check();
                            stream.write(buffer, 0, n);
                        }
                    }
                    return java.nio.file.FileVisitResult.CONTINUE;
                }
            });
    }
}
