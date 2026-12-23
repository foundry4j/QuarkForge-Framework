package io.github.foundry4j.quarkforge.security;

import io.quarkus.arc.DefaultBean;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/// ## InMemoryLoginAttemptStore
/// 单机默认实现：失败计数与锁定状态保存在内存，按失败时间窗口惰性清理。
///
/// 只适合单实例部署；多实例或需要重启后仍生效时引入 `quarkforge-redis`，
/// Redis 实现会自动覆盖本 Bean。
@DefaultBean
@ApplicationScoped
public class InMemoryLoginAttemptStore implements LoginAttemptStore {

    /// 清理阈值，避免大量随机用户名长期占用内存。
    private static final int PURGE_THRESHOLD = 10_000;

    private final Map<String, Attempt> attempts = new ConcurrentHashMap<>();
    private final Duration failureWindow;

    @Inject
    public InMemoryLoginAttemptStore(
            @ConfigProperty(name = "quarkforge.auth.lockout.failure-window", defaultValue = "PT15M")
            Duration failureWindow) {
        this.failureWindow = failureWindow;
    }

    @Override
    public int recordFailure(String username) {
        if (username == null) {
            return 0;
        }
        Instant now = Instant.now();
        Attempt attempt = attempts.compute(username, (_, current) -> {
            if (current == null || current.unlockedAndExpired(now, failureWindow)) {
                Attempt fresh = new Attempt();
                fresh.failures = 1;
                fresh.lastFailureAt = now;
                return fresh;
            }
            current.failures++;
            current.lastFailureAt = now;
            return current;
        });
        purgeIfNeeded(now);
        return attempt.failures;
    }

    @Override
    public int failureCount(String username) {
        if (username == null) {
            return 0;
        }
        Attempt attempt = attempts.get(username);
        if (attempt == null || attempt.unlockedAndExpired(Instant.now(), failureWindow)) {
            return 0;
        }
        return attempt.failures;
    }

    @Override
    public void lock(String username, Duration duration) {
        if (username == null || duration == null || duration.isZero() || duration.isNegative()) {
            return;
        }
        Instant now = Instant.now();
        attempts.compute(username, (_, current) -> {
            Attempt attempt = current == null ? new Attempt() : current;
            attempt.lockedUntil = now.plus(duration);
            return attempt;
        });
        purgeIfNeeded(now);
    }

    @Override
    public long lockedSecondsRemaining(String username) {
        if (username == null) {
            return 0;
        }
        Attempt attempt = attempts.get(username);
        if (attempt == null || attempt.lockedUntil == null) {
            return 0;
        }
        long millis = Duration.between(Instant.now(), attempt.lockedUntil).toMillis();
        if (millis <= 0) {
            // 锁定到期后清除记录，失败计数一并归零
            attempts.remove(username, attempt);
            return 0;
        }
        return (millis + 999) / 1000;
    }

    @Override
    public void reset(String username) {
        if (username != null) {
            attempts.remove(username);
        }
    }

    /// 清空全部记录，测试与运维排查时可主动调用。
    public void clear() {
        attempts.clear();
    }

    private void purgeIfNeeded(Instant now) {
        if (attempts.size() > PURGE_THRESHOLD) {
            attempts.entrySet().removeIf(entry -> entry.getValue().unlockedAndExpired(now, failureWindow));
        }
    }

    private static final class Attempt {
        int failures;
        Instant lastFailureAt;
        Instant lockedUntil;

        /// 不在锁定中，且失败记录为空或已超出统计窗口。
        boolean unlockedAndExpired(Instant now, Duration window) {
            if (lockedUntil != null && lockedUntil.isAfter(now)) {
                return false;
            }
            return lastFailureAt == null || Duration.between(lastFailureAt, now).compareTo(window) >= 0;
        }
    }
}
