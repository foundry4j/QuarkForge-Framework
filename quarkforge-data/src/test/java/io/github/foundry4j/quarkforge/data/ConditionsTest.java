package io.github.foundry4j.quarkforge.data;

import io.github.foundry4j.quarkforge.core.api.PageResult;
import io.github.foundry4j.quarkforge.core.exception.BizException;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.panache.common.Sort;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.NonUniqueResultException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// ## ConditionsTest
/// [Conditions] 动态条件：比较、模糊、区间、集合、空值、分组、逃生口、
/// 字段校验，以及与软删除默认过滤的叠加。
@QuarkusTest
class ConditionsTest {

    @Inject
    CursorStockRepository repository;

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
    void emptyConditionsMatchEverything() {
        persist("a", 1);
        persist("b", 2);

        assertEquals(2, tx(() -> repository.count(Conditions.empty())));
        assertEquals(2, tx(() -> repository.list(Conditions.empty()).size()));
        assertTrue(tx(() -> repository.exists(Conditions.empty())));
    }

    @Test
    void equalityOperators() {
        persist("a", 1);
        persist("b", 2);

        assertEquals(1, tx(() -> repository.count(Conditions.empty().eq("name", "a"))));
        assertEquals(1, tx(() -> repository.count(Conditions.empty().ne("name", "a"))));
        assertEquals("b", tx(() -> repository.findFirst(Conditions.empty().eq("quantity", 2)))
                .orElseThrow().name);
    }

    @Test
    void comparisonOperators() {
        persist("a", 1);
        persist("b", 2);
        persist("c", 3);

        assertEquals(2, tx(() -> repository.count(Conditions.empty().gt("quantity", 1))));
        assertEquals(2, tx(() -> repository.count(Conditions.empty().ge("quantity", 2))));
        assertEquals(2, tx(() -> repository.count(Conditions.empty().lt("quantity", 3))));
        assertEquals(2, tx(() -> repository.count(Conditions.empty().le("quantity", 2))));
    }

    @Test
    void betweenIsInclusive() {
        persist("a", 1);
        persist("b", 2);
        persist("c", 3);
        persist("d", 4);

        assertEquals(3, tx(() -> repository.count(Conditions.empty().between("quantity", 2, 4))));
    }

    @Test
    void likeVariants() {
        persist("alpha", 1);
        persist("beta", 2);
        persist("alphabet", 3);

        assertEquals(2, tx(() -> repository.count(Conditions.empty().contains("name", "alpha"))));
        assertEquals(2, tx(() -> repository.count(Conditions.empty().startsWith("name", "alpha"))));
        assertEquals(1, tx(() -> repository.count(Conditions.empty().endsWith("name", "beta"))));
        assertEquals(3, tx(() -> repository.count(Conditions.empty().like("name", "%a%"))));
    }

    @Test
    void inAndNotIn() {
        persist("a", 1);
        persist("b", 2);
        persist("c", 3);

        assertEquals(2, tx(() -> repository.count(Conditions.empty().in("name", List.of("a", "c")))));
        assertEquals(1, tx(() -> repository.count(Conditions.empty().notIn("name", List.of("a", "c")))));
    }

    @Test
    void nullChecks() {
        persist(null, 1);
        persist("b", 2);

        assertEquals(1, tx(() -> repository.count(Conditions.empty().isNull("name"))));
        assertEquals(1, tx(() -> repository.count(Conditions.empty().isNotNull("name"))));
    }

    @Test
    void ifPresentSkipNullOrBlankValues() {
        persist("a", 1);
        persist("b", 2);

        Conditions skipped = Conditions.empty()
                .eqIfPresent("name", null)
                .eqIfPresent("name", "   ")
                .containsIfPresent("name", "")
                .gtIfPresent("quantity", null)
                .betweenIfPresent("quantity", null, 5)
                .inIfNotEmpty("name", List.of())
                .notInIfNotEmpty("name", null);

        assertTrue(skipped.isEmpty());
        assertEquals(2, tx(() -> repository.count(skipped)));
    }

