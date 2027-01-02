package io.github.tianmaoyu.less;

import java.math.BigDecimal;
import java.util.List;
import static io.github.tianmaoyu.less.StockCases.*;

final class SqlStyleCases {
    record Line(Long stockId, Integer qty) {}

    @SuppressWarnings("unchecked")
    static void run(StockMapper m) {
        actor.set(77L);
        var a = new Stock(11, 1, "A", 10);
        var b = new Stock(12, 1, "B", 20);
        var c = new Stock(13, 2, "A", 30);
        check(m.insert(List.of(a, b)) == 2, "insert list overload");
        c.note = "omit me";
        var add = m.insertInto(Stock::getId, Stock::getWarehouseId, Stock::getCode, Stock::getAvailableQty)
                .values(c);
        check(add.preview().size() == 1 && m.xmlCount() == 2, "preview has no writes");
        check(add.execute() == 1, "selected insert");
        var stored = m.findById(13L).orElseThrow();
        check(stored.note.equals("db") && stored.createId == 77L, "defaults and audit");

        var query = m.select(Stock::getId, Stock::getCode)
                .where(Stock::getWarehouseId).eq(1L)
                .and(q -> q.where(Stock::getCode).eq("A").or(Stock::getCode).eq("B"))
                .optional(q -> q.and(Stock::getNote).eq(" ").and(Stock::getRevision).eq(null))
                .orderBy(Stock::getId).desc();
        check(query.preview().parameters().equals(List.of(1L, "A", "B")), "preview order");
        check(query.first().orElseThrow().id == 12L, "first");
        check(query.limit(1).offset(1).list().get(0).id == 11L, "limit offset");
        var codes = m.select(Stock::getCode).distinct();
        check(codes.count() == 2 && codes.orderBy(Stock::getCode).asc().values().equals(List.of("A","B")),
                "typed distinct values");
        check(m.select(Stock::getCode).where(Stock::getId).eq(11L).value().orElseThrow().equals("A"), "value");
        check(m.select().where(Stock::getId).notIn(List.of(11L, 13L)).one().orElseThrow().id == 12L, "not in");
        rejects(IllegalArgumentException.class, () -> m.delete().where(Stock::getId).notIn(List.of()));
        check(m.select().sum(Stock::getAvailableQty).compareTo(BigDecimal.valueOf(60)) == 0, "sum");
        check(m.select().avg(Stock::getAvailableQty).compareTo(BigDecimal.valueOf(20)) == 0, "avg");
        check(m.select().max(Stock::getAvailableQty) == 30 && m.select().min(Stock::getAvailableQty) == 10, "extremes");
        CursorPage<Stock, Long> start = m.select().cursor(null, 2);
        check(start.hasNext() && start.nextCursor() == 12L, "cursor first");
        check(m.select().cursor(start.nextCursor(), 2).records().get(0).id == 13L, "cursor next");
        check(m.select().where(Stock::getId).eq(12L).forUpdate().one().isPresent(), "lock");

        check(m.update().set(Stock::getAvailableQty).plus(2).where(Stock::getId).eq(11L).execute() == 1, "arithmetic");
        check(m.update().set(Stock::getFrozenQty).to(Stock::getAvailableQty).where(Stock::getId).eq(11L).execute() == 1, "copy");
        check(m.update().set(Stock::getAvailableQty).minus(2).where(Stock::getId).eq(11L).execute() == 1, "minus");
        check(m.findById(11L).orElseThrow().frozenQty == 12, "copy source value");
        check(m.update().setNull(Stock::getNote).where(Stock::getId).eq(11L).execute() == 1, "nullable projection");
        check(m.select(Stock::getNote).where(Stock::getId).eq(11L).values().get(0) == null, "null scalar");
        a.id = null;
        c.id = null;
        a.availableQty = 7;
        c.availableQty = 2;
        check(m.update(List.of(a, c)).set(Stock::getAvailableQty)
                .matchBy(Stock::getWarehouseId, Stock::getCode).executeOrThrow() == 2, "composite key");
        var details = List.of(new Line(11L, 5), new Line(13L, 5));
        var reserve = m.updateFrom(details)
                .set(Stock::getAvailableQty).minus(Line::qty)
                .set(Stock::getFrozenQty).plus(Line::qty)
                .on(Stock::getId, Line::stockId)
                .where(Stock::getWarehouseId).in(List.of(1L, 2L))
                .and(Stock::getAvailableQty).ge(Line::qty);
        check(reserve.preview().size() == 1 && reserve.execute() == 1, "DTO update");
        var first = m.findById(11L).orElseThrow();
        check(first.availableQty == 2 && first.frozenQty == 17, "moved");
        check(m.findById(13L).orElseThrow().frozenQty == 0, "insufficient");
        rejects(IllegalStateException.class, () -> m.updateFrom(details)
                .set(Stock::getAvailableQty).minus(Line::qty).execute());
        rejects(IllegalArgumentException.class, () -> m.update(List.of(a, a))
                .set(Stock::getAvailableQty).matchBy(Stock::getWarehouseId, Stock::getCode).execute());
        check(m.delete().where(Stock::getId).in(List.of(11L)).preview().sql().contains("IN (?)"), "delete preview");
    }
}
