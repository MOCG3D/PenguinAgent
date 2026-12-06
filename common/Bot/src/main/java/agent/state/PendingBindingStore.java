package agent.state;

import java.security.SecureRandom;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 存储待验证的绑定请求。
 *
 * 两种来源：
 * - GAME_VERIFY：QQ 用户发 `/绑定 <游戏ID>` 后生成验证码，
 *   玩家进游戏执行 `/qqbind <code>` 完成绑定（游戏内验证流程）。
 * - FORCE_KICK：开启强制绑定后，玩家进游戏被踢出时生成验证码，
 *   玩家在 QQ 群执行 `/绑定 <code>` 直接完成绑定，无需再进游戏。
 */
public final class PendingBindingStore {

    /** 绑定流程模式。 */
    public enum BindMode {
        /** 等待玩家进游戏执行 /qqbind */
        GAME_VERIFY,
        /** 玩家已被踢出，等待在 QQ 群执行 /绑定 <code> */
        FORCE_KICK
    }

    /** 一条待验证的绑定请求。 */
    public static final class PendingBinding {
        public final String groupId;
        public final String openId;
        public final String playerName;
        public final String qqUsername;
        public final long createdAt;
        public final BindMode mode;

        public PendingBinding(String groupId, String openId, String playerName, String qqUsername,
                              long createdAt, BindMode mode) {
            this.groupId = groupId;
            this.openId = openId;
            this.playerName = playerName;
            this.qqUsername = qqUsername;
            this.createdAt = createdAt;
            this.mode = mode;
        }

        public PendingBinding(String groupId, String openId, String playerName, String qqUsername) {
            this(groupId, openId, playerName, qqUsername, System.currentTimeMillis(), BindMode.GAME_VERIFY);
        }

        public String getGroupId() { return groupId; }
        public String getOpenId() { return openId; }
        public String getPlayerName() { return playerName; }
        public String getQqUsername() { return qqUsername; }
        public long getCreatedAt() { return createdAt; }
        public BindMode getMode() { return mode; }
    }

    /** 验证码 → PendingBinding */
    private static final Map<String, PendingBinding> PENDING = new ConcurrentHashMap<>();

    private static final int CODE_LENGTH = 5;
    private static final long EXPIRE_MILLIS = 5L * 60 * 1000; // 5 分钟过期

    // ── 验证码防爆破：滑动窗口内失败次数超限后锁定 ──
    private static final int MAX_FAILURES = 5;
    private static final long FAILURE_WINDOW = 10L * 60 * 1000;  // 10 分钟窗口
    private static final long LOCK_MILLIS = 15L * 60 * 1000;     // 触发后锁定 15 分钟
    private static final Map<String, java.util.ArrayDeque<Long>> FAILURE_TIMES = new ConcurrentHashMap<>();
    private static final Map<String, Long> LOCK_UNTIL = new ConcurrentHashMap<>();

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private PendingBindingStore() { }

    /** 该身份（QQ openid 或游戏玩家名）是否因验证码错误次数过多被临时锁定。 */
    public static boolean isBlocked(String key) {
        if (key.trim().isEmpty()) return false;
        Long until = LOCK_UNTIL.get(key);
        if (until == null) return false;
        if (System.currentTimeMillis() > until) {
            LOCK_UNTIL.remove(key);
            return false;
        }
        return true;
    }

    /** 剩余锁定秒数；未锁定返回 0。 */
    public static long lockRemainingSeconds(String key) {
        Long until = LOCK_UNTIL.get(key);
        if (until == null) return 0;
        long left = (until - System.currentTimeMillis()) / 1000;
        return left > 0 ? left : 0;
    }

    /** 记录一次验证码尝试失败；10 分钟内累计 5 次即锁定 15 分钟。 */
    public static void recordFailure(String key) {
        if (key.trim().isEmpty() || isBlocked(key)) return;
        long now = System.currentTimeMillis();
        java.util.ArrayDeque<Long> deque = FAILURE_TIMES.computeIfAbsent(key, k -> new java.util.ArrayDeque<>());
        synchronized (deque) {
            deque.addLast(now);
            while (!deque.isEmpty() && now - deque.peekFirst() > FAILURE_WINDOW) deque.pollFirst();
            if (deque.size() >= MAX_FAILURES) {
                LOCK_UNTIL.put(key, now + LOCK_MILLIS);
                deque.clear();
            }
        }
    }

