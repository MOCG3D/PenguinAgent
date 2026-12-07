package agent.storage;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

/**
 * SQLite 状态存储（可选后端）（Java 手写版，原 Kotlin object 语义 1:1）。
 *
 * INI 文件仍然照常写盘；SQLite 作为优先数据源（storage.type=sqlite 时优先从库读）。
 * 所有异常都不抛出调用链：写失败仅记日志，内存快照仍是权威。
 */
public final class SqliteStateStore {
    private static final int SCHEMA_VERSION = 1;
    private static final ReentrantLock LOCK = new ReentrantLock();
    private static Connection CONNECTION = null;
    private static boolean AVAILABLE = false;

    private SqliteStateStore() { }

    /** 绑定行（原 KT data class）。 */
    public static final class BindingRow {
        public final List<String> playerNames;
        public final String qqMode;
        public final String mcMode;
        public final String qqUsername;
        public final List<String> lockedNames;

        public BindingRow(List<String> playerNames, String qqMode, String mcMode, String qqUsername) {
            this(playerNames, qqMode, mcMode, qqUsername, new java.util.ArrayList<>());
        }

        public BindingRow(List<String> playerNames, String qqMode, String mcMode,
                          String qqUsername, List<String> lockedNames) {
            this.playerNames = playerNames;
            this.qqMode = qqMode;
            this.mcMode = mcMode;
            this.qqUsername = qqUsername;
            this.lockedNames = lockedNames;
        }

        public List<String> getPlayerNames() { return playerNames; }
        public String getQqMode() { return qqMode; }
        public String getMcMode() { return mcMode; }
        public String getQqUsername() { return qqUsername; }
        public List<String> getLockedNames() { return lockedNames; }
    }

    public interface LogSink {
        void log(String message);
    }

    public static boolean open(File dataDirectory, LogSink logWarning, LogSink logInfo) {
        LOCK.lock();
        try {
            if (AVAILABLE) return true;
            Connection candidate = null;
            try {
                File file = new File(dataDirectory, "storage.db");
                if (file.getParentFile() != null) file.getParentFile().mkdirs();
                try { Class.forName("org.sqlite.JDBC"); } catch (Throwable ignored) { }
                Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
                candidate = conn;
                conn.setAutoCommit(true);
                try (Statement st = conn.createStatement()) {
                    st.execute("PRAGMA journal_mode=WAL");
                    st.execute("PRAGMA synchronous=NORMAL");
                    st.execute("PRAGMA busy_timeout=5000");
                    st.execute("PRAGMA cache_size=-4096");
                    st.execute("CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)");
                    st.execute("CREATE TABLE IF NOT EXISTS kv_sections ("
                        + "section TEXT NOT NULL, key TEXT NOT NULL, value TEXT NOT NULL, "
                        + "PRIMARY KEY (section, key))");
                    st.execute("CREATE TABLE IF NOT EXISTS user_bindings ("
                        + "openid TEXT PRIMARY KEY, player_names TEXT NOT NULL, "
                        + "qq_mode TEXT NOT NULL, mc_mode TEXT NOT NULL, qq_username TEXT NOT NULL DEFAULT '', "
                        + "locked_names TEXT NOT NULL DEFAULT '')");
                }
                int schema = 0;
                try (PreparedStatement q = conn.prepareStatement("SELECT v FROM meta WHERE k='schema-version'")) {
                    try (ResultSet r = q.executeQuery()) {
                        if (r.next()) {
                            try { schema = Integer.parseInt(r.getString(1)); } catch (Exception ignored) { }
                        }
                    }
                }
                if (schema > SCHEMA_VERSION) {
                    throw new IllegalStateException("数据库结构 " + schema + " 高于当前可读版本 " + SCHEMA_VERSION + "，未降写数据库");
                }
                CONNECTION = conn;
                AVAILABLE = true;
                if (logInfo != null) logInfo.log("SQLite 存储已启用: " + file.getName());
                return true;
            } catch (Throwable error) {
                try { if (candidate != null) candidate.close(); } catch (Exception ignored) { }
                if (logWarning != null) logWarning.log("SQLite 存储初始化失败（回退到文件存储）: " + error.getMessage());
                AVAILABLE = false;
                return false;
            }
        } finally {
            LOCK.unlock();
        }
    }

    public static boolean isAvailable() {
        return AVAILABLE;
    }

    public static void close() {
        LOCK.lock();
        try {
            try { if (CONNECTION != null) CONNECTION.close(); } catch (Exception ignored) { }
            CONNECTION = null;
            AVAILABLE = false;
        } finally {
            LOCK.unlock();
        }
    }

    /** 读取一个 section 的全部键值。 */
    public static LinkedHashMap<String, String> readSection(String section) {
        LOCK.lock();
        try {
            LinkedHashMap<String, String> out = new LinkedHashMap<>();
            if (!AVAILABLE) return out;
            try {
                if (CONNECTION != null) {
                    try (PreparedStatement st = CONNECTION.prepareStatement(
                            "SELECT key, value FROM kv_sections WHERE section = ?")) {
                        st.setString(1, section);
                        try (ResultSet rs = st.executeQuery()) {
                            while (rs.next()) {
                                String v = rs.getString(2);
                                out.put(rs.getString(1), v != null ? v : "");
                            }
                        }
                    }
                }
            } catch (Throwable ignored) { }
            return out;
        } finally {
            LOCK.unlock();
        }
    }

