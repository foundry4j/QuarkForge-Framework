package io.github.foundry4j.quarkforge.data;

import io.github.foundry4j.quarkforge.core.api.CursorPage;
import io.github.foundry4j.quarkforge.core.exception.BizException;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/// ## CursorConditionsTest
/// 游标分页与 [Conditions] 组合：条件过滤、翻页不重不漏、软删除过滤、安全校验。
@QuarkusTest
class CursorConditionsTest {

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
    void filtersResultsAndKeepsCursorOrdering() {
        Long a = stock("a", 1);
        Long b = stock("b", 2);
        stock("c", 0);
        Long d = stock("d", 4);

        List<Long> walked = walk(Conditions.empty().ge("quantity", 2), "id", true, 1);

        assertEquals(List.of(b, d), walked);
        assertEquals(2, walked.size());
        assertFalse(walked.contains(a));
    }

    @Test
    void walksAllMatchingRowsAcrossPagesWithoutDuplicates() {
        List<Long> expected = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            expected.add(stock("n" + i, i % 2));
        }
        List<Long> oddOnly = expected.stream()
                .filter(id -> find(id).quantity == 1)
                .toList();

        List<Long> walked = walk(Conditions.empty().eq("quantity", 1), "id", true, 2);

        assertEquals(oddOnly, walked);
    }

    @Test
    void combinesConditionsWithDescendingSort() {
        stock("a", 1);
        stock("b", 2);
        stock("c", 3);

        List<String> names = new ArrayList<>();
        CursorPage<VersionedStock> page = page(Conditions.empty().ge("quantity", 2), "quantity", false, null, 1);
        page.records().forEach(stock -> names.add(stock.name));
        while (page.hasMore()) {
            page = page(Conditions.empty().ge("quantity", 2), "quantity", false, page.nextCursor(), 1);
            page.records().forEach(stock -> names.add(stock.name));
        }

        assertEquals(List.of("c", "b"), names);
    }

    @Test
    void conditionsWithSafeSortOverload() {
        stock("a", 1);
        stock("b", 2);
        stock("c", 3);

        CursorPage<VersionedStock> page = QuarkusTransaction.requiringNew().call(() ->
                repository.findPageAfter(Conditions.empty().ge("quantity", 2),
                        SafeSort.descending("quantity"), null, 2));

        assertEquals(List.of("c", "b"), page.records().stream().map(stock -> stock.name).toList());
        assertFalse(page.hasMore());
    }

    @Test
    void excludesSoftDeletedRows() {
        Long active = note("active-1");
        Long deleted = note("deleted-1");
        QuarkusTransaction.requiringNew().run(() -> softNoteRepository.deleteById(deleted));

        List<Long> walked = QuarkusTransaction.requiringNew().call(() -> {
            CursorPage<SoftNote> page = softNoteRepository.findPageAfter(
                    Conditions.empty(), "id", true, null, 10);
            return page.records().stream().map(note -> note.id).toList();
        });

        assertEquals(List.of(active), walked);
    }

    @Test
    void nullConditionsMatchLegacyOverload() {
        stock("a", 1);
        stock("b", 2);

        List<Long> legacy = QuarkusTransaction.requiringNew()
                .call(() -> repository.findPageAfter("id", true, null, 10))
                .records().stream().map(stock -> stock.id).toList();
        List<Long> withNull = walk(null, "id", true, 10);

        assertEquals(legacy, withNull);
    }

    @Test
    void rejectsUnknownConditionField() {
        BizException error = assertThrows(BizException.class,
                () -> page(Conditions.empty().eq("notAField", 1), "id", true, null, 10));

        assertEquals(40000, error.errorCode().code());
    }

    @Test
    void rejectsUnknownSortFieldWithConditions() {
        BizException error = assertThrows(BizException.class,
                () -> page(Conditions.empty().eq("quantity", 1), "notAField", true, null, 10));

        assertEquals(40000, error.errorCode().code());
    }

    @Test
    void rejectsMultiColumnCursorSort() {
        BizException error = assertThrows(BizException.class,
                () -> QuarkusTransaction.requiringNew().call(() -> repository.findPageAfter(
                        Conditions.empty().eq("quantity", 1),
                        SafeSort.by("name").and("id"), null, 10)));

        assertEquals(40000, error.errorCode().code());
    }

    private List<Long> walk(Conditions conditions, String field, boolean ascending, int size) {
        CursorPage<VersionedStock> page = page(conditions, field, ascending, null, size);
        List<Long> ids = new ArrayList<>(page.records().stream().map(stock -> stock.id).toList());
        while (page.hasMore()) {
            page = page(conditions, field, ascending, page.nextCursor(), size);
            ids.addAll(page.records().stream().map(stock -> stock.id).toList());
        }
        return ids;
    }

    private CursorPage<VersionedStock> page(Conditions conditions, String field, boolean ascending,
                                            String cursor, int size) {
        return QuarkusTransaction.requiringNew()
                .call(() -> repository.findPageAfter(conditions, field, ascending, cursor, size));
    }

    private VersionedStock find(Long id) {
        return QuarkusTransaction.requiringNew().call(() -> repository.findById(id));
    }

    private Long stock(String name, int quantity) {
        return QuarkusTransaction.requiringNew().call(() -> {
            VersionedStock stock = new VersionedStock();
            stock.name = name;
            stock.quantity = quantity;
            em.persist(stock);
            return stock.id;
        });
    }

    private Long note(String title) {
        return QuarkusTransaction.requiringNew().call(() -> {
            SoftNote note = new SoftNote();
            note.title = title;
            softNoteRepository.persist(note);
            return note.id;
        });
    }
}
