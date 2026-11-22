package io.github.foundry4j.quarkforge.data;

import io.github.foundry4j.quarkforge.core.api.CursorPage;
import io.github.foundry4j.quarkforge.core.api.PageResult;
import io.github.foundry4j.quarkforge.core.exception.BizException;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.panache.common.Sort;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// ## SafeSortTest
/// [SafeSort]：方向、多列、整体翻转、字段校验，以及游标分页重载。
@QuarkusTest
class SafeSortTest {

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
    void defaultsToAscending() {
        persist("b", 1);
        persist("a", 2);

        assertEquals(List.of("a", "b"),
                tx(() -> names(repository.list(Conditions.empty(), SafeSort.by("name")))));
    }

    @Test
    void honoursExplicitDirection() {
        persist("a", 1);
        persist("b", 2);

        assertEquals(List.of("b", "a"),
                tx(() -> names(repository.list(Conditions.empty(),
                        SafeSort.by("quantity", Sort.Direction.Descending)))));
    }

    @Test
    void supportsMultipleColumns() {
        persist("a", 1);
        persist("c", 1);
        persist("b", 1);

        List<String> descendingNames = tx(() -> names(repository.list(Conditions.empty(),
                SafeSort.by("quantity").and("name", Sort.Direction.Descending))));
        assertEquals(List.of("c", "b", "a"), descendingNames);
    }

    @Test
    void descendingFlipsAllColumns() {
        persist("a", 1);
        persist("b", 2);
        persist("c", 3);

        List<String> names = tx(() -> names(repository.list(Conditions.empty(),
                SafeSort.by("quantity", "name").descending())));
        assertEquals(List.of("c", "b", "a"), names);
    }

    @Test
    void emptySortKeepsDefaultOrder() {
        persist("a", 1);
        persist("b", 2);

        assertEquals(2, tx(() -> repository.list(Conditions.empty(), SafeSort.empty()).size()));
        assertTrue(SafeSort.empty().isEmpty());
    }

    @Test
    void paginationAcceptsSafeSort() {
        persist("a", 1);
        persist("b", 2);
        persist("c", 3);

        PageResult<VersionedStock> page = tx(() -> repository.page(
                Conditions.empty(), 1, 2, SafeSort.descending("quantity")));
        assertEquals(3, page.total());
        assertEquals(2, page.records().size());
        assertEquals(3, page.records().getFirst().quantity);
        assertEquals(2, page.records().getLast().quantity);
    }

    @Test
    void rejectsUnknownField() {
        BizException error = assertThrows(BizException.class,
                () -> tx(() -> repository.list(Conditions.empty(), SafeSort.by("notAField"))));
        assertEquals(40000, error.errorCode().code());
    }

    @Test
    void rejectsInjectionLikeFieldName() {
        BizException error = assertThrows(BizException.class,
                () -> tx(() -> repository.list(Conditions.empty(), SafeSort.by("name desc; drop table x"))));
        assertEquals(40000, error.errorCode().code());
    }

    @Test
    void rejectsBlankFieldAtBuildTime() {
        BizException error = assertThrows(BizException.class, () -> SafeSort.by("  "));
        assertEquals(40000, error.errorCode().code());
    }

    @Test
    void cursorPaginationAcceptsSingleColumnSafeSort() {
        List<Integer> expected = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            persist("n" + i, i);
            expected.add(i);
        }

        List<Integer> actual = new ArrayList<>();
        CursorPage<VersionedStock> page = tx(() ->
                repository.findPageAfter(SafeSort.by("quantity"), null, 2));
        page.records().forEach(stock -> actual.add(stock.quantity));
        while (page.hasMore()) {
            String cursor = page.nextCursor();
            CursorPage<VersionedStock> next = tx(() ->
                    repository.findPageAfter(SafeSort.by("quantity"), cursor, 2));
            next.records().forEach(stock -> actual.add(stock.quantity));
            page = next;
        }

        assertEquals(expected, actual);
    }

    @Test
    void cursorPaginationRejectsMultipleColumns() {
        BizException error = assertThrows(BizException.class,
                () -> tx(() -> repository.findPageAfter(
                        SafeSort.by("quantity").and("name"), null, 10)));
        assertEquals(40000, error.errorCode().code());
    }

    private List<String> names(List<VersionedStock> stocks) {
        return stocks.stream().map(stock -> stock.name).toList();
    }

    private void persist(String name, int quantity) {
        QuarkusTransaction.requiringNew().run(() -> {
            VersionedStock stock = new VersionedStock();
            stock.name = name;
            stock.quantity = quantity;
            repository.persist(stock);
        });
    }

    private <R> R tx(java.util.function.Supplier<R> action) {
        return QuarkusTransaction.requiringNew().call(action::get);
    }
}