    /** 验证成功后清除该身份的失败记录。 */
    public static void clearFailures(String key) {
        FAILURE_TIMES.remove(key);
        LOCK_UNTIL.remove(key);
    }

    /**
     * 创建一个新的待验证绑定请求，返回生成的验证码。
     * 绑定以 openid 为准，所以同一 openid 在任何群发起的旧请求都会被撤销。
     */
    public static String create(String groupId, String openId, String playerName, String qqUsername) {
        // 移除该用户旧的待验证请求
        Iterator<Map.Entry<String, PendingBinding>> it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            PendingBinding b = it.next().getValue();
            if (b.openId.equals(openId) && b.mode == BindMode.GAME_VERIFY) it.remove();
        }
        String code = generateUniqueCode();
        PENDING.put(code, new PendingBinding(groupId, openId, playerName, qqUsername));
        return code;
    }

    /**
     * 强制绑定：玩家进游戏被踢出时签发验证码。
     *
     * 重新进入服务器会刷新验证码，因此同一玩家的旧验证码立即作废。
     *
     * @return 5 位验证码
     */
    public static String issueForceCode(String playerName) {
        Iterator<Map.Entry<String, PendingBinding>> it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            PendingBinding b = it.next().getValue();
            if (b.mode == BindMode.FORCE_KICK && b.playerName.equalsIgnoreCase(playerName)) it.remove();
        }
        String code = generateUniqueCode();
        PENDING.put(code, new PendingBinding("", "", playerName, "", System.currentTimeMillis(), BindMode.FORCE_KICK));
        return code;
    }

    /**
     * 取出并移除强制绑定的验证码。
     *
     * @return 验证码无效或已过期时返回 null
     */
    public static PendingBinding consumeForceCode(String code) {
        PendingBinding binding = PENDING.get(code);
        if (binding == null) return null;
        if (binding.mode != BindMode.FORCE_KICK) return null;
        if (!PENDING.remove(code, binding)) return null;
        return System.currentTimeMillis() - binding.createdAt > EXPIRE_MILLIS ? null : binding;
    }

    /**
     * 根据验证码取出并移除待验证绑定（游戏内 /qqbind 使用）。
     * 返回 null 表示验证码无效、已过期或不属于游戏内验证流程。
     */
    public static PendingBinding consume(String code) {
        PendingBinding binding = PENDING.get(code);
        if (binding == null) return null;
        if (binding.mode != BindMode.GAME_VERIFY) return null;
        if (!PENDING.remove(code, binding)) return null;
        return System.currentTimeMillis() - binding.createdAt > EXPIRE_MILLIS ? null : binding;
    }

    /** 清理所有过期的待验证请求。 */
    public static void cleanExpired() {
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<String, PendingBinding>> it = PENDING.entrySet().iterator();
        while (it.hasNext()) {
            if (now - it.next().getValue().createdAt > EXPIRE_MILLIS) it.remove();
        }
    }

    /** 该玩家是否已有等待 QQ 侧确认的强制绑定验证码（未过期）。 */
    public static boolean hasForceCodeFor(String playerName) {
        long now = System.currentTimeMillis();
        for (PendingBinding b : PENDING.values()) {
            if (b.mode == BindMode.FORCE_KICK
                    && b.playerName.equalsIgnoreCase(playerName)
                    && now - b.createdAt <= EXPIRE_MILLIS) {
                return true;
            }
        }
        return false;
    }

    /** 验证码可能撞号（5 位数字空间有限），这里重试直到不与现有待验证项冲突。 */
    private static String generateUniqueCode() {
        for (int i = 0; i < 20; i++) {
            String code = generateCode();
            if (!PENDING.containsKey(code)) return code;
        }
        return generateCode();
    }

    private static String generateCode() {
        String digits = "0123456789";
        StringBuilder sb = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            sb.append(digits.charAt(SECURE_RANDOM.nextInt(digits.length())));
        }
        return sb.toString();
    }
}
