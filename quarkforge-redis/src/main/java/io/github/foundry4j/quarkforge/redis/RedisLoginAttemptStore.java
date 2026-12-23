package io.github.foundry4j.quarkforge.redis;

import io.github.foundry4j.quarkforge.security.LoginAttemptStore;
import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.keys.KeyCommands;
import io.quarkus.redis.datasource.value.ValueCommands;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Duration;

/// ## RedisLoginAttemptStore
/// [LoginAttemptStore] 的 Redis 分布式实现，多实例共享登录失败计数与锁定状态，重启后仍然生效。
///
/// 键设计：
///
/// - `quarkforge:auth:failures:<username>`：失败次数，TTL 取 `quarkforge.auth.lockout.failure-window`；
/// - `quarkforge:auth:lock:<username>`：锁定标记，TTL 取 `quarkforge.auth.lockout.duration`。
@ApplicationScoped
public class RedisLoginAttemptStore implements LoginAttemptStore {

    private static final String FAILURE_PREFIX = "quarkforge:auth:failures:";
    private static final String LOCK_PREFIX = "quarkforge:auth:lock:";

    private final ValueCommands<String, String> values;
    private final KeyCommands<String> keys;
    private final long failureWindowSeconds;

    @Inject
    public RedisLoginAttemptStore(
            RedisDataSource dataSource,
            @ConfigProperty(name = "quarkforge.auth.lockout.failure-window", defaultValue = "PT15M") Duration failureWindow) {
        this.values = dataSource.value(String.class);
        this.keys = dataSource.key(String.class);
        this.failureWindowSeconds = Math.max(1, failureWindow.toSeconds());
    }

    @Override
    public int recordFailure(String username) {
        if (username == null) {
            return 0;
        }
        long failures = values.incr(FAILURE_PREFIX + username);
        keys.expire(FAILURE_PREFIX + username, failureWindowSeconds);
        return (int) failures;
    }

    @Override
    public int failureCount(String username) {
        if (username == null) {
            return 0;
        }
        String value = values.get(FAILURE_PREFIX + username);
        return value == null ? 0 : Integer.parseInt(value);
    }

    @Override
    public void lock(String username, Duration duration) {
        if (username == null || duration == null || duration.isZero() || duration.isNegative()) {
            return;
        }
        values.setex(LOCK_PREFIX + username, Math.max(1, duration.toSeconds()), "1");
    }

    @Override
    public long lockedSecondsRemaining(String username) {
        if (username == null) {
            return 0;
        }
        long ttl = keys.ttl(LOCK_PREFIX + username);
        return ttl > 0 ? ttl : 0;
    }

    @Override
    public void reset(String username) {
        if (username == null) {
            return;
        }
        keys.del(FAILURE_PREFIX + username, LOCK_PREFIX + username);
    }
}
