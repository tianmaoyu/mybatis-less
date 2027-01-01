package io.github.tianmaoyu.less;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;
import java.util.function.Function;

/** Applies per-row values from R to a single table T, matched by its primary key. */
public sealed class BatchUpdateFrom<T, R> extends Where<T, BatchUpdateFrom<T, R>> permits BatchUpdate {
    private enum Op { SET, ADD, SUBTRACT, GUARDED_SUBTRACT, VERSION }
    private record Change<R>(Model.Col col, Op op, Function<R, ?> source) {}
    private record Row(Object id, Object[] values) {}
    private final LessMapper<T, ?> mapper;
    private final List<R> rows;
    private final Function<R, ?> id;
    private final List<Change<R>> changes = new ArrayList<>();

    BatchUpdateFrom(LessMapper<T, ?> mapper, List<R> rows, Function<R, ?> id) {
        super(Model.of(mapper));
        this.mapper = mapper;
        this.rows = rows;
        this.id = Objects.requireNonNull(id);
    }

    private BatchUpdateFrom<T, R> add(Model.Col col, Op op, Function<R, ?> source) {
        if (col == model.id || changes.stream().anyMatch(c -> c.col == col))
            throw new IllegalArgumentException("Cannot update key or duplicate column: " + col.name());
        changes.add(new Change<>(col, op, Objects.requireNonNull(source)));
        return this;
    }

    final void replace(Model.Col col, Function<R, ?> source) { add(col, Op.SET, source); }

    public <V> BatchUpdateFrom<T, R> set(Getter<T, V> target, Function<R, V> value) {
        return add(model.column(target), Op.SET, value);
    }

    public <N extends Number> BatchUpdateFrom<T, R> increment(Getter<T, N> target, Function<R, N> amount) {
        return add(model.column(target), Op.ADD, amount);
    }

    public <N extends Number> BatchUpdateFrom<T, R> decrement(Getter<T, N> target, Function<R, N> amount) {
        return add(model.column(target), Op.SUBTRACT, amount);
    }

    /** Require the current column to cover that row's amount before applying any of its assignments. */
    public <N extends Number> BatchUpdateFrom<T, R> decrementIfEnough(Getter<T, N> target, Function<R, N> amount) {
        return add(model.column(target), Op.GUARDED_SUBTRACT, amount);
    }

    public <N extends Number> BatchUpdateFrom<T, R> version(Getter<T, N> target, Function<R, N> expected) {
        if (changes.stream().anyMatch(c -> c.op == Op.VERSION))
            throw new IllegalArgumentException("Only one version field is supported");
        return add(model.column(target), Op.VERSION, expected);
    }

    private static boolean positive(Object n) {
        if (n instanceof BigDecimal decimal) return decimal.signum() > 0;
        if (n instanceof BigInteger integer) return integer.signum() > 0;
        return (n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte)
                && ((Number) n).longValue() > 0;
    }

    // Run all extractors before the first write. Use the same value for a guard and its assignment.
    private List<Row> snapshot() {
        Set<Object> keys = new HashSet<>();
        List<Row> result = new ArrayList<>(rows.size());
        for (R row : rows) {
            Object key = id.apply(row);
            model.id.check(key);
            if (key == null || !keys.add(key)) throw new IllegalArgumentException("Missing or duplicate batch key");
            Object[] values = new Object[changes.size()];
            for (int i = 0; i < changes.size(); i++) {
                Change<R> c = changes.get(i);
                Object v = c.source.apply(row);
                c.col.check(v);
                if (c.op == Op.VERSION) {
                    if (!(v instanceof Integer || v instanceof Long))
                        throw new IllegalArgumentException("Expected non-null Integer or Long version");
                } else if (c.op != Op.SET && !positive(v)) {
                    throw new IllegalArgumentException("Expected positive integer or decimal for " + c.col.name());
                }
                values[i] = v;
            }
            result.add(new Row(key, values));
        }
        return result;
    }

    public long execute() { return execute(false); }

    /** Require exact per-chunk counts. The caller must supply and roll back the transaction. */
    public long executeOrThrow() { return execute(true); }

    private long execute(boolean strict) {
        if (rows.isEmpty()) return 0;
        if (changes.isEmpty()) throw new IllegalStateException("No columns to update");
        var fill = mapper.fillRules().snapshot(model);
        changes.forEach(c -> fill.checkEditable(c.col));
        List<Row> data = snapshot();
        Sql.Bind fixed = new Sql.Bind();
        String scope = additionalFilter(fixed);
        StringBuilder audit = new StringBuilder();
        fill.updateValues().forEach((c, v) -> audit.append(", ").append(c.name()).append(" = ").append(fixed.add(v)));
        int perRow = 1; // IN key, plus each CASE's key and value
        for (var c : changes) perRow += c.op == Op.GUARDED_SUBTRACT ? 4 : 2;
        return Batches.chunks(mapper, data, perRow, fixed.size(), chunk -> {
            Sql sql = render(chunk, fixed.copy(), scope, audit.toString());
            int count = mapper.lessUpdate(sql);
            if (strict && count >= 0 && count != chunk.size())
                throw new BatchCountMismatchException(chunk.size(), count);
            return count;
        });
    }

    private Sql render(List<Row> chunk, Sql.Bind b, String scope, String audit) {
        StringJoiner set = new StringJoiner(", ");
        StringBuilder guards = new StringBuilder();
        for (int i = 0; i < changes.size(); i++) {
            var change = changes.get(i);
            String name = change.col.name();
            String lhs = name + " = ";
            switch (change.op) {
                case SET -> set.add(lhs + cases(chunk, i, b, name));
                case VERSION -> {
                    set.add(lhs + name + " + 1");
                    guards.append(" AND ").append(name).append(" = ").append(cases(chunk, i, b, "NULL"));
                }
                case ADD, SUBTRACT, GUARDED_SUBTRACT -> {
                    String sign = change.op == Op.ADD ? " + " : " - ";
                    set.add(lhs + name + sign + cases(chunk, i, b, "0"));
                    guards.append(" AND ").append(name);
                    if (change.op == Op.GUARDED_SUBTRACT)
                        guards.append(" >= ").append(cases(chunk, i, b, "NULL"));
                    else guards.append(" IS NOT NULL");
                }
            }
        }
        String keys = b.in(model.id, chunk.stream().map(Row::id).toList());
        return b.finish("UPDATE " + model.table + " SET " + set + audit + " WHERE " + keys + scope + guards);
    }

    private String cases(List<Row> chunk, int index, Sql.Bind b, String fallback) {
        StringBuilder expr = new StringBuilder("CASE ").append(model.id.name());
        for (Row row : chunk) {
            expr.append(" WHEN ").append(b.add(row.id)).append(" THEN ").append(b.add(row.values[index]));
        }
        return expr.append(" ELSE ").append(fallback).append(" END").toString();
    }
}
