package io.github.foundry4j.quarkforge.data;

import io.github.foundry4j.quarkforge.core.exception.BizException;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/// ## BulkUpdateTest
/// [BaseRepository#update(Conditions, Consumer)] 条件批量更新：
/// 命中行数、条件组合、`@Version` 自动递增、软删除过滤、安全校验。
@QuarkusTest
class BulkUpdateTest {

    @Inject
    CursorStockRepository stockRepository;

    @Inject
    SoftNoteRepository softNoteRepository;

    @Inject
    EntityManager em;

    @BeforeEach
    void clean() {
        QuarkusTransaction.requiringNew().run(() -> {
            em.createQuery("delete from VersionedStock").executeUpdate();
            em.createQuery("delete from SoftNote").executeUpdate();
        });
    }

    @Test
    void updatesOnlyMatchingRows() {
        persistStock("a", 1);
        persistStock("b", 1);
        persistStock("c", 3);

        int affected = tx(() -> stockRepository.update(
                Conditions.empty().in("name", List.of("a", "b")),
                changes -> changes.set("quantity", 42)));

        assertEquals(2, affected);
        assertEquals(42, quantityOf("a"));
        assertEquals(42, quantityOf("b"));
        assertEquals(3, quantityOf("c"));
    }

    @Test
    void returnsZeroWhenNothingMatches() {
        persistStock("a", 1);

        int affected = tx(() -> stockRepository.update(
                Conditions.empty().eq("name", "ghost"),
                changes -> changes.set("quantity", 9)));

        assertEquals(0, affected);
        assertEquals(1, quantityOf("a"));
    }

    @Test
    void supportsNullAssignment() {
        persistStock("a", 1);

        tx(() -> stockRepository.update(Conditions.empty().eq("name", "a"),
                changes -> changes.set("name", null)));

        assertNull(tx(() -> stockRepository.findFirstBy("name", "a")).orElse(null));
        assertEquals(1, tx(() -> stockRepository.count()));
    }

    @Test
    void setIfPresentSkipsNullAndBlank() {
        persistStock("a", 1);

        tx(() -> stockRepository.update(Conditions.empty().eq("name", "a"), changes -> changes
                .setIfPresent("name", "  ")
                .setIfPresent("quantity", null)
                .setIfPresent("name", "renamed")));

        assertEquals(1, quantityOf("renamed"));
    }

    @Test
    void bumpsVersionForVersionedEntity() {
        persistStock("a", 1);

        tx(() -> stockRepository.update(Conditions.empty().eq("name", "a"),
                changes -> changes.set("quantity", 7)));

        VersionedStock updated = tx(() -> stockRepository.findFirstBy("name", "a").orElseThrow());
        assertEquals(7, updated.quantity);
        assertEquals(1, updated.version, "批量更新应自动递增 @Version");
    }

    @Test
    void respectsSoftDeleteFilter() {
        persistSoftNote("active");
        Long deleted = persistSoftNote("deleted");
        tx(() -> softNoteRepository.deleteById(deleted));

        int affected = tx(() -> softNoteRepository.update(Conditions.empty(),
                changes -> changes.set("title", "touched")));

        assertEquals(1, affected);
        assertEquals("touched", tx(() -> softNoteRepository.findFirstBy("title", "touched")).orElseThrow().title);
        assertEquals("deleted", tx(() -> softNoteRepository.findByIdIncludingDeleted(deleted)).title,
                "已删除行不应被批量更新");
    }

    @Test
    void softDeleteRepositoryRejectsDeletionFields() {
        persistSoftNote("a");

        assertParamError(() -> softNoteRepository.update(Conditions.empty().eq("title", "a"),
                changes -> changes.set("deleted", true)));
        assertParamError(() -> softNoteRepository.update(Conditions.empty().eq("title", "a"),
                changes -> changes.set("deletedAt", java.time.Instant.now())));
    }

    @Test
    void rejectsEmptyConditions() {
        persistStock("a", 1);

        assertParamError(() -> stockRepository.update(Conditions.empty(),
                changes -> changes.set("quantity", 1)));
    }

    @Test
    void rejectsEmptyUpdateSet() {
        persistStock("a", 1);

        assertParamError(() -> stockRepository.update(Conditions.empty().eq("name", "a"), _ -> {
        }));
    }

    @Test
    void rejectsIdentifierUpdate() {
        persistStock("a", 1);

        assertParamError(() -> stockRepository.update(Conditions.empty().eq("name", "a"),
                changes -> changes.set("id", 99L)));
    }

    @Test
    void rejectsUnknownField() {
        persistStock("a", 1);

        assertParamError(() -> stockRepository.update(Conditions.empty().eq("name", "a"),
                changes -> changes.set("notAField", 1)));
        assertParamError(() -> stockRepository.update(Conditions.empty().eq("notAField", 1),
                changes -> changes.set("quantity", 1)));
    }

    @Test
    void rejectsInjectionLikeFieldName() {
        persistStock("a", 1);

        assertParamError(() -> stockRepository.update(Conditions.empty().eq("name", "a"),
                changes -> changes.set("quantity = 1; drop table x", 1)));
    }

    @Test
    void conditionsValuesAreBoundNotInlined() {
        persistStock("a", 1);

        // 值里带引号与 JPQL 片段，应被当作普通字符串参数，不会改变语义
        String tricky = "a' or '1'='1";
        int affected = tx(() -> stockRepository.update(Conditions.empty().eq("name", tricky),
                changes -> changes.set("quantity", 5)));

        assertEquals(0, affected);
        assertEquals(1, quantityOf("a"));
    }

    private int quantityOf(String name) {
        return tx(() -> stockRepository.findFirstBy("name", name).orElseThrow().quantity);
    }

    private Long persistStock(String name, int quantity) {
        return QuarkusTransaction.requiringNew().call(() -> {
            VersionedStock stock = new VersionedStock();
            stock.name = name;
            stock.quantity = quantity;
            stockRepository.persist(stock);
            return stock.id;
        });
    }

    private Long persistSoftNote(String title) {
        return QuarkusTransaction.requiringNew().call(() -> {
            SoftNote note = new SoftNote();
            note.title = title;
            softNoteRepository.persist(note);
            return note.id;
        });
    }

    private void assertParamError(Runnable action) {
        BizException error = assertThrows(BizException.class,
                () -> QuarkusTransaction.requiringNew().run(action));
        assertEquals(40000, error.errorCode().code());
    }

    private <R> R tx(java.util.function.Supplier<R> action) {
        return QuarkusTransaction.requiringNew().call(action::get);
    }
}