    private interface SqlBlock {
        void run(Connection conn) throws Exception;
    }

    private static boolean transaction(SqlBlock block) {
        LOCK.lock();
        try {
            Connection conn = CONNECTION;
            if (conn == null || !AVAILABLE) return false;
            try {
                conn.setAutoCommit(false);
                block.run(conn);
                conn.commit();
                return true;
            } catch (Throwable t) {
                try { conn.rollback(); } catch (Exception ignored) { }
                return false;
            } finally {
                try { conn.setAutoCommit(true); } catch (Exception ignored) { }
            }
        } finally {
            LOCK.unlock();
        }
    }

    private static void replaceSection(Connection conn, String section, Map<String, String> values) throws Exception {
        try (PreparedStatement st = conn.prepareStatement("DELETE FROM kv_sections WHERE section=?")) {
            st.setString(1, section);
            st.executeUpdate();
        }
        try (PreparedStatement st = conn.prepareStatement(
                "INSERT INTO kv_sections(section,key,value)VALUES(?,?,?)")) {
            for (Map.Entry<String, String> e : values.entrySet()) {
                st.setString(1, section);
                st.setString(2, e.getKey());
                st.setString(3, e.getValue());
                st.addBatch();
            }
            st.executeBatch();
        }
    }

    private static void replaceBindings(Connection conn, Map<String, BindingRow> bindings) throws Exception {
        try (Statement st = conn.createStatement()) {
            st.executeUpdate("DELETE FROM user_bindings");
        }
        try (PreparedStatement st = conn.prepareStatement(
                "INSERT INTO user_bindings(openid,player_names,qq_mode,mc_mode,qq_username,locked_names)VALUES(?,?,?,?,?,?)")) {
            for (Map.Entry<String, BindingRow> e : bindings.entrySet()) {
                BindingRow row = e.getValue();
                st.setString(1, e.getKey());
                st.setString(2, String.join(",", row.playerNames));
                st.setString(3, row.qqMode);
                st.setString(4, row.mcMode);
                st.setString(5, row.qqUsername);
                st.setString(6, String.join(",", row.lockedNames));
                st.addBatch();
            }
            st.executeBatch();
        }
    }

    public static boolean writeSection(String section, Map<String, String> values) {
        return transaction(conn -> replaceSection(conn, section, values));
    }

    public static boolean writeBindings(Map<String, BindingRow> bindings) {
        return transaction(conn -> replaceBindings(conn, bindings));
    }

    /** One transaction for all state tables: errors never commit half a snapshot. */
    public static boolean writeSnapshot(Map<String, Map<String, String>> sections, Map<String, BindingRow> bindings) {
        return transaction(conn -> {
            for (Map.Entry<String, Map<String, String>> e : sections.entrySet()) {
                replaceSection(conn, e.getKey(), e.getValue());
            }
            replaceBindings(conn, bindings);
            try (PreparedStatement st = conn.prepareStatement("INSERT OR REPLACE INTO meta(k,v)VALUES(?,?)")) {
                st.setString(1, "schema-version");
                st.setString(2, String.valueOf(SCHEMA_VERSION));
                st.addBatch();
                st.setString(1, "state-initialized");
                st.setString(2, "1");
                st.addBatch();
                st.executeBatch();
            }
        });
    }

    public static boolean hasState() {
        LOCK.lock();
        try {
            Connection conn = CONNECTION;
            if (conn == null) return false;
            try (Statement st = conn.createStatement()) {
                try (ResultSet rs = st.executeQuery(
                        "SELECT 1 FROM meta WHERE k='state-initialized' AND v='1' "
                            + "UNION ALL SELECT 1 FROM kv_sections "
                            + "UNION ALL SELECT 1 FROM user_bindings LIMIT 1")) {
                    return rs.next();
                }
            }
        } catch (Throwable t) {
            return false;
        } finally {
            LOCK.unlock();
        }
    }

    public static LinkedHashMap<String, BindingRow> readBindings() {
        LOCK.lock();
        try {
            LinkedHashMap<String, BindingRow> out = new LinkedHashMap<>();
            if (!AVAILABLE) return out;
            try {
                if (CONNECTION != null) {
                    try (PreparedStatement st = CONNECTION.prepareStatement(
                            "SELECT openid, player_names, qq_mode, mc_mode, qq_username, locked_names FROM user_bindings")) {
                        try (ResultSet rs = st.executeQuery()) {
                            while (rs.next()) {
                                String namesRaw = rs.getString(2) != null ? rs.getString(2) : "";
                                String lockedRaw = rs.getString(6) != null ? rs.getString(6) : "";
                                out.put(rs.getString(1), new BindingRow(
                                    splitNonEmpty(namesRaw),
                                    rs.getString(3) != null ? rs.getString(3) : "QQ",
                                    rs.getString(4) != null ? rs.getString(4) : "MC",
                                    rs.getString(5) != null ? rs.getString(5) : "",
                                    splitNonEmpty(lockedRaw)));
                            }
                        }
                    }
                }
            } catch (Throwable ignored) { }
            return out;
        } finally {
            LOCK.unlock();
        }
    }

    private static List<String> splitNonEmpty(String raw) {
        List<String> out = new java.util.ArrayList<>();
        for (String part : raw.split(",")) {
            if (!part.isEmpty()) out.add(part);
        }
        return out;
    }
}
