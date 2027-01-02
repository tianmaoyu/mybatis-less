package io.github.tianmaoyu.less;

import java.util.List;
import static io.github.tianmaoyu.less.StockCases.*;

final class ReservationCases {
    record Detail(Long stockId, Integer qty, Integer revision) {}

    private static BatchUpdateFrom<Stock, Detail> reserve(StockMapper m, List<Detail> details) {
        return m.updateBatchById(details, Detail::stockId)
                .decrementIfEnough(Stock::getAvailableQty, Detail::qty)
                .increment(Stock::getFrozenQty, Detail::qty)
                .increment(Stock::getRevision, 1)
                .where(Stock::getRevision).eq(Detail::revision)
                .and(Stock::getWarehouseId).eq(1L);
    }

    static void invalidInput(StockMapper m) {
        var a = new Detail(1L, 1, 0);
        var b = new Detail(2L, 1, 0);
        for (Detail bad : List.of(a, new Detail(null, 1, 0), new Detail(3L, 0, 0),
                new Detail(3L, -1, 0), new Detail(3L, null, 0), new Detail(3L, 1, null))) {
            rejects(IllegalArgumentException.class, () -> reserve(m, List.of(a, b, bad)).execute());
        }
        rejects(IllegalArgumentException.class, () -> reserve(m, List.of(a))
                .set(Stock::getCreateId, Detail::stockId).execute());
        rejects(IllegalArgumentException.class, () -> reserve(m, List.of(a))
                .set(Stock::getFrozenQty, Detail::qty).execute());
        rejects(IllegalArgumentException.class, () -> reserve(m, List.of(a))
                .set(Stock::getId, Detail::stockId).execute());
        rejects(IllegalArgumentException.class, () -> reserve(m, List.of(a)).increment(Stock::getRevision, 1));
        rejects(IllegalArgumentException.class, () -> m.updateFrom(List.of(a)).increment(Stock::getRevision, 1L));
        var unfinished = reserve(m, List.of(a));
        unfinished.and(Stock::getId);
        rejects(IllegalStateException.class, unfinished::execute);
        check(reserve(m, List.of()).executeOrThrow() == 0, "empty batch");
    }

    static void run(StockMapper m, Runnable commit, Runnable rollback) {
        actor.set(77L);
        m.insertBatch(List.of(new Stock(1, 1, "A", 10), new Stock(2, 1, "B", 7),
                new Stock(3, 1, "C", 3), new Stock(4, 2, "D", 50)));
        commit.run();
        actor.set(88L);
        var a = new Detail(1L, 4, 0);
        var b = new Detail(2L, 7, 0);
        var tooMuch = new Detail(3L, 4, 0);
        var otherWarehouse = new Detail(4L, 1, 0);
        int before = ticks.get();
        check(reserve(m, List.of(a, b, tooMuch, otherWarehouse)).execute() == 2, "partial reservation");
        check(ticks.get() == before + 1, "one timestamp for entire reservation");
        checkRow(m, 1, 6, 4, 1);
        checkRow(m, 2, 0, 7, 1);
        checkRow(m, 3, 3, 0, 0);
        checkRow(m, 4, 50, 0, 0);
        check(reserve(m, List.of(a)).execute() == 0, "stale revision");
        check(m.findById(3L).orElseThrow().updateId == null, "rejection leaves audit untouched");
        check(m.findById(1L).orElseThrow().updateId == 88L, "audit on success");
        rollback.run();

        // With batchSize=2 the first chunk succeeds, then the second one falls short.
        try {
            reserve(m, List.of(a, b, tooMuch)).executeOrThrow();
            throw new AssertionError("Expected count mismatch");
        } catch (BatchCountMismatchException ex) {
            check(ex.expected() == 1 && ex.actual() == 0, "counts refer to failed chunk");
            rollback.run();
        }
        checkRow(m, 1, 10, 0, 0);
        checkRow(m, 2, 7, 0, 0);
        var three = new Detail(3L, 1, 0);
        check(reserve(m, List.of(a, b, three)).executeOrThrow() == 3, "strict success");
        checkRow(m, 3, 2, 1, 1);
        rollback.run();

        // The OR outside the ID list must never widen the mandatory key filter.
        Stock entity = new Stock(1, 1, "new", 9);
        check(m.updateBatchById(List.of(entity)).columns(Stock::getCode)
                .increment(Stock::getRevision, 1).where(Stock::getRevision).eq(Stock::getRevision)
                .and(Stock::getWarehouseId).eq(1L)
                .or(Stock::getId).eq(4L).execute() == 1, "entity filter grouping");
        checkRow(m, 4, 50, 0, 0);
        check(m.findById(1L).orElseThrow().code.equals("new"), "old columns API");
        check(m.updateBatchById(List.of(entity)).columns(Stock::getCode)
                .increment(Stock::getRevision, 1).where(Stock::getRevision).eq(Stock::getRevision).execute() == 0, "stale entity revision");
        rollback.run();

        check(m.update().set(Stock::getAvailableQty, 9)
                .where(Stock::getId).eq(1L).and(Stock::getRevision).eq(0).execute() == 1, "compare only");
        checkRow(m, 1, 9, 0, 0);
        var guarded = m.update().increment(Stock::getRevision, 1)
                .where(Stock::getId).eq(1L).and(Stock::getRevision).eq(0);
        check(guarded.execute() == 1 && guarded.execute() == 0, "single stale revision");
        checkRow(m, 1, 9, 0, 1);
        var bump = m.updateFrom(List.of(a, b)).on(Stock::getId, Detail::stockId)
                .increment(Stock::getRevision, 1).where(Stock::getRevision).eq(Detail::revision);
        check(bump.execute() == 1 && bump.execute() == 0, "per-row comparison with fixed increment");
        checkRow(m, 1, 9, 0, 1);
        checkRow(m, 2, 7, 0, 1);
        rollback.run();
    }

    private static void checkRow(StockMapper m, long id, int available, int frozen, int revision) {
        Stock row = m.findById(id).orElseThrow();
        check(row.availableQty == available && row.frozenQty == frozen && row.revision == revision,
                "stock state for id " + id);
    }
}
