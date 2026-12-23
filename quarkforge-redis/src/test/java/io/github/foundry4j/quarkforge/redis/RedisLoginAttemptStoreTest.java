package io.github.foundry4j.quarkforge.redis;

import io.quarkus.redis.datasource.RedisDataSource;
import io.quarkus.redis.datasource.keys.KeyCommands;
import io.quarkus.redis.datasource.value.ValueCommands;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/// ## RedisLoginAttemptStoreTest
/// 用 Mockito 替身验证 Redis 键设计、TTL 与失败计数读取逻辑。
@SuppressWarnings("unchecked")
class RedisLoginAttemptStoreTest {

    private final RedisDataSource dataSource = mock(RedisDataSource.class);
    private final ValueCommands<String, String> values = mock(ValueCommands.class);
    private final KeyCommands<String> keys = mock(KeyCommands.class);
    private final RedisLoginAttemptStore store;

    RedisLoginAttemptStoreTest() {
        when(dataSource.value(String.class)).thenReturn(values);
        when(dataSource.key(String.class)).thenReturn(keys);
        store = new RedisLoginAttemptStore(dataSource, Duration.ofMinutes(15));
    }

    @Test
    void recordsFailureAndRefreshesWindow() {
        when(values.incr("quarkforge:auth:failures:alice")).thenReturn(1L);

        assertEquals(1, store.recordFailure("alice"));
        verify(keys).expire("quarkforge:auth:failures:alice", 900L);
    }

    @Test
    void readsFailureCount() {
        when(values.get("quarkforge:auth:failures:alice")).thenReturn("4");

        assertEquals(4, store.failureCount("alice"));
        assertEquals(0, store.failureCount("bob"));
        assertEquals(0, store.failureCount(null));
    }

    @Test
    void lockWritesKeyWithDurationTtl() {
        store.lock("alice", Duration.ofSeconds(60));

        verify(values).setex("quarkforge:auth:lock:alice", 60L, "1");
    }

    @Test
    void readsRemainingLockSecondsFromTtl() {
        when(keys.ttl("quarkforge:auth:lock:alice")).thenReturn(120L);
        when(keys.ttl("quarkforge:auth:lock:bob")).thenReturn(-2L);

        assertEquals(120, store.lockedSecondsRemaining("alice"));
        assertEquals(0, store.lockedSecondsRemaining("bob"));
        assertEquals(0, store.lockedSecondsRemaining(null));
    }

    @Test
    void resetDeletesFailureAndLockKeys() {
        store.reset("alice");

        verify(keys).del("quarkforge:auth:failures:alice", "quarkforge:auth:lock:alice");
    }
}
