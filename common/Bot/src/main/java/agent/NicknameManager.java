package agent;

import agent.provider.BotShared;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/** 管理 QQ 群成员昵称 ↔ openid 的双向映射，持久化到插件 data/nicknames.dat。 */
public final class NicknameManager {
    private static final Pattern OPEN_ID_PATTERN = Pattern.compile("[0-9A-Fa-f]{20,}");
    private static final Map<String, String> NICKNAME_TO_OPEN_ID = new ConcurrentHashMap<>();
    private static final Map<String, String> OPEN_ID_TO_NICKNAME = new ConcurrentHashMap<>();

    private NicknameManager() { }

    private static File getDataFile() {
        agent.HuHoBot plugin;
        try { plugin = BotShared.getPlugin(); } catch (Exception e) { return null; }
        if (plugin == null) return null;
        File dir = plugin.getDataDirectory();
        return dir != null ? new File(dir, "nicknames.dat") : null;
    }

    public static void load() {
        File file = getDataFile();
        if (file == null || !file.exists()) return;
        try (BufferedReader reader = new BufferedReader(
            new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String[] parts = line.split("\t", 2);
                if (parts.length == 2) {
                    String nick = parts[0];
                    String oid = parts[1];
                    // 跳过昵称就是 openid 的脏数据
                    if (isOpenId(nick) && nick.equalsIgnoreCase(oid)) continue;
                    NICKNAME_TO_OPEN_ID.put(nick.toLowerCase(), oid);
                    OPEN_ID_TO_NICKNAME.put(oid, nick);
                }
            }
        } catch (Exception ignored) { }
    }

    public static void save() {
        File file = getDataFile();
        if (file == null) return;
        try {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            try (BufferedWriter writer = new BufferedWriter(
                new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8))) {
                for (Map.Entry<String, String> entry : OPEN_ID_TO_NICKNAME.entrySet()) {
                    writer.write(entry.getValue() + "\t" + entry.getKey());
                    writer.newLine();
                }
            }
        } catch (Exception ignored) { }
    }

    private static boolean isOpenId(String s) {
        return s != null && OPEN_ID_PATTERN.matcher(s).matches();
    }

    /** 记录昵称与 openid 的映射，返回映射是否发生变化（不要先 put 再比较）。 */
    public static boolean put(String nickname, String openId) {
        if (nickname == null || nickname.trim().isEmpty() || openId == null || openId.trim().isEmpty()) return false;
        String previousOpenId = NICKNAME_TO_OPEN_ID.get(nickname.toLowerCase());
        String previousNickname = OPEN_ID_TO_NICKNAME.get(openId);
        NICKNAME_TO_OPEN_ID.put(nickname.toLowerCase(), openId);
        OPEN_ID_TO_NICKNAME.put(openId, nickname);
        return !java.util.Objects.equals(previousOpenId, openId)
            || !java.util.Objects.equals(previousNickname, nickname);
    }

    public static String getOpenId(String nickname) {
        return nickname == null ? null : NICKNAME_TO_OPEN_ID.get(nickname.toLowerCase());
    }

    public static String getNickname(String openId) {
        return openId == null ? null : OPEN_ID_TO_NICKNAME.get(openId);
    }

    /** 前缀匹配（Kotlin 调用方拿到 List<Pair<String,String>>，元素 first/second 兼容）。 */
    public static List<kotlin.Pair<String, String>> matchByPrefix(String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase();
        List<kotlin.Pair<String, String>> out = new ArrayList<>();
        for (Map.Entry<String, String> entry : NICKNAME_TO_OPEN_ID.entrySet()) {
            if (!entry.getKey().startsWith(lower)) continue;
            String nick = OPEN_ID_TO_NICKNAME.getOrDefault(entry.getValue(), entry.getKey());
            if (isOpenId(nick)) continue;
            out.add(new kotlin.Pair<>(nick, entry.getValue()));
        }
        out.sort((a, b) -> a.getFirst().compareTo(b.getFirst()));
        return out;
    }

    public static List<kotlin.Pair<String, String>> all() {
        List<kotlin.Pair<String, String>> out = new ArrayList<>();
        for (Map.Entry<String, String> entry : OPEN_ID_TO_NICKNAME.entrySet()) {
            if (isOpenId(entry.getValue())) continue;
            out.add(new kotlin.Pair<>(entry.getValue(), entry.getKey()));
        }
        out.sort((a, b) -> a.getFirst().compareTo(b.getFirst()));
        return out;
    }

    public static void clear() {
        NICKNAME_TO_OPEN_ID.clear();
        OPEN_ID_TO_NICKNAME.clear();
    }

    public static int size() { return NICKNAME_TO_OPEN_ID.size(); }
}
