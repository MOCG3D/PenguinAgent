package agent.state;

import agent.datapack.AdministratorAccessMode;
import agent.datapack.BindingInfo;
import agent.datapack.StoredCommandSettings;
import agent.storage.SqliteStateStore;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import kotlin.jvm.functions.Function1;
import kotlin.jvm.functions.Function2;

/** 读写 command-state.ini（Java 手写版，原 KT internal class 语义 1:1）。 */
public class HumanReadableStateFile {
    private File target;

    public HumanReadableStateFile() { }

    public StoredCommandSettings initialize(File dataDirectory,
                                            Function2<? super String, ? super String, kotlin.Unit> log) {
        return initialize(dataDirectory, log, null);
    }

    public StoredCommandSettings initialize(File dataDirectory,
                                            Function2<? super String, ? super String, kotlin.Unit> log,
                                            Void unused) {
        return initializeImpl(dataDirectory, message -> { log.invoke(message, ""); return kotlin.Unit.INSTANCE; });
    }

    /** KT 调用方兼容入口：log 为 (String, String) -> Unit 或 (String) -> Unit 场景统一走单参。 */
    public StoredCommandSettings initialize(File dataDirectory, Function1<String, kotlin.Unit> log) {
        return initializeImpl(dataDirectory, log);
    }