    @Test
    void groupsCombineWithAndOr() {
        persist("a", 1);
        persist("b", 2);
        persist("c", 3);

        Conditions either = Conditions.empty()
                .eq("name", "a")
                .or(nested -> nested.eq("quantity", 3));
        assertEquals(2, tx(() -> repository.count(either)));

        Conditions grouped = Conditions.empty()
                .gt("quantity", 0)
                .and(nested -> nested.eq("name", "a").or(inner -> inner.eq("name", "b")));
        assertEquals(2, tx(() -> repository.count(grouped)));
    }

    @Test
    void rawFragmentBindsParameters() {
        persist("a", 1);
        persist("b", 2);
        persist("c", 3);

        assertEquals(1, tx(() -> repository.count(Conditions.empty().raw("quantity > ?", 2))));
    }

    @Test
    void valuesAreParameterizedNotConcatenated() {
        persist("a", 1);

        long matches = tx(() -> repository.count(Conditions.empty().eq("name", "x' or '1'='1")));
        assertEquals(0, matches);
        assertEquals(1, tx(() -> repository.count(Conditions.empty())));
    }

    @Test
    void paginationWithConditionsAndSort() {
        for (int i = 0; i < 5; i++) {
            persist("item", i);
        }

        PageResult<VersionedStock> first = tx(() -> repository.page(
                Conditions.empty().ge("quantity", 1), 1, 2, Sort.by("quantity")));
        assertEquals(4, first.total());
        assertEquals(2, first.records().size());
        assertEquals(1, first.records().getFirst().quantity);
        assertEquals(2, first.records().getLast().quantity);
    }

    @Test
    void findOneRejectsMultipleMatches() {
        persist("dup", 1);
        persist("dup", 2);

        assertThrows(NonUniqueResultException.class,
                () -> tx(() -> repository.findOne(Conditions.empty().eq("name", "dup"))));
    }

    @Test
    void invalidFieldRejected() {
        BizException error = assertThrows(BizException.class,
                () -> tx(() -> repository.count(Conditions.empty().eq("notAField", 1))));
        assertEquals(40000, error.errorCode().code());
    }

    @Test
    void emptyCollectionRejectedForPlainIn() {
        BizException error = assertThrows(BizException.class,
                () -> Conditions.empty().in("name", List.of()));
        assertEquals(40000, error.errorCode().code());
    }

    @Test
    void softDeleteBaseConditionApplies() {
        createSoftNote("keep");
        createSoftNote("drop");

        tx(() -> softNoteRepository.deleteBy("title", "drop"));

        // 默认条件查询看不到已删除数据
        assertEquals(1, tx(() -> softNoteRepository.count(Conditions.empty())));
        assertEquals(0, tx(() -> softNoteRepository.countBy("title", "drop")));
        assertFalse(tx(() -> softNoteRepository.exists(Conditions.empty().eq("title", "drop"))));
        assertEquals(0, tx(() -> softNoteRepository.list(Conditions.empty()).stream()
                .filter(note -> note.title.equals("drop")).count()));

        // 回收站仍可见
        assertEquals(2, tx(() -> softNoteRepository.findAllIncludingDeleted().list().size()));
    }

    private Long persist(String name, int quantity) {
        return QuarkusTransaction.requiringNew().call(() -> {
            VersionedStock stock = new VersionedStock();
            stock.name = name;
            stock.quantity = quantity;
            repository.persist(stock);
            return stock.id;
        });
    }

    private Long createSoftNote(String title) {
        return QuarkusTransaction.requiringNew().call(() -> {
            SoftNote note = new SoftNote();
            note.title = title;
            softNoteRepository.persist(note);
            return note.id;
        });
    }

    private <R> R tx(java.util.function.Supplier<R> action) {
        return QuarkusTransaction.requiringNew().call(action::get);
    }
}
