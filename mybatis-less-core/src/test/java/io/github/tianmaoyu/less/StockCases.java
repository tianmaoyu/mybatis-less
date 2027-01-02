package io.github.tianmaoyu.less;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/** Reuse the same scenarios on both database products. */
public final class StockCases {
    static final String DDL = """
        CREATE TEMPORARY TABLE less_stock (
            id BIGINT PRIMARY KEY, warehouse_id BIGINT NOT NULL, material_code VARCHAR(64) NOT NULL,
            available_qty INTEGER NOT NULL CHECK (available_qty >= 0),
            frozen_qty INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 0,
            create_id BIGINT NOT NULL, create_name VARCHAR(64) NOT NULL, update_time TIMESTAMP NULL,
            note VARCHAR(64) DEFAULT 'db', source_name VARCHAR(64), update_id BIGINT,
            db_value INTEGER NOT NULL DEFAULT 17, UNIQUE (warehouse_id, material_code)
        )
        """;

    public static class Audit {
        public Long createId;
        public String createName;
        public LocalDateTime updateTime;
        public Long updateId;
        public Long getUpdateId() { return updateId; }
        public LocalDateTime getUpdateTime() { return updateTime; }
        public Long getCreateId() { return createId; }
        public String getCreateName() { return createName; }
    }

    @Table("less_stock")
    public static class Stock extends Audit {
        public Long id;
        public Long warehouseId;
        @Column("material_code") public String code;
        public Integer availableQty;
        public Integer frozenQty = 0;
        public Integer revision = 0;
        public Integer getFrozenQty() { return frozenQty; }
        public Integer getRevision() { return revision; }
        @Column(defaultIfNull = true) public String note;
        public String sourceName;
        @Column(readOnly = true) public Integer dbValue;
        @Ignore public String display;
        public Stock() {}
        Stock(long id, long warehouseId, String code, int qty) {
            this.id = id;
            this.warehouseId = warehouseId;
            this.code = code;
            this.availableQty = qty;
        }
        public Long getId() { return id; }
        public Long getWarehouseId() { return warehouseId; }
        public String getCode() { return code; }
        public Integer getAvailableQty() { return availableQty; }
        public String getNote() { return note; }
        public Integer getDbValue() { return dbValue; }
    }

    static final AtomicLong actor = new AtomicLong(77L);
    static final AtomicInteger ticks = new AtomicInteger();
    static final LocalDateTime BASE = LocalDateTime.of(2026, 1, 1, 12, 0);
    static final FillRules RULES = FillRules.builder()
            .audit(actor::get, () -> "User " + actor.get(), () -> BASE.plusSeconds(ticks.incrementAndGet()))
            .defaultOnInsert("source_name", () -> "import")
            .onWrite("absent_column", () -> { throw new AssertionError("Not on this table"); })
            .build();

    public interface AppMapper<T> extends LessMapper<T, Long> {
        @Override default FillRules fillRules() { return RULES; }
        @Override default int batchSize() { return 2; }
    }

    public interface StockMapper extends AppMapper<Stock> {
        long xmlCount();
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void rejects(Class<? extends RuntimeException> expected, Runnable work) {
        try { work.run(); }
        catch (RuntimeException e) {
            if (expected.isInstance(e)) return;
            throw e;
        }
        throw new AssertionError("Expected " + expected.getSimpleName());
    }

