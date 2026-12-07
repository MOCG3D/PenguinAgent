package agent.render;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;
import kotlin.Triple;

/**
 * 玩家活跃数据存储（在线日历 / 打卡 / 累计击杀死亡）。
 * 独立单连接 SQLite（WAL），全部写入走单线程执行器；异常内部消化。
 */
public class ActivityStore {
    private final File file;
    private final ReentrantLock lock = new ReentrantLock();
    private Connection connection;
    private ExecutorService worker;
    private long installAt;
    /** 最近一次启动失败原因（诊断用；生产中启动失败是静默降级）。 */
    private String lastStartError;
    /** 在线会话开始时间（内存，崩溃丢失上限=心跳间隔）。 */
    private final ConcurrentHashMap<String, Long> sessionStarts = new ConcurrentHashMap<>();

    public ActivityStore(File file) {
        this.file = file;
    }

    /** 单条最近事件（原 KT data class）。 */
    public static final class RecentEvent {
        public final long ts;
        public final String kind;
        public final String detail;

        public RecentEvent(long ts, String kind, String detail) {
            this.ts = ts;
            this.kind = kind == null ? "" : kind;
            this.detail = detail == null ? "" : detail;
        }

        public long getTs() { return ts; }
        public String getKind() { return kind; }
        public String getDetail() { return detail; }
    }

    /** 玩家快照（原 KT data class，19 参位置化构造）。 */
    public static final class Snapshot {
        public final Set<LocalDate> signedDays;
        public final int totalDays;
        public final int monthDays;
        public final int streakDays;
        public final int kills;
        public final int deaths;
        public final int expLevel;
        public final double expProgress;
        public final String title;
        public final String suffix;
        public final long installAt;
        public final double health;
        public final double maxHealth;
        public final String permGroup;
        public final long firstSeen;
        public final String topWeapon;
        public final long playtimeTotalSec;
        public final long playtimeTodaySec;
        public final long playtimeWeekSec;
        public final List<RecentEvent> recentEvents;

        public Snapshot(Set<LocalDate> signedDays, int totalDays, int monthDays, int streakDays,
                        int kills, int deaths, int expLevel, double expProgress, String title, String suffix,
                        long installAt, double health, double maxHealth, String permGroup, long firstSeen,
                        String topWeapon, long playtimeTotalSec, long playtimeTodaySec, long playtimeWeekSec,
                        List<RecentEvent> recentEvents) {
            this.signedDays = signedDays;
            this.totalDays = totalDays;
            this.monthDays = monthDays;
            this.streakDays = streakDays;
            this.kills = kills;
            this.deaths = deaths;
            this.expLevel = expLevel;
            this.expProgress = expProgress;
            this.title = title == null ? "" : title;
            this.suffix = suffix == null ? "" : suffix;
            this.installAt = installAt;
            this.health = health;
            this.maxHealth = maxHealth;
            this.permGroup = permGroup == null ? "" : permGroup;
            this.firstSeen = firstSeen;
            this.topWeapon = topWeapon;
            this.playtimeTotalSec = playtimeTotalSec;
            this.playtimeTodaySec = playtimeTodaySec;
            this.playtimeWeekSec = playtimeWeekSec;
            this.recentEvents = recentEvents == null ? new ArrayList<>() : recentEvents;
        }

        public Set<LocalDate> getSignedDays() { return signedDays; }
        public int getTotalDays() { return totalDays; }
        public int getMonthDays() { return monthDays; }
        public int getStreakDays() { return streakDays; }
        public int getKills() { return kills; }
        public int getDeaths() { return deaths; }
        public int getExpLevel() { return expLevel; }
        public double getExpProgress() { return expProgress; }
        public String getTitle() { return title; }
        public String getSuffix() { return suffix; }
        public long getInstallAt() { return installAt; }
        public double getHealth() { return health; }
        public double getMaxHealth() { return maxHealth; }
        public String getPermGroup() { return permGroup; }
        public long getFirstSeen() { return firstSeen; }
        public String getTopWeapon() { return topWeapon; }
        public long getPlaytimeTotalSec() { return playtimeTotalSec; }
        public long getPlaytimeTodaySec() { return playtimeTodaySec; }
        public long getPlaytimeWeekSec() { return playtimeWeekSec; }
        public List<RecentEvent> getRecentEvents() { return recentEvents; }
    }

    public String getLastStartError() { return lastStartError; }

