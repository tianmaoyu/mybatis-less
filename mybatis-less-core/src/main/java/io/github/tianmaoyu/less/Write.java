package io.github.tianmaoyu.less;

import java.util.*;

/** Single-statement UPDATE and DELETE results. */
public abstract sealed class Write<T, S extends Write<T, S>> extends Where<T, S> permits Update, Delete {
    private final LessMapper<T, ?> target;

    Write(LessMapper<T, ?> mapper) { super(mapper); target = mapper; }
    abstract Sql build();
    private final Map<Model.Col, String> order = new LinkedHashMap<>();
    private Integer limit;
    private boolean skip;
    private Order pendingOrder;

    public final Order orderBy(Getter<T, ?> field) {
        if (pendingOrder != null) throw new IllegalStateException("Missing order direction");
        return pendingOrder = new Order(model.column(field));
    }
    public final class Order {
        private final Model.Col col;
        private Order(Model.Col col) { this.col = col; }
        private S direction(String direction) {
            if (pendingOrder != this) throw new IllegalStateException("Order already specified");
            pendingOrder = null;
            order.put(col, direction);
            return self();
        }
        public S asc() { return direction(" ASC"); }
        public S desc() { return direction(" DESC"); }
    }
    public final S limit(int rows) {
        if (rows < 1) throw new IllegalArgumentException("Positive limit required");
        limit = rows;
        return self();
    }
    public final S skipLocked() { skip = true; return self(); }

    final String writeFilter(Sql.Bind b, String guards) {
        if (pendingOrder != null) throw new IllegalStateException("Missing order direction");
        String predicate = filter(b, true) + guards;
        if (limit == null) {
            if (!order.isEmpty() || skip) throw new IllegalStateException("Specify a write limit");
            return predicate;
        }
        StringJoiner sort = new StringJoiner(", ");
        order.forEach((col, dir) -> sort.add(dialect.column(col.name()) + dir));
        String key = dialect.column(model.id.name());
        if (!order.containsKey(model.id)) sort.add(key + " ASC");
        return statements.limitedWrite(dialect.table(model.table), key, predicate, sort.toString(), b.add(limit), skip);
    }

    public final SqlPreview preview() { return SqlPreview.of(build()); }

    private List<T> returned(String projection) {
        String clause = statements.returning(projection);
        return statements.writeRows(target, build().suffix(clause));
    }

    public final List<T> returning() { return returned(model.projection(dialect)); }

    public final <V> List<V> returning(Getter<T, V> field) {
        return returned(model.column(field).select(dialect)).stream()
                .map(row -> row == null ? null : field.apply(row)).toList();
    }

    /** Refuse unbounded writes before execution, even outside an explicit transaction. */
    public final Optional<T> returningOne() {
        if (!singleKey()) throw new IllegalStateException("returningOne requires a top-level primary-key equality without OR");
        List<T> rows = returning();
        if (rows.size() > 1) throw new IllegalStateException("Mapped primary key is not unique");
        return rows.stream().findFirst();
    }
}
