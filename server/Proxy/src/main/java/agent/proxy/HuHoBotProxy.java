package agent.proxy;

import agent.proxy.redis.RedisManager;

/** Proxy 平台共享的 Redis 能力（原 KT interface 语义 1:1）。 */
public interface HuHoBotProxy extends agent.HuHoBot {

    RedisManager getRedisManager();

    void setRedisManager(RedisManager manager);

    boolean redisEnabled();

    String redisHost();

    int redisPort();

    String redisPassword();

    String redisChannel();

    /** 按当前配置销毁旧连接并重新初始化 Redis。 */
    boolean reconnectRedis();
}
