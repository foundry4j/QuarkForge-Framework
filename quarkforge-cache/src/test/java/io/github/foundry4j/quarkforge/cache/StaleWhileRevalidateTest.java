package io.github.foundry4j.quarkforge.cache;

import io.github.foundry4j.quarkforge.cache.annotation.Cacheable;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// stale-while-revalidate：命中软过期条目时先返回旧值，再异步刷新。
@QuarkusTest
class StaleWhileRevalidateTest {

    private static final Duration TTL = Duration.ofSeconds(5);
    private static final Duration REFRESH_AFTER = Duration.ofMillis(50);

    @Inject
    LocalCacheService cache;

    @Inject
    RefreshingService service;

    @ApplicationScoped
    public static class RefreshingService {

        private final AtomicInteger calls = new AtomicInteger();

        @Cacheable(key = "#p0", namespace = "swr", ttl = "PT5S", refreshAfter = "PT0.05S")
        public String value(int id) {
            return "v" + calls.incrementAndGet();
        }

        int callCount() {
            return calls.get();
        }

        void reset() {
            calls.set(0);
        }
    }

    @BeforeEach
    void tearDown() {
        cache.evict("swr:1");
        cache.evict("qf:cache:swr:1");
        service.reset();
    }

    @Test
    void servesStaleValueThenRefreshesInBackground() {
        AtomicInteger loads = new AtomicInteger();

        assertEquals("v1", load("swr:1", loads));
        assertEquals("v1", load("swr:1", loads), "未到软过期时间应直接命中");
        assertEquals(1, loads.get());

        sleep(80);
        assertEquals("v1", load("swr:1", loads), "软过期后应先返回旧值");

        await(() -> "v2".equals(cache.get("swr:1", String.class, TTL)));
        assertEquals(2, loads.get());
    }

    @Test
    void concurrentStaleReadsTriggerSingleRefresh() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        load("swr:1", loads);
        sleep(80);

        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        try {
            for (int i = 0; i < threads; i++) {
                pool.execute(() -> {
                    try {
                        start.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    load("swr:1", loads);
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        await(() -> "v2".equals(cache.get("swr:1", String.class, TTL)));
        assertEquals(2, loads.get(), "并发陈旧读只应触发一次后台刷新");
    }

    @Test
    void refreshAfterNotShorterThanTtlDisablesRefresh() {
        AtomicInteger loads = new AtomicInteger();

        cache.getOrLoad("swr:1", String.class, TTL, TTL,
                () -> "v" + loads.incrementAndGet());
        sleep(80);

        cache.getOrLoad("swr:1", String.class, TTL, TTL,
                () -> "v" + loads.incrementAndGet());
        assertEquals(1, loads.get(), "软过期不早于硬 TTL 时应按未启用处理");
    }

    @Test
    void failedRefreshKeepsServingStaleValue() {
        AtomicInteger loads = new AtomicInteger();
        assertEquals("v1", load("swr:1", loads));
        sleep(80);

        String stale = cache.getOrLoad("swr:1", String.class, TTL, REFRESH_AFTER, () -> {
            loads.incrementAndGet();
            throw new IllegalStateException("refresh boom");
        });
        assertEquals("v1", stale);

        await(() -> loads.get() == 2);
        assertEquals("v1", cache.get("swr:1", String.class, TTL), "刷新失败应保留旧值");
    }

    @Test
    void annotationRefreshesAsynchronously() {
        assertEquals("v1", service.value(1));
        assertEquals("v1", service.value(1));
        assertEquals(1, service.callCount());

        sleep(80);
        assertEquals("v1", service.value(1), "软过期后应返回旧值");

        await(() -> "v2".equals(service.value(1)));
        assertEquals(2, service.callCount());
    }

    private String load(String key, AtomicInteger loads) {
        return cache.getOrLoad(key, String.class, TTL, REFRESH_AFTER,
                () -> "v" + loads.incrementAndGet());
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            sleep(10);
        }
        throw new AssertionError("条件在 3 秒内未满足");
    }
}