    static void run(StockMapper m) {
        ticks.set(0);
        actor.set(77L);
        Stock a = new Stock(101, 1, "O'Reilly", 5);
        Stock b = new Stock(102, 1, "M-02", 5);
        Stock c = new Stock(103, 2, "M-02", 8);
        a.createId = -1L;
        a.createName = "untrusted";
        a.updateId = -2L;
        a.updateTime = BASE;
        b.note = "manual";
        b.sourceName = "other";
        List<Stock> rows = List.of(a, b, c);
        check(m.insertBatch(rows) == 3 && ticks.get() == 0, "no update clock on insert");
        check(a.createId == -1L && a.updateTime.equals(BASE), "inputs are not mutated");
        Stock saved = m.findById(101L).orElseThrow();
        check(saved.createId == 77 && saved.createName.equals("User 77") && saved.updateTime == null,
                "inherited authoritative fields");
        check(saved.updateId == null && saved.note.equals("db") && saved.dbValue == 17
                && saved.sourceName.equals("import"), "database and application defaults");
        check(m.findById(102L).orElseThrow().sourceName.equals("other"), "preserve explicit insert value");
        check(m.findById(103L).orElseThrow().createName.equals("User 77"), "same creator in second chunk");
        actor.set(88L);
        check(m.findById(999L).isEmpty() && m.findByIds(List.of(101L, 103L)).size() == 2, "ID lookup");
        var q = m.query().where(Stock::getWarehouseId).eq(1L)
                .andGroup(g -> g.where(Stock::getCode).eq("O'Reilly").or(Stock::getCode).eq("M-02"))
                .and(Stock::getCode).eqIfPresent(null).orderByDesc(Stock::getAvailableQty);
        check(q.count() == 2 && q.page(2, 1).records().get(0).id == 102, "groups, count and order");
        check(q.slice(1, 1).hasNext() && q.page(5, 1).records().isEmpty() && q.exists(), "slice and page");
        check(m.query().select(Stock::getCode).where(Stock::getId).eq(101L)
                .one().orElseThrow().code.equals("O'Reilly"), "project and bind");
        rejects(IllegalStateException.class, q::one);
        check(m.query().where(Stock::getId).in(List.of()).list().isEmpty(), "empty IN");
        rejects(IllegalStateException.class, () -> m.delete().where(Stock::getCode).eqIfPresent(null).execute());
        rejects(IllegalStateException.class, () -> m.update().setNull(Stock::getNote).execute());
        rejects(IllegalStateException.class, () -> m.update().where(Stock::getId).eq(101L).execute());
        rejects(IllegalArgumentException.class, () -> m.update().set(Stock::getCreateId, 12L).where(Stock::getId).eq(101L).execute());
        rejects(IllegalArgumentException.class, () -> m.update().set(Stock::getUpdateId, -1L).where(Stock::getId).eq(101L).execute());
        rejects(IllegalArgumentException.class, () -> m.update().setNull(Stock::getUpdateTime).where(Stock::getId).eq(101L).execute());
        rejects(IllegalArgumentException.class, () -> m.update().set(Stock::getDbValue, 12).where(Stock::getId).eq(101L).execute());
        rejects(IllegalArgumentException.class, () -> m.updateBatchById(rows).columns(Stock::getCreateName).execute());
        rejects(IllegalArgumentException.class, () -> m.updateBatchById(List.of(a, b, a)).columns(Stock::getCode).execute());
        check(ticks.get() == 0, "rejected writes must not invoke audit suppliers");
        check(m.update().decrement(Stock::getAvailableQty, 3).where(Stock::getId).eq(101L)
                .and(Stock::getAvailableQty).ge(3).execute() == 1, "guarded deduction");
        Stock updated = m.findById(101L).orElseThrow();
        check(updated.createId == 77 && updated.createName.equals("User 77") && updated.updateId == 88
                && updated.updateTime.equals(BASE.plusSeconds(1)), "single update preserves creator");
        check(m.update().decrement(Stock::getAvailableQty, 3).where(Stock::getId).eq(101L)
                .and(Stock::getAvailableQty).ge(3).execute() == 0, "prevent overdraft");
        check(m.update().setNull(Stock::getNote).where(Stock::getId).eq(102L)
                .and(g -> g.where(Stock::getId).eq(102L).or(Stock::getId).eq(103L)).execute() == 1, "group OR under key equality");
        check(m.findById(102L).orElseThrow().note == null, "explicit null");
        a.availableQty = 6;
        b.availableQty = 7;
        c.availableQty = 10;
        int before = ticks.get();
        check(m.updateBatchById(rows).columns(Stock::getAvailableQty).execute() == 3, "batch update");
        check(ticks.get() == before + 1, "one update snapshot");
        saved = m.findById(101L).orElseThrow();
        check(saved.createId == 77 && saved.updateId == 88 && saved.availableQty == 6
                && saved.updateTime.equals(BASE.plusSeconds(before + 1)), "update audit");
        Stock last = m.findById(103L).orElseThrow();
        check(last.availableQty == 10 && saved.updateTime.equals(last.updateTime)
                && last.updateId == 88L && last.createName.equals("User 77"), "second chunk");
        check(m.insert(new Stock(104, 1, "M-04", 1)) == 1, "single insert");
        check(m.deleteById(104L) == 1 && m.deleteByIds(List.of(101L, 102L)) == 2, "delete keys");
        check(m.delete().where(Stock::getWarehouseId).eq(2L).execute() == 1, "conditional delete");
        check(m.query().count() == 0 && m.insertBatch(List.of()) == 0 && m.deleteByIds(List.of()) == 0, "empty");
    }
}