    public synchronized void start() {
        if (connection != null) return;
        try {
            if (file.getParentFile() != null) file.getParentFile().mkdirs();
            try { Class.forName("org.sqlite.JDBC"); } catch (Throwable ignored) { }
            Connection conn = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
            conn.setAutoCommit(true);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=NORMAL");
                st.execute("PRAGMA busy_timeout=5000");
                st.execute("CREATE TABLE IF NOT EXISTS player_days(uuid TEXT NOT NULL, day TEXT NOT NULL, PRIMARY KEY(uuid,day))");
                st.execute("CREATE TABLE IF NOT EXISTS player_stats(uuid TEXT PRIMARY KEY, name TEXT DEFAULT '', kills INTEGER NOT NULL DEFAULT 0, deaths INTEGER NOT NULL DEFAULT 0, exp_level INTEGER NOT NULL DEFAULT 0, exp_progress REAL NOT NULL DEFAULT 0, title TEXT DEFAULT '', suffix TEXT DEFAULT '', updated_at INTEGER NOT NULL DEFAULT 0)");
                st.execute("CREATE TABLE IF NOT EXISTS activity_meta(k TEXT PRIMARY KEY, v TEXT NOT NULL)");
                st.execute("CREATE TABLE IF NOT EXISTS player_playtime(uuid TEXT NOT NULL, day TEXT NOT NULL, seconds INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(uuid,day))");
                String[] alters = {
                    "ALTER TABLE player_stats ADD COLUMN health REAL NOT NULL DEFAULT 20",
                    "ALTER TABLE player_stats ADD COLUMN max_health REAL NOT NULL DEFAULT 20",
                    "ALTER TABLE player_stats ADD COLUMN perm_group TEXT NOT NULL DEFAULT ''",
                    "ALTER TABLE player_stats ADD COLUMN first_seen INTEGER NOT NULL DEFAULT 0"};
                for (String col : alters) {
                    try { st.execute(col); } catch (Throwable ignored) { }
                }
                st.execute("CREATE TABLE IF NOT EXISTS kill_events(id INTEGER PRIMARY KEY AUTOINCREMENT, uuid TEXT NOT NULL, ts INTEGER NOT NULL, kind TEXT NOT NULL, detail TEXT NOT NULL DEFAULT '')");
                st.execute("CREATE INDEX IF NOT EXISTS idx_kill_events_uuid ON kill_events(uuid, id DESC)");
                st.execute("INSERT OR IGNORE INTO activity_meta(k,v) VALUES('install_at','" + System.currentTimeMillis() + "')");
            }
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT v FROM activity_meta WHERE k='install_at'")) {
                installAt = rs.next() ? parseLongOrNull(rs.getString(1)) : 0L;
            }
            connection = conn;
            worker = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "Agent-Activity");
                thread.setDaemon(true);
                return thread;
            });
        } catch (Throwable e) {
            StackTraceElement[] stack = e.getStackTrace();
            StringBuilder sb = new StringBuilder();
            sb.append(e.toString());
            int limit = Math.min(stack.length, 40);
            for (int i = 0; i < limit && sb.length() < 1600; i++) sb.append("\n\tat ").append(stack[i]);
            lastStartError = sb.length() > 1600 ? sb.substring(0, 1600) : sb.toString();
            try { if (connection != null) connection.close(); } catch (Throwable ignored) { }
            connection = null;
        }
    }

    private static long parseLongOrNull(String value) {
        if (value == null || value.isEmpty()) return 0L;
        try { return Long.parseLong(value); } catch (NumberFormatException e) { return 0L; }
    }

    public synchronized void stop() {
        if (worker != null) {
            worker.shutdown();
            try { worker.awaitTermination(3, java.util.concurrent.TimeUnit.SECONDS); } catch (Throwable ignored) { }
        }
        worker = null;
        try { if (connection != null) connection.close(); } catch (Throwable ignored) { }
        connection = null;
    }

    private Connection conn() { return connection; }

    private void async(Task task) {
        ExecutorService w = worker;
        Connection c = conn();
        if (w == null || c == null) return;
        w.execute(() -> {
            try {
                lock.lock();
                try { task.run(c); } finally { lock.unlock(); }
            } catch (Throwable ignored) { }
        });
    }

    private interface Task {
        void run(Connection c) throws Exception;
    }

    /** 玩家进入服务器：当天首次进入记为一次签到，并刷新名字与经验快照。 */
    public void recordJoin(String uuid, String name, int expLevel, double expProgress, String title, String suffix) {
        String today = LocalDate.now().toString();
        long now = System.currentTimeMillis();
        async(c -> {
            try (PreparedStatement st = c.prepareStatement("INSERT OR IGNORE INTO player_days(uuid,day) VALUES(?,?)")) {
                st.setString(1, uuid); st.setString(2, today); st.executeUpdate();
            }
            try (PreparedStatement st = c.prepareStatement(
                "INSERT INTO player_stats(uuid,name,kills,deaths,exp_level,exp_progress,title,suffix,updated_at) VALUES(?,?,0,0,?,?,?,?,?) ON CONFLICT(uuid) DO UPDATE SET name=excluded.name,exp_level=excluded.exp_level,exp_progress=excluded.exp_progress,title=excluded.title,suffix=excluded.suffix,updated_at=excluded.updated_at")) {
                st.setString(1, uuid); st.setString(2, name); st.setInt(3, expLevel);
                st.setDouble(4, expProgress); st.setString(5, title); st.setString(6, suffix);
                st.setLong(7, now); st.executeUpdate();
            }
            try (PreparedStatement st = c.prepareStatement("UPDATE player_stats SET first_seen=? WHERE uuid=? AND first_seen=0")) {
                st.setLong(1, now); st.setString(2, uuid); st.executeUpdate();
            }
        });
    }

    /** 玩家退出或死亡时刷新经验与称号快照（轻量，直接写）。 */
    public void recordProfile(String uuid, String name, int expLevel, double expProgress, String title, String suffix) {
        long now = System.currentTimeMillis();
        async(c -> {
            try (PreparedStatement st = c.prepareStatement(
                "INSERT INTO player_stats(uuid,name,kills,deaths,exp_level,exp_progress,title,suffix,updated_at) VALUES(?,?,0,0,?,?,?,?,?) ON CONFLICT(uuid) DO UPDATE SET name=excluded.name,exp_level=excluded.exp_level,exp_progress=excluded.exp_progress,title=excluded.title,suffix=excluded.suffix,updated_at=excluded.updated_at")) {
                st.setString(1, uuid); st.setString(2, name); st.setInt(3, expLevel);
                st.setDouble(4, expProgress); st.setString(5, title); st.setString(6, suffix);
                st.setLong(7, now); st.executeUpdate();
            }
            try (PreparedStatement st = c.prepareStatement("UPDATE player_stats SET first_seen=? WHERE uuid=? AND first_seen=0")) {
                st.setLong(1, now); st.setString(2, uuid); st.executeUpdate();
            }
        });
    }

    public void recordKill(String killerUuid) {
        async(c -> {
            try (PreparedStatement st = c.prepareStatement(
                "INSERT INTO player_stats(uuid,name,kills,deaths,updated_at) VALUES(?,?,1,0,?) ON CONFLICT(uuid) DO UPDATE SET kills=kills+1,updated_at=excluded.updated_at")) {
                st.setString(1, killerUuid); st.setString(2, ""); st.setLong(3, System.currentTimeMillis());
                st.executeUpdate();
            }
        });
    }

    public void recordDeath(String victimUuid) {
        async(c -> {
            try (PreparedStatement st = c.prepareStatement(
                "INSERT INTO player_stats(uuid,name,kills,deaths,updated_at) VALUES(?,?,0,1,?) ON CONFLICT(uuid) DO UPDATE SET deaths=deaths+1,updated_at=excluded.updated_at")) {
                st.setString(1, victimUuid); st.setString(2, ""); st.setLong(3, System.currentTimeMillis());
                st.executeUpdate();
            }
        });
    }

    /** 读取某玩家快照；存储不可用时返回 null（卡片降级显示）。 */
    public Snapshot snapshot(String uuid) {
        Connection c = conn();
        if (c == null) return null;
        try {
            lock.lock();
            try {
                YearMonth month = YearMonth.now();
                Set<LocalDate> days = new LinkedHashSet<>();
                try (PreparedStatement st = c.prepareStatement("SELECT day FROM player_days WHERE uuid=?")) {
                    st.setString(1, uuid);
                    try (ResultSet rs = st.executeQuery()) {
                        while (rs.next()) {
                            try {
                                days.add(LocalDate.parse(rs.getString(1)));
                            } catch (Throwable ignored) { }
                        }
                    }
                }
                int kills = 0, deaths = 0, expLevel = 0;
                double expProgress = 0.0;
                String title = "", suffix = "";
                try (PreparedStatement st = c.prepareStatement(
                    "SELECT kills,deaths,exp_level,exp_progress,title,suffix FROM player_stats WHERE uuid=?")) {
                    st.setString(1, uuid);
                    try (ResultSet rs = st.executeQuery()) {
                        if (rs.next()) {
                            kills = rs.getInt(1); deaths = rs.getInt(2);
                            expLevel = rs.getInt(3); expProgress = rs.getDouble(4);
                            title = rs.getString(5) != null ? rs.getString(5) : "";
                            suffix = rs.getString(6) != null ? rs.getString(6) : "";
                        }
                    }
                }
                int total = days.size();
                int monthDays = 0;
                for (LocalDate d : days) if (YearMonth.from(d).equals(month)) monthDays++;
                LocalDate today = LocalDate.now();
                Triple<Long, Long, Long> pt = playtimeSnapshot(uuid);
                List<RecentEvent> events = recentEvents(uuid, 6);
                String top = topWeapon(uuid);
                return new Snapshot(days, total, monthDays, CalendarGrid.streak(days, today),
                    kills, deaths, expLevel, expProgress, title, suffix, installAt,
                    20.0, 20.0, "", 0L, top, pt.getFirst(), pt.getSecond(), pt.getThird(), events);
            } finally {
                lock.unlock();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    public void sessionBegin(String uuid) { sessionStarts.put(uuid, System.currentTimeMillis()); }

    /** 会话结束：结算本次在线秒数到当日累计。 */
    public void sessionEnd(String uuid) {
        Long start = sessionStarts.remove(uuid);
        if (start == null) return;
        flushPlaytime(uuid, (System.currentTimeMillis() - start) / 1000);
    }

    /** 在线心跳：周期结算（防崩溃丢时长）。 */
    public void sessionHeartbeat(String uuid) {
        Long start = sessionStarts.get(uuid);
        if (start == null) return;
        long now = System.currentTimeMillis();
        long elapsed = (now - start) / 1000;
        if (elapsed >= 60) {
            sessionStarts.put(uuid, now);
            flushPlaytime(uuid, elapsed);
        }
    }

    public void flushPlaytime(String uuid, long seconds) {
        if (seconds <= 0) return;
        String day = LocalDate.now().toString();
        async(c -> {
            try (PreparedStatement st = c.prepareStatement(
                "INSERT INTO player_playtime(uuid,day,seconds) VALUES(?,?,?) ON CONFLICT(uuid,day) DO UPDATE SET seconds=seconds+?")) {
                st.setString(1, uuid); st.setString(2, day);
                st.setLong(3, seconds); st.setLong(4, seconds);
                st.executeUpdate();
            }
        });
    }

    public void recordKillEvent(String killerUuid, String detail) { recordEvent(killerUuid, "kill", detail); }

    public void recordDeathEvent(String victimUuid, String detail) { recordEvent(victimUuid, "death", detail); }

    private void recordEvent(String uuid, String kind, String detail) {
        String clipped = detail != null && detail.length() > 160 ? detail.substring(0, 160) : (detail == null ? "" : detail);
        async(c -> {
            try (PreparedStatement st = c.prepareStatement("INSERT INTO kill_events(uuid,ts,kind,detail) VALUES(?,?,?,?)")) {
                st.setString(1, uuid); st.setLong(2, System.currentTimeMillis());
                st.setString(3, kind); st.setString(4, clipped);
                st.executeUpdate();
            }
            // 每人只保留最近 50 条
            try (PreparedStatement st = c.prepareStatement(
                "DELETE FROM kill_events WHERE uuid=? AND id NOT IN (SELECT id FROM kill_events WHERE uuid=? ORDER BY id DESC LIMIT 50)")) {
                st.setString(1, uuid); st.setString(2, uuid); st.executeUpdate();
            }
        });
    }

    /** 按玩家名反查 uuid（player_stats 中的最近名称）。 */
    public String findUuidByName(String name) {
        Connection c = conn();
        if (c == null) return null;
        try {
            lock.lock();
            try {
                try (PreparedStatement st = c.prepareStatement(
                    "SELECT uuid FROM player_stats WHERE name=? ORDER BY updated_at DESC LIMIT 1")) {
                    st.setString(1, name);
                    try (ResultSet rs = st.executeQuery()) {
                        return rs.next() ? rs.getString(1) : null;
                    }
                }
            } finally {
                lock.unlock();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 在线时长聚合：累计 / 今日 / 本周（周一起算），单位秒。 */
    public Triple<Long, Long, Long> playtimeSnapshot(String uuid) {
        Connection c = conn();
        if (c == null) return new Triple<>(0L, 0L, 0L);
        try {
            lock.lock();
            try {
                LocalDate today = LocalDate.now();
                String weekStart = today.with(DayOfWeek.MONDAY).toString();
                LocalDate weekStartDate = LocalDate.parse(weekStart);
                long total = 0, todaySec = 0, week = 0;
                try (PreparedStatement st = c.prepareStatement("SELECT day,seconds FROM player_playtime WHERE uuid=?")) {
                    st.setString(1, uuid);
                    try (ResultSet rs = st.executeQuery()) {
                        while (rs.next()) {
                            LocalDate d;
                            try { d = LocalDate.parse(rs.getString(1)); } catch (Throwable ignored) { continue; }
                            long sec = rs.getLong(2);
                            total += sec;
                            if (d.isEqual(today)) todaySec += sec;
                            if (!d.isBefore(weekStartDate)) week += sec;
                        }
                    }
                }
                return new Triple<>(total, todaySec, week);
            } finally {
                lock.unlock();
            }
        } catch (Throwable ignored) {
            return new Triple<>(0L, 0L, 0L);
        }
    }

    /** 最近击杀/死亡事件（时间正序返回最近 limit 条）。 */
    public List<RecentEvent> recentEvents(String uuid, int limit) {
        Connection c = conn();
        if (c == null) return new ArrayList<>();
        try {
            lock.lock();
            try {
                List<RecentEvent> out = new ArrayList<>();
                try (PreparedStatement st = c.prepareStatement(
                    "SELECT ts,kind,detail FROM kill_events WHERE uuid=? ORDER BY id DESC LIMIT ?")) {
                    st.setString(1, uuid); st.setInt(2, limit);
                    try (ResultSet rs = st.executeQuery()) {
                        while (rs.next()) {
                            out.add(new RecentEvent(rs.getLong(1),
                                rs.getString(2) != null ? rs.getString(2) : "",
                                rs.getString(3) != null ? rs.getString(3) : ""));
                        }
                    }
                }
                return out;
            } finally {
                lock.unlock();
            }
        } catch (Throwable ignored) {
            return new ArrayList<>();
        }
    }

    public List<RecentEvent> recentEvents(String uuid) { return recentEvents(uuid, 6); }

    /** 记录血量快照与权限组（玩家信息卡片数据源）。 */
    public void recordHealthAndGroup(String uuid, double health, double maxHealth, String permGroup) {
        async(c -> {
            try (PreparedStatement st = c.prepareStatement("UPDATE player_stats SET health=?,max_health=?,perm_group=? WHERE uuid=?")) {
                st.setDouble(1, health); st.setDouble(2, maxHealth);
                st.setString(3, permGroup); st.setString(4, uuid); st.executeUpdate();
            }
            try (PreparedStatement st = c.prepareStatement("UPDATE player_stats SET first_seen=? WHERE uuid=? AND first_seen=0")) {
                st.setLong(1, System.currentTimeMillis()); st.setString(2, uuid); st.executeUpdate();
            }
        });
    }

    /** 常用武器统计：从击杀事件解析出现频率最高的武器名。 */
    public String topWeapon(String uuid) {
        Connection c = conn();
        if (c == null) return null;
        try {
            lock.lock();
            try {
                try (PreparedStatement st = c.prepareStatement(
                    "SELECT detail FROM kill_events WHERE uuid=? AND kind='kill' ORDER BY id DESC LIMIT 30")) {
                    st.setString(1, uuid);
                    try (ResultSet rs = st.executeQuery()) {
                        LinkedHashMap<String, Integer> counts = new LinkedHashMap<>();
                        while (rs.next()) {
                            String detail = rs.getString(1) != null ? rs.getString(1) : "";
                            // detail 形如 "击杀了 X · ⚔ 武器名"
                            String weapon = substringAfter(detail, "⚔").trim();
                            if (!weapon.isEmpty()) counts.merge(weapon, 1, Integer::sum);
                        }
                        String best = null;
                        int bestCount = -1;
                        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
                            if (entry.getValue() > bestCount) {
                                bestCount = entry.getValue();
                                best = entry.getKey();
                            }
                        }
                        return best;
                    }
                }
            } finally {
                lock.unlock();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String substringAfter(String value, String delimiter) {
        int index = value.indexOf(delimiter);
        return index < 0 ? value : value.substring(index + delimiter.length());
    }
}
