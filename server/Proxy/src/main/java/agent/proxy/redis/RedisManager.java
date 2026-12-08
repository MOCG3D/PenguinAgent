package agent.proxy.redis;

import agent.proxy.HuHoBotProxy;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.JedisPubSub;

/** Proxy 与子服务器之间的 Redis 命令发布及回调订阅器（原 KT 协程订阅 → Java 线程池）。 */
public class RedisManager {
    private final HuHoBotProxy plugin;
    private volatile JedisPool jedisPool;
    private final ExecutorService subscriberExecutor =
        Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "HuHoBot-Redis-Subscriber");
            thread.setDaemon(true);
            return thread;
        });
    private final AtomicBoolean subscriberRunning = new AtomicBoolean(false);
    private volatile JedisPubSub pubSub;
    private CommandCallback commandCallback;

    public RedisManager(HuHoBotProxy plugin) {
        this.plugin = plugin;
    }

    private String commandChannel() { return plugin.redisChannel(); }

    public String getCallbackChannel() { return commandChannel() + "_callback"; }

    public CommandCallback getCommandCallback() { return commandCallback; }

    public void connect(String host, int port, String password) {
        try {
            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(10);
            poolConfig.setMaxIdle(5);
            poolConfig.setMinIdle(1);
            poolConfig.setTestOnBorrow(true);
            poolConfig.setTestOnReturn(true);
            poolConfig.setTestWhileIdle(true);
            poolConfig.setMaxWait(Duration.ofSeconds(3));

            jedisPool = (password == null || password.isEmpty())
                ? new JedisPool(poolConfig, host, port)
                : new JedisPool(poolConfig, host, port, 2_000, password);

            try (Jedis jedis = jedisPool.getResource()) {
                jedis.ping();
            }
            commandCallback = new CommandCallback(plugin);
            startCallbackListener(host, port, password);
            plugin.log_info("Redis 连接成功: " + host + ":" + port + "，命令频道: " + commandChannel());
        } catch (Exception error) {
            plugin.log_error("Redis 连接失败: " + error.getMessage());
            if (jedisPool != null) jedisPool.close();
            jedisPool = null;
            commandCallback = null;
        }
    }

    private void startCallbackListener(String host, int port, String password) {
        subscriberRunning.set(true);
        subscriberExecutor.execute(() -> {
            try (Jedis jedis = new Jedis(host, port)) {
                if (password != null && !password.isEmpty()) jedis.auth(password);
                pubSub = new JedisPubSub() {
                    @Override
                    public void onMessage(String channel, String message) {
                        if (commandCallback != null) commandCallback.handleCallback(message);
                    }
                };
                jedis.subscribe(pubSub, getCallbackChannel());
            } catch (Exception error) {
                if (subscriberRunning.get()) {
                    plugin.log_error("Redis 回调监听器异常: " + error.getMessage());
                }
                // 插件关闭或重连时的正常退出不打日志。
            }
        });
    }

    public void disconnect() {
        try {
            if (pubSub != null) pubSub.unsubscribe();
        } catch (Exception ignored) {
            // 连接已经关闭时无需再次处理。
        }
        pubSub = null;
        subscriberRunning.set(false);
        subscriberExecutor.shutdownNow();
        if (commandCallback != null) commandCallback.cancelAll();
        commandCallback = null;
        if (jedisPool != null) jedisPool.close();
        jedisPool = null;
        plugin.log_info("Redis 连接已断开");
    }

    public boolean isConnected() {
        try {
            if (jedisPool == null) return false;
            try (Jedis jedis = jedisPool.getResource()) {
                return "PONG".equals(jedis.ping());
            }
        } catch (Exception ignored) {
            return false;
        }
    }

    /** 发布 `serverName|command`。`ALL` 表示所有订阅该频道的子服务器。 */
    public boolean sendCommand(String serverName, String command) {
        return publishRaw(serverName + "|" + command, "发送命令");
    }

    /** 发布 `serverName|taskId|command`，由子服务器向回调频道回传执行输出。 */
    public boolean sendCommandWithCallback(String serverName, String taskId, String command) {
        return publishRaw(serverName + "|" + taskId + "|" + command, "发送带回调命令");
    }

    /** 使用子服务器约定的 `broadcast` 命令广播游戏消息。 */
    public boolean broadcast(String message) {
        return sendCommand("ALL", "broadcast " + message);
    }

    /** 发布自定义 `type|data` 消息。 */
    public boolean publish(String type, String data) {
        return publishRaw(type + "|" + data, "发布 Redis 消息");
    }

    public Jedis getJedis() {
        try {
            return jedisPool != null ? jedisPool.getResource() : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private boolean publishRaw(String message, String operation) {
        try {
            if (jedisPool == null) {
                plugin.log_warning("Redis 未连接，无法" + operation);
                return false;
            }
            try (Jedis jedis = jedisPool.getResource()) {
                jedis.publish(commandChannel(), message);
            }
            return true;
        } catch (Exception error) {
            plugin.log_error(operation + "失败: " + error.getMessage());
            return false;
        }
    }
}
