package io.github.foundry4j.quarkforge.security;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// ## InMemoryLoginAttemptStoreTest
/// 内存默认实现的失败累计、时间窗口过期、锁定剩余时间与重置逻辑。
class InMemoryLoginAttemptStoreTest {

    @Test
    void incrementsFailuresWithinWindow() {
        InMemoryLoginAttemptStore store = newStore(Duration.ofMinutes(15));

        assertEquals(1, store.recordFailure("alice"));
        assertEquals(2, store.recordFailure("alice"));
        assertEquals(3, store.recordFailure("alice"));
        assertEquals(3, store.failureCount("alice"));
        assertEquals(0, store.failureCount("bob"));
    }

    @Test
    void failuresExpireAfterWindow() throws InterruptedException {
        InMemoryLoginAttemptStore store = newStore(Duration.ofMillis(50));

        assertEquals(1, store.recordFailure("alice"));
        Thread.sleep(80);

        assertEquals(0, store.failureCount("alice"));
        assertEquals(1, store.recordFailure("alice"));
    }

    @Test
    void lockReportsRemainingSecondsAndExpires() throws InterruptedException {
        InMemoryLoginAttemptStore store = newStore(Duration.ofMinutes(15));
        store.recordFailure("alice");
        store.lock("alice", Duration.ofMillis(80));

        assertTrue(store.lockedSecondsRemaining("alice") > 0);
        Thread.sleep(120);

        assertEquals(0, store.lockedSecondsRemaining("alice"));
        assertEquals(0, store.failureCount("alice"));
    }

    @Test
    void ignoresInvalidLockDuration() {
        InMemoryLoginAttemptStore store = newStore(Duration.ofMinutes(15));

        store.lock("alice", Duration.ZERO);
        store.lock("alice", Duration.ofSeconds(-1));

        assertEquals(0, store.lockedSecondsRemaining("alice"));
    }

    @Test
    void resetsOnlyTargetedUsername() {
        InMemoryLoginAttemptStore store = newStore(Duration.ofMinutes(15));
        store.recordFailure("alice");
        store.recordFailure("bob");

        store.reset("alice");

        assertEquals(0, store.failureCount("alice"));
        assertEquals(1, store.failureCount("bob"));
    }

    private static InMemoryLoginAttemptStore newStore(Duration window) {
        return new InMemoryLoginAttemptStore(window);
    }
}
