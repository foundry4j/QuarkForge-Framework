package io.github.foundry4j.quarkforge.data;

import io.github.foundry4j.quarkforge.core.exception.BizException;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// ## BulkWriteTest
/// [BaseRepository#saveAll(Iterable)]：批量插入、按主键 upsert、顺序与校验。
@QuarkusTest
class BulkWriteTest {

    @Inject
    CursorStockRepository repository;

    @Inject
    EntityManager em;

    @BeforeEach
    void clean() {
        QuarkusTransaction.requiringNew().run(() ->
                em.createQuery("delete from VersionedStock").executeUpdate());
    }

    @Test
    void persistsAllNewEntities() {
        List<VersionedStock> saved = QuarkusTransaction.requiringNew().call(() ->
                repository.saveAll(List.of(stock("a", 1), stock("b", 2), stock("c", 3))));

        assertEquals(3, saved.size());
        saved.forEach(stock -> assertNotNull(stock.id));
        assertEquals(3, count());
    }

    @Test
    void keepsInputOrder() {
        List<String> names = QuarkusTransaction.requiringNew().call(() ->
                repository.saveAll(List.of(stock("z", 1), stock("a", 2)))
                        .stream().map(s -> s.name).toList());

        assertEquals(List.of("z", "a"), names);
    }

    @Test
    void mergesEntitiesWithExistingId() {
        Long id = QuarkusTransaction.requiringNew().call(() -> repository.save(stock("a", 1)).id);

        VersionedStock detached = new VersionedStock();
        detached.id = id;
        detached.name = "renamed";
        detached.quantity = 9;
        QuarkusTransaction.requiringNew().run(() -> repository.saveAll(List.of(detached)));

        VersionedStock reloaded = QuarkusTransaction.requiringNew()
                .call(() -> repository.findById(id));
        assertEquals("renamed", reloaded.name);
        assertEquals(9, reloaded.quantity);
        assertEquals(1, count(), "已有 id 应 upsert 而不是新增");
    }

    @Test
    void mixesInsertsAndUpdatesInOneBatch() {
        Long existing = QuarkusTransaction.requiringNew().call(() -> repository.save(stock("old", 1)).id);

        VersionedStock update = new VersionedStock();
        update.id = existing;
        update.name = "old";
        update.quantity = 5;

        QuarkusTransaction.requiringNew().run(() ->
                repository.saveAll(List.of(update, stock("new", 2))));

        assertEquals(2, count());
        assertEquals(5, QuarkusTransaction.requiringNew()
                .call(() -> repository.findById(existing)).quantity);
    }

    @Test
    void emptyInputReturnsEmptyList() {
        List<VersionedStock> saved = QuarkusTransaction.requiringNew()
                .call(() -> repository.saveAll(List.of()));

        assertTrue(saved.isEmpty());
        assertEquals(0, count());
    }

    @Test
    void rejectsNullIterable() {
        BizException error = assertThrows(BizException.class,
                () -> QuarkusTransaction.requiringNew().run(() -> repository.saveAll(null)));

        assertEquals(40000, error.errorCode().code());
    }

    @Test
    void rejectsNullElement() {
        BizException error = assertThrows(BizException.class,
                () -> QuarkusTransaction.requiringNew()
                        .run(() -> repository.saveAll(Arrays.asList(stock("a", 1), null))));

        assertEquals(40000, error.errorCode().code());
    }

    private long count() {
        return QuarkusTransaction.requiringNew()
                .call(() -> em.createQuery("select count(s) from VersionedStock s", Long.class)
                        .getSingleResult());
    }

    private static VersionedStock stock(String name, int quantity) {
        VersionedStock stock = new VersionedStock();
        stock.name = name;
        stock.quantity = quantity;
        return stock;
    }
}
