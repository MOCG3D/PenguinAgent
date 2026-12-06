package agent.remote;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Two successful pre-save snapshots; receipt cache is separate and bounded. */
public final class RemoteBackups {
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{16,80}");

    public final RemoteCrypto crypto;
    public final File directory;
    private final File history;

    public RemoteBackups(File directory) {
        this.directory = directory;
        this.crypto = new RemoteCrypto(directory);
        this.history = new File(directory, "backups.json");
    }

    public boolean local() {
        return new RemoteDataStore(directory).isLocal();
    }

    public JSONObject prepare(String text) {
        JSONObject out = new JSONObject();
        out.put("id", RemoteCrypto.nonce());
        out.put("at", System.currentTimeMillis());
        out.put("revision", RemoteCrypto.sha256(text));
        out.put("ciphertext", crypto.backup(text));
        return out;
    }

    public synchronized void commit(JSONObject backup) {
        if (local()) {
            new RemoteDataStore(directory).commitBackup(backup);
            return;
        }
        try {
            List<JSONObject> backups = new ArrayList<>(read());
            final String id = backup.getString("id");
            backups.removeIf(b -> id != null && id.equals(b.getString("id")));
            backups.add(backup);
            while (backups.size() > 2) backups.remove(0);
            RemoteCrypto.atomic(history, JSON.toJSONString(backups));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public synchronized List<JSONObject> read() {
        try {
            if (local()) {
                List<JSONObject> out = new ArrayList<>();
                for (JSONObject entry : new RemoteDataStore(directory).backupEntries()) {
                    JSONObject o = new JSONObject();
                    o.put("id", entry.getString("id"));
                    o.put("at", entry.getLongValue("created_at"));
                    o.put("revision", entry.getString("revision"));
                    o.put("ciphertext", entry.getString("ciphertext"));
                    out.add(o);
                }
                return out;
            }
            if (!history.isFile()) return new ArrayList<>();
            if (history.length() > 1600000) throw new IllegalArgumentException("备份历史超限");
            String text = new String(Files.readAllBytes(history.toPath()), StandardCharsets.UTF_8);
            JSONArray array = JSON.parseArray(text);
            List<JSONObject> out = new ArrayList<>();
            if (array != null) {
                for (int i = 0; i < array.size(); i++) {
                    Object item = array.get(i);
                    if (item instanceof JSONObject) out.add((JSONObject) item);
                }
            }
            List<JSONObject> last = out.subList(Math.max(0, out.size() - 2), out.size());
            return new ArrayList<>(last);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public List<Map<String, Object>> metadata() {
        List<Map<String, Object>> out = new ArrayList<>();
        List<JSONObject> backups = read();
        for (int i = backups.size() - 1; i >= 0; i--) {
            JSONObject b = backups.get(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", b.getString("id"));
            m.put("created_at", b.getLongValue("at"));
            m.put("revision", b.getString("revision"));
            out.add(m);
        }
        return out;
    }

    public JSONObject receipt(String id) {
        if (!ID.matcher(id).matches()) throw new IllegalArgumentException("回执 ID 不合法");
        File file = new File(directory, "receipts/" + id + ".json");
        if (!file.isFile()) return null;
        if (file.length() > 786432) throw new IllegalArgumentException("回执超限");
        try {
            return JSON.parseObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public synchronized void record(String id, JSONObject result) {
        if (!ID.matcher(id).matches()) throw new IllegalArgumentException("回执 ID 不合法");
        try {
            File target = new File(directory, "receipts/" + id + ".json");
            String text = result.toJSONString();
            if (text.getBytes(StandardCharsets.UTF_8).length > 786432) throw new IllegalArgumentException("回执超限");
            RemoteCrypto.atomic(target, text);
            File[] files = target.getParentFile().listFiles();
            List<File> list = new ArrayList<>();
            if (files != null) {
                for (File f : files) {
                    if (f.isFile() && f.getName().endsWith(".json")) list.add(f);
                }
            }
            list.sort(Comparator.comparingLong(File::lastModified).reversed());
            long size = 0;
            for (int i = 0; i < list.size(); i++) {
                size += list.get(i).length();
                if (i >= 16 || size > 2L * 1024 * 1024) list.get(i).delete();
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public void acknowledge(String id) {
        if (ID.matcher(id).matches()) new File(directory, "receipts/" + id + ".json").delete();
    }

    public List<JSONObject> pending() {
        int[] budget = {850000};
        List<JSONObject> out = new ArrayList<>();
        File dir = new File(directory, "receipts");
        File[] files = dir.listFiles();
        if (files == null) return out;
        List<File> list = new ArrayList<>(Arrays.asList(files));
        list.removeIf(f -> !f.isFile() || !f.getName().endsWith(".json"));
        list.sort(Comparator.comparingLong(File::lastModified));
        int count = 0;
        for (File f : list) {
            if (count >= 16) break;
            count++;
            if (f.length() > budget[0]) continue;
            try {
                JSONObject obj = JSON.parseObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                budget[0] -= (int) f.length();
                out.add(obj);
            } catch (Throwable ignored) { }
            if (out.size() >= 4) break;
        }
        return out;
    }
}
