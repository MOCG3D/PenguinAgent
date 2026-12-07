package agent.addon;

import agent.provider.BotShared;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/**
 * 附属插件安装记录，持久化到 installed-addons.json（Java 手写版）。
 *
 * 下载后插件要重启才会加载，因此额外记录已下载的文件，用于 WebUI 展示与删除。
 */
public final class InstalledAddonStore {
    private static final String FILE_NAME = "installed-addons.json";

    private static final LinkedHashMap<String, Record> RECORDS = new LinkedHashMap<>();

    private InstalledAddonStore() { }

    /** 安装记录（原 KT data class）。 */
    public static final class Record {
        public final String id;
        public final String name;
        public final String version;
        public final String file;
        public final long installedAt;

        public Record(String id, String name, String version, String file, long installedAt) {
            this.id = id;
            this.name = name;
            this.version = version;
            this.file = file;
            this.installedAt = installedAt;
        }

        public String getId() { return id; }
        public String getName() { return name; }
        public String getVersion() { return version; }
        public String getFile() { return file; }
        public long getInstalledAt() { return installedAt; }
    }

    private static File dataFile() {
        agent.HuHoBot plugin;
        try {
            plugin = BotShared.getPlugin();
        } catch (Exception e) {
            return null;
        }
        File dataDir = plugin.getDataDirectory();
        return dataDir != null ? new File(dataDir, FILE_NAME) : null;
    }

    public static synchronized void load() {
        File file = dataFile();
        if (file == null || !file.isFile()) return;
        try {
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            JSONArray array = JSON.parseArray(text);
            if (array == null) return;
            RECORDS.clear();
            for (int i = 0; i < array.size(); i++) {
                JSONObject json = array.getJSONObject(i);
                if (json == null) continue;
                String id = json.getString("id");
                if (id == null || id.trim().isEmpty()) continue;
                String name = json.getString("name");
                String version = json.getString("version");
                String fileField = json.getString("file");
                RECORDS.put(id, new Record(id,
                    name != null ? name : "",
                    version != null ? version : "",
                    fileField != null ? fileField : "",
                    json.getLongValue("installedAt")));
            }
        } catch (Exception ignored) { }
    }

    public static synchronized void save() {
        File file = dataFile();
        if (file == null) return;
        try {
            if (file.getParentFile() != null) file.getParentFile().mkdirs();
            Files.write(file.toPath(), JSON.toJSONString(RECORDS.values()).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }

    public static synchronized List<Record> all() {
        return new ArrayList<>(RECORDS.values());
    }

    public static synchronized void record(String id, String name, String version, String file) {
        if (id == null || id.trim().isEmpty()) return;
        RECORDS.put(id, new Record(id, name, version, file, System.currentTimeMillis()));
        save();
    }

    /** 按安装文件删除记录，返回被删除的记录。 */
    public static synchronized Record removeByFile(String fileName) {
        Record target = null;
        for (Record r : RECORDS.values()) {
            if (r.file.equalsIgnoreCase(fileName)) {
                target = r;
                break;
            }
        }
        if (target == null) return null;
        RECORDS.remove(target.id);
        save();
        return target;
    }

    public static synchronized Set<String> files() {
        Set<String> out = new HashSet<>();
        for (Record r : RECORDS.values()) {
            if (!r.file.trim().isEmpty()) out.add(r.file);
        }
        return out;
    }
}