    private StoredCommandSettings initializeImpl(File dataDirectory, Function1<String, kotlin.Unit> log) {
        if (dataDirectory == null) {
            target = null;
            return new StoredCommandSettings();
        }
        dataDirectory.mkdirs();
        target = new File(dataDirectory, "command-state.ini");
        File legacyRoot = dataDirectory.getParentFile();
        File legacyIni = legacyRoot != null ? new File(legacyRoot, "command-state.ini") : null;
        if (!target.exists() && legacyIni != null && legacyIni.isFile()) {
            try {
                try {
                    Files.move(legacyIni.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
                } catch (Exception first) {
                    Files.move(legacyIni.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Exception second) {
                log.invoke("旧 command-state.ini 迁移失败，保留原文件：" + second.getMessage());
            }
        }

        // 可选 SQLite 后端：库里有数据以库为准；首次切换时把文件数据迁入库。
        boolean sqliteEnabled = false;
        try {
            agent.provider.ConfigProvider plugin = agent.provider.BotShared.getPluginOrNull();
            sqliteEnabled = plugin != null && plugin.getStorageType() != null
                && "sqlite".equalsIgnoreCase(plugin.getStorageType());
        } catch (Throwable ignored) { }
        if (sqliteEnabled && SqliteStateStore.open(dataDirectory,
            msg -> log.invoke(msg),
            msg -> log.invoke(msg))) {
            StoredCommandSettings fromDb = loadFromSqlite();
            StoredCommandSettings snapshot = fromDb != null
                ? fromDb
                : (target.isFile() ? readIni(target, log) : new StoredCommandSettings());
            writeSqlite(snapshot);
            save(snapshot);
            if (fromDb == null) log.invoke("SQLite 存储已启用，文件数据已迁移入库");
            return snapshot;
        }

        if (target.isFile()) return readIni(target, log);

        File legacyFile = new File(dataDirectory, "command-state.properties");
        if (!legacyFile.isFile() && legacyRoot != null) {
            File legacyInRoot = new File(legacyRoot, "command-state.properties");
            if (legacyInRoot.isFile()) legacyFile = legacyInRoot;
        }
        if (!legacyFile.isFile()) return new StoredCommandSettings();

        StoredCommandSettings migrated = readLegacyProperties(legacyFile);
        save(migrated);
        return migrated;
    }

    /** 从 SQLite 装载状态；库为空时返回 null（走文件迁移）。 */
    private StoredCommandSettings loadFromSqlite() {
        if (!SqliteStateStore.isAvailable()) return null;
        LinkedHashMap<String, SqliteStateStore.BindingRow> bindings = SqliteStateStore.readBindings();
        if (!SqliteStateStore.hasState()) return null;
        LinkedHashMap<String, BindingInfo> bindingInfos = new LinkedHashMap<>();
        for (Map.Entry<String, SqliteStateStore.BindingRow> entry : bindings.entrySet()) {
            SqliteStateStore.BindingRow row = entry.getValue();
            bindingInfos.put(entry.getKey(), new BindingInfo(
                row.getPlayerNames(), row.getQqMode(), row.getMcMode(),
                row.getQqUsername(), row.getLockedNames()));
        }
        return new StoredCommandSettings(
            readSectionAsUsers("administrators"),
            readSectionAsUsers("authenticated-users"),
            readSectionAsModes("administrator-modes"),
            readSectionAsBooleans("full-forwarding"),
            bindingInfos,
            SqliteStateStore.readSection("member-roles"));
    }

    private void writeSqlite(StoredCommandSettings snapshot) {
        LinkedHashMap<String, Map<String, String>> sections = new LinkedHashMap<>();
        sections.put("administrators", joinValues(snapshot.getAdministrators()));
        sections.put("authenticated-users", joinValues(snapshot.getAuthenticatedUsers()));
        sections.put("administrator-modes", modeNames(snapshot.getAdministratorModes()));
        sections.put("full-forwarding", boolStrings(snapshot.getFullForwarding()));
        sections.put("member-roles", new LinkedHashMap<>(snapshot.getMemberRoles()));
        LinkedHashMap<String, SqliteStateStore.BindingRow> bindings = new LinkedHashMap<>();
        for (Map.Entry<String, BindingInfo> entry : snapshot.getBindings().entrySet()) {
            BindingInfo info = entry.getValue();
            bindings.put(entry.getKey(), new SqliteStateStore.BindingRow(
                info.getPlayerNames(), info.getQqDisplayNameMode(), info.getMcDisplayNameMode(),
                info.getQqUsername(), info.getLockedPlayerNames()));
        }
        SqliteStateStore.writeSnapshot(sections, bindings);
    }

    private static Map<String, String> joinValues(Map<String, Set<String>> values) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Set<String>> entry : values.entrySet()) {
            out.put(entry.getKey(), String.join(",", new ArrayList<>(entry.getValue())));
        }
        return out;
    }

    private static Map<String, String> modeNames(Map<String, AdministratorAccessMode> values) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, AdministratorAccessMode> entry : values.entrySet()) {
            out.put(entry.getKey(), entry.getValue().name());
        }
        return out;
    }

    private static Map<String, String> boolStrings(Map<String, Boolean> values) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Boolean> entry : values.entrySet()) {
            out.put(entry.getKey(), String.valueOf(entry.getValue()));
        }
        return out;
    }

    private LinkedHashMap<String, Set<String>> readSectionAsUsers(String section) {
        LinkedHashMap<String, Set<String>> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : SqliteStateStore.readSection(section).entrySet()) {
            out.put(entry.getKey(), parseUsers(entry.getValue()));
        }
        return out;
    }

    private LinkedHashMap<String, AdministratorAccessMode> readSectionAsModes(String section) {
        LinkedHashMap<String, AdministratorAccessMode> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : SqliteStateStore.readSection(section).entrySet()) {
            for (AdministratorAccessMode mode : AdministratorAccessMode.values()) {
                if (mode.name().equalsIgnoreCase(entry.getValue())) {
                    out.put(entry.getKey(), mode);
                    break;
                }
            }
        }
        return out;
    }

    private LinkedHashMap<String, Boolean> readSectionAsBooleans(String section) {
        LinkedHashMap<String, Boolean> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : SqliteStateStore.readSection(section).entrySet()) {
            Boolean parsed = parseBooleanStrict(entry.getValue());
            if (parsed != null) out.put(entry.getKey(), parsed);
        }
        return out;
    }

    private static Boolean parseBooleanStrict(String value) {
        if ("true".equalsIgnoreCase(value)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(value)) return Boolean.FALSE;
        return null;
    }

    public synchronized void save(StoredCommandSettings snapshot) {
        // SQLite 后端可用时同步写库；文件照常落盘作为人工可读兜底。
        try { writeSqlite(snapshot); } catch (Throwable ignored) { }
        File outputFile = target;
        if (outputFile == null) return;
        if (outputFile.getParentFile() != null) outputFile.getParentFile().mkdirs();
        File temporaryFile = new File(outputFile.getAbsolutePath() + ".tmp");
        try (BufferedWriter writer = new BufferedWriter(
            new OutputStreamWriter(new FileOutputStream(temporaryFile), StandardCharsets.UTF_8))) {
            writer.write("# HuHoBot 群命令运行状态"); writer.newLine();
            writer.write("# 建议仅在服务器停止时手动编辑此文件。"); writer.newLine();
            writer.newLine();
            writeUserSection(writer, "administrators", snapshot.getAdministrators());
            writeUserSection(writer, "authenticated-users", snapshot.getAuthenticatedUsers());
            writeValueSection(writer, "administrator-modes", modeNames(snapshot.getAdministratorModes()));
            writeValueSection(writer, "full-forwarding", boolStrings(snapshot.getFullForwarding()));
            writeUserBindingsSection(writer, snapshot.getBindings());
            writeMemberRolesSection(writer, snapshot.getMemberRoles());
        } catch (Exception e) {
            return;
        }
        try {
            Files.move(temporaryFile.toPath(), outputFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception first) {
            try {
                Files.move(temporaryFile.toPath(), outputFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (Exception ignored) { }
        }
    }

    private StoredCommandSettings readIni(File file, Function1<String, kotlin.Unit> log) {
        LinkedHashMap<String, Set<String>> administrators = new LinkedHashMap<>();
        LinkedHashMap<String, Set<String>> authenticatedUsers = new LinkedHashMap<>();
        LinkedHashMap<String, AdministratorAccessMode> administratorModes = new LinkedHashMap<>();
        LinkedHashMap<String, Boolean> fullForwarding = new LinkedHashMap<>();
        LinkedHashMap<String, BindingInfo> bindings = new LinkedHashMap<>();
        LinkedHashMap<String, String> memberRoles = new LinkedHashMap<>();
        // openid → 已锁定的角色名，解析完绑定后再合并进 BindingInfo
        LinkedHashMap<String, List<String>> lockedPlayers = new LinkedHashMap<>();
        // 旧格式：按群分组的绑定与显示名称设置，仅用于迁移
        LinkedHashMap<String, LinkedHashMap<String, BindingInfo>> legacyBindings = new LinkedHashMap<>();
        LinkedHashMap<String, LinkedHashMap<String, kotlin.Pair<String, String>>> legacySettings = new LinkedHashMap<>();
        List<String> lines;
        try (BufferedReader reader = new BufferedReader(
            new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            lines = new ArrayList<>();
            String rawLine;
            while ((rawLine = reader.readLine()) != null) lines.add(rawLine);
        } catch (Exception e) {
            return new StoredCommandSettings();
        }

        String[] section = { "" };
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) continue;
            if (line.startsWith("[") && line.endsWith("]")) {
                section[0] = line.substring(1, line.length() - 1).trim();
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim();
            String value = line.substring(eq + 1).trim();
            switch (section[0]) {
                case "administrators": administrators.put(key, parseUsers(value)); break;
                case "authenticated-users": authenticatedUsers.put(key, parseUsers(value)); break;
                case "administrator-modes": {
                    for (AdministratorAccessMode mode : AdministratorAccessMode.values()) {
                        if (mode.name().equalsIgnoreCase(value)) { administratorModes.put(key, mode); break; }
                    }
                    break;
                }
                case "full-forwarding": {
                    Boolean parsed = parseBooleanStrict(value);
                    if (parsed != null) fullForwarding.put(key, parsed);
                    break;
                }
                case "member-roles": memberRoles.put(key, value); break;
                case "user-bindings": {
                    // openId = playerName[,playerName...]:qqMode:mcMode:qqUsername
                    String[] parts = splitLimit(value, ':', 4);
                    if (parts.length >= 3) {
                        List<String> playerNames = new ArrayList<>();
                        for (String name : splitByComma(parts[0])) {
                            if (!name.isEmpty()) playerNames.add(name);
                        }
                        if (!playerNames.isEmpty()) {
                            bindings.put(key, new BindingInfo(playerNames,
                                parts[1].trim(), parts[2].trim(),
                                parts.length == 4 ? parts[3].trim() : "",
                                Collections.emptyList()));
                        }
                    }
                    break;
                }
                case "user-binding-locks": {
                    List<String> playerNames = new ArrayList<>();
                    for (String name : splitByComma(value)) {
                        if (!name.isEmpty()) playerNames.add(name);
                    }
                    if (!playerNames.isEmpty()) lockedPlayers.put(key, playerNames);
                    break;
                }
                case "bindings": {
                    // 旧格式：groupId = openId:playerName:qqUsername,openId:playerName:qqUsername
                    LinkedHashMap<String, BindingInfo> groupBindings = legacyBindings.get(key);
                    if (groupBindings == null) {
                        groupBindings = new LinkedHashMap<>();
                        legacyBindings.put(key, groupBindings);
                    }
                    for (String entry : splitByComma(value)) {
                        if (entry.trim().isEmpty()) continue;
                        String[] parts = splitLimit(entry, ':', 3);
                        if (parts.length >= 2) {
                            String qqUsername = parts.length == 3 ? parts[2].trim() : "";
                            groupBindings.put(parts[0].trim(), new BindingInfo(
                                Collections.singletonList(parts[1].trim()), "QQ", "QQ", qqUsername,
                                Collections.emptyList()));
                        }
                    }
                    break;
                }
                case "binding-settings": {
                    // 旧格式：groupId = openId:qqMode:mcMode,openId:qqMode:mcMode
                    LinkedHashMap<String, kotlin.Pair<String, String>> groupSettings = legacySettings.get(key);
                    if (groupSettings == null) {
                        groupSettings = new LinkedHashMap<>();
                        legacySettings.put(key, groupSettings);
                    }
                    for (String entry : splitByComma(value)) {
                        if (entry.trim().isEmpty()) continue;
                        String[] parts = splitLimit(entry, ':', 3);
                        if (parts.length == 3) {
                            groupSettings.put(parts[0].trim(), new kotlin.Pair<>(parts[1].trim(), parts[2].trim()));
                        }
                    }
                    break;
                }
                default: break;
            }
        }

        // 合并旧格式的显示名称设置
        for (LinkedHashMap<String, kotlin.Pair<String, String>> settings : legacySettings.values()) {
            for (Map.Entry<String, kotlin.Pair<String, String>> entry : settings.entrySet()) {
                String openId = entry.getKey();
                kotlin.Pair<String, String> modes = entry.getValue();
                BindingInfo info = null;
                for (LinkedHashMap<String, BindingInfo> group : legacyBindings.values()) {
                    BindingInfo found = group.get(openId);
                    if (found != null) { info = found; break; }
                }
                if (info == null) continue;
                BindingInfo updated = new BindingInfo(
                    info.getPlayerNames(), modes.getFirst(), modes.getSecond(),
                    info.getQqUsername(), info.getLockedPlayerNames());
                for (LinkedHashMap<String, BindingInfo> group : legacyBindings.values()) {
                    if (group.containsKey(openId)) group.put(openId, updated);
                }
            }
        }

        // 迁移旧格式：同一 openid 在多个群出现时以先出现的为准，不丢数据
        if (!legacyBindings.isEmpty()) {
            int[] counters = { 0, 0 };
            for (LinkedHashMap<String, BindingInfo> group : legacyBindings.values()) {
                for (Map.Entry<String, BindingInfo> entry : group.entrySet()) {
                    String openId = entry.getKey();
                    BindingInfo info = entry.getValue();
                    BindingInfo existing = bindings.get(openId);
                    if (existing == null) {
                        bindings.put(openId, info);
                        counters[0]++;
                    } else if (!existing.hasPlayer(info.getPlayerNames().isEmpty() ? "" : info.getPlayerNames().get(0))) {
                        counters[1]++;
                    }
                }
            }
            if (counters[0] > 0 || counters[1] > 0) {
                String message = "绑定数据已迁移为按 openid 全局共享：导入 " + counters[0] + " 条"
                    + (counters[1] > 0
                        ? "，" + counters[1] + " 条因同一 openid 在不同群绑定了不同角色而保留首次记录"
                        : "");
                log.invoke(message);
            }
        }

        // 锁定状态只保留仍属于该 openid 的角色：解绑后遗留的锁不应继续拦住同名新绑定
        for (Map.Entry<String, List<String>> entry : lockedPlayers.entrySet()) {
            String openId = entry.getKey();
            List<String> lockedNames = entry.getValue();
            BindingInfo info = bindings.get(openId);
            if (info == null) continue;
            List<String> valid = new ArrayList<>();
            for (String name : info.getPlayerNames()) {
                for (String locked : lockedNames) {
                    if (locked.equalsIgnoreCase(name)) { valid.add(name); break; }
                }
            }
            if (!valid.isEmpty()) {
                bindings.put(openId, new BindingInfo(
                    info.getPlayerNames(), info.getQqDisplayNameMode(), info.getMcDisplayNameMode(),
                    info.getQqUsername(), valid));
            }
        }

        int accountCount = 0;
        for (BindingInfo info : bindings.values()) accountCount += info.getPlayerNames().size();
        log.invoke("已加载绑定数据：" + bindings.size() + " 个 QQ、" + accountCount
            + " 个角色（按 openid 全局共享，所有 QQ 群通用）");
        return new StoredCommandSettings(administrators, authenticatedUsers, administratorModes,
            fullForwarding, bindings, memberRoles);
    }

    private StoredCommandSettings readLegacyProperties(File file) {
        Properties properties = new Properties();
        try (FileInputStream input = new FileInputStream(file)) {
            properties.load(input);
        } catch (Exception e) {
            return new StoredCommandSettings();
        }
        LinkedHashMap<String, Set<String>> administrators = new LinkedHashMap<>();
        LinkedHashMap<String, Set<String>> authenticatedUsers = new LinkedHashMap<>();
        LinkedHashMap<String, AdministratorAccessMode> administratorModes = new LinkedHashMap<>();
        LinkedHashMap<String, Boolean> fullForwarding = new LinkedHashMap<>();
        for (String key : properties.stringPropertyNames()) {
            String value = properties.getProperty(key);
            if (value == null) value = "";
            if (key.startsWith("admins.")) {
                administrators.put(key.substring("admins.".length()), parseUsers(value));
            } else if (key.startsWith("auth.")) {
                authenticatedUsers.put(key.substring("auth.".length()), parseUsers(value));
            } else if (key.startsWith("mode.")) {
                AdministratorAccessMode mode = legacyMode(value);
                if (mode != null) administratorModes.put(key.substring("mode.".length()), mode);
            } else if (key.startsWith("full.")) {
                fullForwarding.put(key.substring("full.".length()), Boolean.parseBoolean(value));
            }
        }
        return new StoredCommandSettings(administrators, authenticatedUsers, administratorModes,
            fullForwarding, Collections.emptyMap(), Collections.emptyMap());
    }

    private static AdministratorAccessMode legacyMode(String value) {
        if ("onlyQQ".equals(value)) return AdministratorAccessMode.QQ;
        if ("onlyAdd".equals(value)) return AdministratorAccessMode.MANUAL;
        if ("both".equals(value)) return AdministratorAccessMode.BOTH;
        return null;
    }

    private static Set<String> parseUsers(String value) {
        Set<String> out = new LinkedHashSet<>();
        for (String part : splitByComma(value)) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    private void writeUserSection(BufferedWriter writer, String name, Map<String, Set<String>> values) throws Exception {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        List<String> keys = new ArrayList<>(values.keySet());
        java.util.Collections.sort(keys);
        for (String key : keys) {
            List<String> users = new ArrayList<>(values.get(key));
            java.util.Collections.sort(users);
            out.put(key, String.join(", ", users));
        }
        writeValueSection(writer, name, out);
    }

    private void writeValueSection(BufferedWriter writer, String name, Map<String, String> values) throws Exception {
        writer.write("[" + name + "]"); writer.newLine();
        TreeMap<String, String> sorted = new TreeMap<>(values);
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            writer.write(entry.getKey() + " = " + entry.getValue()); writer.newLine();
        }
        writer.newLine();
    }

    /** 绑定段：openId = playerNames:qqMode:mcMode:qqUsername；锁定单独写 [user-binding-locks]。 */
    private void writeUserBindingsSection(BufferedWriter writer, Map<String, BindingInfo> bindings) throws Exception {
        writer.write("[user-bindings]"); writer.newLine();
        writer.write("# openid = MC玩家名(多个用半角逗号分隔):QQ显示名模式:MC显示名模式:QQ昵称"); writer.newLine();
        TreeMap<String, BindingInfo> sorted = new TreeMap<>(bindings);
        for (Map.Entry<String, BindingInfo> entry : sorted.entrySet()) {
            BindingInfo info = entry.getValue();
            writer.write(entry.getKey() + " = " + String.join(",", info.getPlayerNames())
                + ":" + info.getQqDisplayNameMode() + ":" + info.getMcDisplayNameMode()
                + ":" + info.getQqUsername());
            writer.newLine();
        }
        writer.newLine();
        writer.write("[user-binding-locks]"); writer.newLine();
        writer.write("# openid = 已锁定的MC玩家名(多个用半角逗号分隔)，自动维护"); writer.newLine();
        for (Map.Entry<String, BindingInfo> entry : sorted.entrySet()) {
            BindingInfo info = entry.getValue();
            if (!info.getLockedPlayerNames().isEmpty()) {
                writer.write(entry.getKey() + " = " + String.join(",", info.getLockedPlayerNames()));
                writer.newLine();
            }
        }
        writer.newLine();
    }

    /** 被动角色缓存段：groupOpenId:memberOpenId = member_role。 */
    private void writeMemberRolesSection(BufferedWriter writer, Map<String, String> memberRoles) throws Exception {
        writer.write("[member-roles]"); writer.newLine();
        writer.write("# groupOpenId:memberOpenId = member_role(owner/admin/member)，自动维护"); writer.newLine();
        TreeMap<String, String> sorted = new TreeMap<>(memberRoles);
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            writer.write(entry.getKey() + " = " + entry.getValue()); writer.newLine();
        }
        writer.newLine();
    }

    private static String[] splitLimit(String value, char separator, int limit) {
        List<String> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < value.length() && out.size() < limit - 1; i++) {
            if (value.charAt(i) == separator) {
                out.add(value.substring(start, i));
                start = i + 1;
            }
        }
        out.add(value.substring(start));
        return out.toArray(new String[0]);
    }

    private static List<String> splitByComma(String value) {
        List<String> out = new ArrayList<>();
        for (String part : value.split(",")) out.add(part);
        return out;
    }
}
