package io.github.tianmaoyu.less;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Reuse the same scenarios on both database products. */
public final class StockCases {
    static final String DDL = """
        CREATE TEMPORARY TABLE less_stock (
            id BIGINT PRIMARY KEY, warehouse_id BIGINT NOT NULL, material_code VARCHAR(64) NOT NULL,
            available_qty INTEGER NOT NULL CHECK (available_qty >= 0),
            frozen_qty INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 0,
            create_id BIGINT NOT NULL, grid_name VARCHAR(64) NOT NULL, grid_time TIMESTAMP NOT NULL,
            note VARCHAR(64) DEFAULT 'db', source_name VARCHAR(64), updated_by BIGINT,
            db_value INTEGER NOT NULL DEFAULT 17, UNIQUE (warehouse_id, material_code)
        )
        """;

    public static class Audit {
        public Long createId;
        public String gridName;
        public LocalDateTime gridTime;
        public Long updatedBy;
        public Long getCreateId() { return createId; }
        public String getGridName() { return gridName; }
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

    static final AtomicInteger ticks = new AtomicInteger();
    static final LocalDateTime BASE = LocalDateTime.of(2026, 1, 1, 12, 0);
    static final FillRules RULES = FillRules.builder()
            .onInsert("create_id", () -> 77L)
            .onWrite("grid_name", () -> "A1")
            .onWrite("grid_time", () -> BASE.plusSeconds(ticks.incrementAndGet()))
            .onUpdate("updated_by", () -> 88L)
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
        Stock a = new Stock(101, 1, "O'Reilly", 5);
        Stock b = new Stock(102, 1, "M-02", 5);
        Stock c = new Stock(103, 2, "M-02", 8);
        a.createId = -1L;
        a.gridName = "untrusted";
        b.note = "manual";
        b.sourceName = "other";
        List<Stock> rows = List.of(a, b, c);
        check(m.insertBatch(rows) == 3 && ticks.get() == 1, "one fill snapshot across chunks");
        check(a.createId == -1L && a.gridTime == null, "inputs are not mutated");
        Stock saved = m.findById(101L).orElseThrow();
        check(saved.createId == 77 && saved.gridName.equals("A1") && saved.gridTime.equals(BASE.plusSeconds(1)),
                "inherited authoritative fields");
        check(saved.updatedBy == null && saved.note.equals("db") && saved.dbValue == 17
                && saved.sourceName.equals("import"), "database and application defaults");
        check(m.findById(102L).orElseThrow().sourceName.equals("other"), "preserve explicit insert value");
        check(m.findById(103L).orElseThrow().gridTime.equals(saved.gridTime), "same timestamp in second chunk");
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
        rejects(IllegalStateException.class, () -> m.update().byId(101L).execute());
        rejects(IllegalArgumentException.class, () -> m.update().set(Stock::getCreateId, 12L).byId(101L).execute());
        rejects(IllegalArgumentException.class, () -> m.update().set(Stock::getDbValue, 12).byId(101L).execute());
        rejects(IllegalArgumentException.class, () -> m.updateBatchById(rows).columns(Stock::getGridName).execute());
        rejects(IllegalArgumentException.class, () -> m.updateBatchById(List.of(a, b, a)).columns(Stock::getCode).execute());
        check(m.update().decrement(Stock::getAvailableQty, 3).byId(101L)
                .where(Stock::getAvailableQty).ge(3).execute() == 1, "guarded deduction");
        check(m.update().decrement(Stock::getAvailableQty, 3).byId(101L)
                .where(Stock::getAvailableQty).ge(3).execute() == 0, "prevent overdraft");
        check(m.update().setNull(Stock::getNote).byId(102L)
                .where(Stock::getId).eq(102L).or(Stock::getId).eq(103L).execute() == 1, "group byId with OR");
        check(m.findById(102L).orElseThrow().note == null, "explicit null");
        a.availableQty = 6;
        b.availableQty = 7;
        c.availableQty = 10;
        int before = ticks.get();
        check(m.updateBatchById(rows).columns(Stock::getAvailableQty).execute() == 3, "batch update");
        check(ticks.get() == before + 1, "one update snapshot");
        saved = m.findById(101L).orElseThrow();
        check(saved.createId == 77 && saved.updatedBy == 88 && saved.availableQty == 6
                && saved.gridTime.equals(BASE.plusSeconds(before + 1)), "update audit");
        check(m.findById(103L).orElseThrow().availableQty == 10, "second chunk");
        check(m.insert(new Stock(104, 1, "M-04", 1)) == 1, "single insert");
        check(m.deleteById(104L) == 1 && m.deleteByIds(List.of(101L, 102L)) == 2, "delete keys");
        check(m.delete().where(Stock::getWarehouseId).eq(2L).execute() == 1, "conditional delete");
        check(m.query().count() == 0 && m.insertBatch(List.of()) == 0 && m.deleteByIds(List.of()) == 0, "empty");
    }
}
