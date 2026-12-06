package agent.remote;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Encrypted server-local owner data; source files remain untouched until an explicit commit. */
public final class RemoteDataStore {
    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();
    private static final byte[] AAD = "HuHoBot-public-data-v1".getBytes(StandardCharsets.UTF_8);

    private final File directory;
    private final File active;
    private final File staged;
    private final File mode;
    private final File keyFile;
    private final Object lock;

    public RemoteDataStore(File directory) {
        try {
            this.directory = directory;
            this.active = new File(directory, "public-data.enc");
            this.staged = new File(directory, "public-data.prepare.enc");
            this.mode = new File(directory, "storage-mode");
            this.keyFile = new File(directory, "public-data-key");
            this.lock = LOCKS.computeIfAbsent(directory.getCanonicalFile().getPath(), k -> new Object());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static JSONObject empty() {
        JSONObject out = new JSONObject();
        out.put("schema", 1);
        out.put("feedback", new JSONArray());
        out.put("backups", new JSONArray());
        out.put("publicity", new JSONObject());
        return out;
    }

    public boolean isLocal() {
        try {
            return mode.isFile() && new String(Files.readAllBytes(mode.toPath()), StandardCharsets.UTF_8).trim().equals("local");
        } catch (Exception e) {
            return false;
        }
    }

    private byte[] key() {
        try {
            directory.mkdirs();
            if (!keyFile.isFile()) {
                if (active.exists() || staged.exists()) {
                    throw new IllegalArgumentException("本地数据密钥缺失，拒绝覆盖或重建现有数据");
                }
                byte[] bytes = new byte[32];
                new SecureRandom().nextBytes(bytes);
                RemoteCrypto.atomic(keyFile, RemoteCrypto.b64(bytes));
                try {
                    Files.setPosixFilePermissions(keyFile.toPath(),
                        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                } catch (Throwable ignored) { }
            }
            byte[] out = RemoteCrypto.unb64(
                new String(Files.readAllBytes(keyFile.toPath()), StandardCharsets.UTF_8).trim());
            if (out.length != 32) throw new IllegalArgumentException("密钥长度不合法");
            return out;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String seal(String text) {
        if (text.getBytes(StandardCharsets.UTF_8).length > 2 * 1024 * 1024) {
            throw new IllegalArgumentException("数据超过上限");
        }
        try {
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key(), "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(AAD);
            return "v1:" + RemoteCrypto.b64(iv) + ":" + RemoteCrypto.b64(cipher.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private String open(String text) {
        String[] parts = text.split(":");
        if (parts.length != 3 || !"v1".equals(parts[0])) throw new IllegalArgumentException("密文格式不合法");
        try {
            byte[] iv = RemoteCrypto.unb64(parts[1]);
            if (iv.length != 12) throw new IllegalArgumentException("IV 长度不合法");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key(), "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(AAD);
            String out = new String(cipher.doFinal(RemoteCrypto.unb64(parts[2])), StandardCharsets.UTF_8);
            if (out.getBytes(StandardCharsets.UTF_8).length > 2 * 1024 * 1024) {
                throw new IllegalArgumentException("数据超过上限");
            }
            return out;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void atomic(File file, String text) {
        try {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            java.nio.file.Path temp = Files.createTempFile(parent.toPath(), file.getName(), ".tmp");
            try {
                try {
                    Files.setPosixFilePermissions(temp,
                        java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
                } catch (Throwable ignored) { }
                Files.write(temp, text.getBytes(StandardCharsets.UTF_8));
                try {
                    Files.move(temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(temp, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public JSONObject read() {
        synchronized (lock) {
            return readInstanceFile(active);
        }
    }

    private JSONObject readInstanceFile(File file) {
        try {
            if (!file.isFile()) return empty();
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            JSONObject out = JSON.parseObject(open(text));
            if (out == null || out.getIntValue("schema") != 1) throw new IllegalArgumentException("schema 不合法");
            return out;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public JSONObject prepare(String packageJson, String expectedHash) {
        synchronized (lock) {
            if (isLocal()) throw new IllegalArgumentException("本地存储已经启用；拒绝覆盖当前本地数据");
            int size = packageJson.getBytes(StandardCharsets.UTF_8).length;
            if (size < 2 || size > 900_000) throw new IllegalArgumentException("迁移包超过安全上限");
            if (expectedHash == null || !expectedHash.matches("[a-f0-9]{64}")
                    || !RemoteCrypto.sha256(packageJson).equals(expectedHash)) {
                throw new IllegalArgumentException("迁移包校验失败");
            }
            JSONObject incoming = JSON.parseObject(packageJson);
            if (incoming.getIntValue("schema") != 1) throw new IllegalArgumentException("schema 不合法");
            JSONArray feedback = incoming.getJSONArray("feedback");
            if (feedback == null) feedback = new JSONArray();
            JSONArray backups = incoming.getJSONArray("backups");
            if (backups == null) backups = new JSONArray();
            if (feedback.size() > 10000 || backups.size() > 2) throw new IllegalArgumentException("迁移包规模超限");
            for (Object raw : feedback) {
                if (!(raw instanceof JSONObject)) throw new IllegalArgumentException("反馈记录格式无效");
                JSONObject row = (JSONObject) raw;
                String id = row.getString("id");
                if (id == null || !id.matches("[a-f0-9]{32}")) throw new IllegalArgumentException("反馈 ID 不合法");
                String title = row.getString("title") == null ? "" : row.getString("title");
                if (title.length() < 3 || title.length() > 100) throw new IllegalArgumentException("反馈标题长度不合法");
                String body = row.getString("body") == null ? "" : row.getString("body");
                if (body.length() < 10 || body.length() > 8000) throw new IllegalArgumentException("反馈正文长度不合法");
                String state = row.getString("state");
                if (!"open".equals(state) && !"resolved".equals(state) && !"conflict".equals(state)) {
                    throw new IllegalArgumentException("反馈状态不合法");
                }
            }
            for (Object raw : backups) {
                if (!(raw instanceof JSONObject)) throw new IllegalArgumentException("备份记录格式无效");
                JSONObject row = (JSONObject) raw;
                String id = row.getString("id");
                if (id == null || !id.matches("[A-Za-z0-9_-]{16,80}")) throw new IllegalArgumentException("备份 ID 不合法");
                String restored = new RemoteCrypto(directory).restore(row.getString("ciphertext"));
                if (!RemoteCrypto.sha256(restored).equals(row.getString("revision"))) {
                    throw new IllegalArgumentException("配置备份校验失败");
                }
            }
            JSONObject prior = readInstanceFile(active);
            JSONArray priorFeedback = prior.getJSONArray("feedback");
            if (priorFeedback == null) priorFeedback = new JSONArray();
            Map<String, JSONObject> byId = new LinkedHashMap<>();
            for (Object o : priorFeedback) {
                if (o instanceof JSONObject) byId.put(((JSONObject) o).getString("id"), (JSONObject) o);
            }
            for (Object o : feedback) {
                if (!(o instanceof JSONObject)) continue;
                JSONObject inc = (JSONObject) o;
                JSONObject old = byId.get(inc.getString("id"));
                if (old != null && !old.toJSONString().equals(inc.toJSONString())) {
                    throw new IllegalArgumentException("同一反馈标识内容不一致");
                }
                byId.putIfAbsent(inc.getString("id"), inc);
            }
            if (byId.size() > 10000) throw new IllegalArgumentException("迁移后的反馈数量超过安全上限，源数据保持不变");
            List<JSONObject> sortedFeedback = new ArrayList<>(byId.values());
            sortedFeedback.sort(Comparator.comparingLong((JSONObject o) -> o.getLongValue("created_at")).reversed());
            JSONArray mergedFeedback = new JSONArray();
            mergedFeedback.addAll(sortedFeedback);
            // 合并备份：prior + incoming，按 id 去重，按 created_at 倒序取前 2
            Map<String, JSONObject> backupMap = new LinkedHashMap<>();
            JSONArray priorBackups = prior.getJSONArray("backups");
            if (priorBackups != null) {
                for (Object o : priorBackups) {
                    if (o instanceof JSONObject) backupMap.put(((JSONObject) o).getString("id"), (JSONObject) o);
                }
            }
            for (Object o : backups) {
                if (o instanceof JSONObject) backupMap.put(((JSONObject) o).getString("id"), (JSONObject) o);
            }
            List<JSONObject> sortedBackups = new ArrayList<>(backupMap.values());
            sortedBackups.sort(Comparator.comparingLong((JSONObject o) -> o.getLongValue("created_at")).reversed());
            while (sortedBackups.size() > 2) sortedBackups.remove(sortedBackups.size() - 1);
            JSONArray mergedBackups = new JSONArray();
            mergedBackups.addAll(sortedBackups);
            JSONObject publicity = new JSONObject();
            JSONObject priorPublicity = prior.getJSONObject("publicity");
            if (priorPublicity != null) publicity.putAll(priorPublicity);
            JSONObject incomingPublicity = incoming.getJSONObject("publicity");
            if (incomingPublicity != null) publicity.putAll(incomingPublicity);
            JSONObject combined = new JSONObject();
            combined.put("schema", 1);
            combined.put("feedback", mergedFeedback);
            combined.put("backups", mergedBackups);
            combined.put("publicity", publicity);
            combined.put("migrationSourceSha256", expectedHash);
            String serialized = combined.toJSONString();
            if (serialized.getBytes(StandardCharsets.UTF_8).length > 2 * 1024 * 1024) {
                throw new IllegalArgumentException("合并后的本地数据超过存储上限，源数据保持不变");
            }
            String digest = RemoteCrypto.sha256(serialized);
            atomic(staged, seal(serialized));
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("sourceSha256", expectedHash);
            out.put("sha256", digest);
            out.put("feedback", combined.getJSONArray("feedback").size());
            out.put("backups", combined.getJSONArray("backups").size());
            out.put("bytes", serialized.getBytes(StandardCharsets.UTF_8).length);
            return out;
        }
    }

    public JSONObject activate(String expectedHash) {
        synchronized (lock) {
            if (isLocal()) throw new IllegalArgumentException("本地存储已经启用");
            if (!staged.isFile()) throw new IllegalArgumentException("没有待提交的迁移");
            JSONObject value = readInstanceFile(staged);
            String text = value.toJSONString();
            if (!RemoteCrypto.sha256(text).equals(expectedHash)) throw new IllegalArgumentException("已暂存数据校验失败");
            try {
                atomic(active, new String(Files.readAllBytes(staged.toPath()), StandardCharsets.UTF_8));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            atomic(mode, "local\n");
            staged.delete();
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("mode", "local");
            out.put("sourceSha256", value.getString("migrationSourceSha256") == null ? "" : value.getString("migrationSourceSha256"));
            out.put("sha256", expectedHash);
            out.put("feedback", value.getJSONArray("feedback").size());
            out.put("backups", value.getJSONArray("backups").size());
            return out;
        }
    }

    public JSONObject cancel(String expectedHash) {
        synchronized (lock) {
            if (staged.isFile()) {
                JSONObject pending = readInstanceFile(staged);
                if (!RemoteCrypto.sha256(pending.toJSONString()).equals(expectedHash)) {
                    throw new IllegalArgumentException("待取消迁移校验不匹配");
                }
                staged.delete();
            }
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("cancelled", true);
            return out;
        }
    }

    public JSONObject report() {
        synchronized (lock) {
            JSONObject data = readInstanceFile(active);
            JSONObject publicity = data.getJSONObject("publicity");
            if (publicity == null) publicity = new JSONObject();
            JSONObject approved = publicity.getJSONObject("approved");
            if (approved == null) approved = new JSONObject();
            JSONObject out = new JSONObject();
            out.put("mode", isLocal() ? "local" : "cloud");
            out.put("sha256", RemoteCrypto.sha256(data.toJSONString()));
            JSONArray feedback = data.getJSONArray("feedback");
            JSONArray backups = data.getJSONArray("backups");
            out.put("feedbackCount", feedback == null ? 0 : feedback.size());
            out.put("backupCount", backups == null ? 0 : backups.size());
            if (approved.getBooleanValue("enabled")) {
                JSONObject pub = new JSONObject();
                for (String key : new String[]{"enabled", "name", "summary", "address", "category", "tags",
                    "mainTags", "markdown", "html", "icon", "banner", "background", "showOnline",
                    "showPerformance", "showPlayers", "showChat", "feedbackEnabled"}) {
                    Object v = approved.get(key);
                    if (v != null) pub.put(key, v);
                }
                out.put("publicity", pub);
            }
            return out;
        }
    }

    public JSONArray publicFeedback() {
        synchronized (lock) {
            JSONArray all = readInstanceFile(active).getJSONArray("feedback");
            if (all == null) all = new JSONArray();
            List<JSONObject> items = new ArrayList<>();
            for (Object o : all) if (o instanceof JSONObject) items.add((JSONObject) o);
            items.sort(Comparator.comparingLong((JSONObject o) -> o.getLongValue("created_at")).reversed());
            JSONArray out = new JSONArray();
            for (int i = 0; i < Math.min(20, items.size()); i++) out.add(items.get(i));
            return out;
        }
    }

    public List<JSONObject> backupEntries() {
        synchronized (lock) {
            JSONArray backups = readInstanceFile(active).getJSONArray("backups");
            if (backups == null) backups = new JSONArray();
            List<JSONObject> items = new ArrayList<>();
            for (Object o : backups) if (o instanceof JSONObject) items.add((JSONObject) o);
            items.sort(Comparator.comparingLong((JSONObject o) -> o.getLongValue("created_at")).reversed());
            return items.subList(0, Math.min(2, items.size()));
        }
    }

    public void commitBackup(JSONObject backup) {
        synchronized (lock) {
            if (!isLocal()) throw new IllegalArgumentException("本地存储尚未启用");
            JSONObject data = readInstanceFile(active);
            JSONArray backups = data.getJSONArray("backups");
            if (backups == null) backups = new JSONArray();
            List<JSONObject> list = new ArrayList<>();
            for (Object o : backups) if (o instanceof JSONObject) list.add((JSONObject) o);
            final String id = backup.getString("id");
            list.removeIf(b -> id != null && id.equals(b.getString("id")));
            JSONObject entry = new JSONObject();
            entry.put("id", backup.getString("id"));
            entry.put("created_at", backup.getLongValue("at"));
            entry.put("revision", backup.getString("revision"));
            entry.put("ciphertext", backup.getString("ciphertext"));
            list.add(entry);
            list.sort(Comparator.comparingLong((JSONObject o) -> o.getLongValue("created_at")).reversed());
            while (list.size() > 2) list.remove(list.size() - 1);
            JSONArray out = new JSONArray();
            out.addAll(list);
            data.put("backups", out);
            atomic(active, seal(data.toJSONString()));
        }
    }

    public JSONObject feedback() {
        return feedback(new JSONObject());
    }

    public JSONObject feedback(JSONObject query) {
        synchronized (lock) {
            JSONArray all = readInstanceFile(active).getJSONArray("feedback");
            if (all == null) all = new JSONArray();
            String id = query.getString("id");
            if (id != null && !id.trim().isEmpty()) {
                JSONObject item = null;
                for (Object o : all) {
                    if (o instanceof JSONObject && id.equals(((JSONObject) o).getString("id"))) {
                        item = (JSONObject) o;
                        break;
                    }
                }
                if (item == null) {
                    JSONObject out = new JSONObject();
                    out.put("ok", false);
                    out.put("error", "反馈不存在");
                    return out;
                }
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("item", item);
                return out;
            }
            int offset = Math.min(Math.max(query.getIntValue("offset"), 0), 10000);
            int limit = query.getIntValue("limit");
            if (limit <= 0) limit = 30;
            limit = Math.min(limit, 50);
            List<JSONObject> items = new ArrayList<>();
            for (Object o : all) if (o instanceof JSONObject) items.add((JSONObject) o);
            items.sort(Comparator.comparingLong((JSONObject o) -> o.getLongValue("created_at")).reversed());
            JSONArray page = new JSONArray();
            for (int i = offset; i < Math.min(offset + limit, items.size()); i++) page.add(items.get(i));
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("total", items.size());
            out.put("items", page);
            out.put("next", offset + limit < items.size() ? offset + limit : null);
            return out;
        }
    }

    public JSONObject writeFeedback(JSONObject args) {
        synchronized (lock) {
            if (!isLocal()) throw new IllegalArgumentException("服务器本地存储尚未启用");
            JSONObject data = readInstanceFile(active);
            JSONArray all = data.getJSONArray("feedback");
            if (all == null) all = new JSONArray();
            String action = args.getString("action");
            if (action == null) action = "create";
            if ("create".equals(action)) {
                if (all.size() >= 10000) throw new IllegalArgumentException("反馈数量已达服务器本地维护上限");
                String title = trimOrEmpty(args.getString("title"));
                String body = trimOrEmpty(args.getString("body"));
                String author = trimOrEmpty(args.getString("author"));
                if (author.isEmpty()) author = "访客";
                if (title.length() < 3 || title.length() > 100 || body.length() < 10
                        || body.length() > 8000 || author.isEmpty() || author.length() > 32) {
                    throw new IllegalArgumentException("反馈字段长度不合法");
                }
                String id = RemoteCrypto.nonce();
                long now = System.currentTimeMillis();
                JSONObject item = new JSONObject();
                item.put("id", id);
                item.put("title", title);
                item.put("body", body);
                item.put("author", author);
                item.put("state", "open");
                item.put("created_at", now);
                item.put("updated_at", now);
                all.add(item);
                data.put("feedback", all);
                atomic(active, seal(data.toJSONString()));
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("item", item);
                return out;
            }
            if ("update".equals(action) || "delete".equals(action)) {
                String id = args.getString("id");
                if (id == null) throw new IllegalArgumentException("反馈标识缺失");
                JSONObject current = null;
                for (Object o : all) {
                    if (o instanceof JSONObject && id.equals(((JSONObject) o).getString("id"))) {
                        current = (JSONObject) o;
                        break;
                    }
                }
                if (current == null) throw new IllegalArgumentException("反馈不存在");
                if ("delete".equals(action)) {
                    all.remove(current);
                    data.put("feedback", all);
                } else {
                    String comment = args.getString("comment");
                    String state = args.getString("state");
                    if (state == null && comment == null) throw new IllegalArgumentException("缺少要更新的字段");
                    if (state != null) {
                        if (!"open".equals(state) && !"resolved".equals(state) && !"conflict".equals(state)) {
                            throw new IllegalArgumentException("状态不合法");
                        }
                        current.put("state", state);
                    }
                    if (comment != null) {
                        if (comment.length() > 500) throw new IllegalArgumentException("评论最长 500 字");
                        if (comment.trim().isEmpty()) current.remove("comment");
                        else current.put("comment", comment);
                    }
                    current.put("updated_at", System.currentTimeMillis());
                }
                atomic(active, seal(data.toJSONString()));
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("item", current);
                return out;
            }
            throw new IllegalArgumentException("不支持的反馈操作");
        }
    }

    public JSONObject savePublicity(JSONObject value, int revision) {
        synchronized (lock) {
            if (!isLocal()) throw new IllegalArgumentException("服务器本地存储尚未启用");
            JSONObject data = readInstanceFile(active);
            if (data.getIntValue("publicityRevision") != revision) {
                throw new IllegalArgumentException("宣传草稿已变化，请刷新后重试");
            }
            data.put("publicity", value);
            data.put("publicityRevision", revision + 1);
            atomic(active, seal(data.toJSONString()));
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("revision", revision + 1);
            out.put("publicity", value);
            return out;
        }
    }

    private static String trimOrEmpty(String s) {
        return s == null ? "" : s.trim();
    }
}
