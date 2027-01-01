package io.github.tianmaoyu.less;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.*;
import java.util.function.Function;

/** Applies per-row values from R to a single table T, matched by its primary key. */
public sealed class BatchUpdateFrom<T, R> extends Where<T, BatchUpdateFrom<T, R>> permits BatchUpdate {
    private enum Op { SET, ADD, SUBTRACT, GUARDED_SUBTRACT, VERSION, MINIMUM }
    private record Change<R>(Model.Col col, Op op, Function<R, ?> source) {}
    private record Row(List<Object> keys, Object[] values) {}
    private final LessMapper<T, ?> mapper;
    private final List<R> rows;
    private final Map<Model.Col, Function<R, ?>> keys = new LinkedHashMap<>();
    private boolean implicitKey;
    private final List<Change<R>> changes = new ArrayList<>();

    BatchUpdateFrom(LessMapper<T, ?> mapper, List<R> rows, Function<R, ?> id) {
        super(mapper);
        this.mapper = mapper;
        this.rows = rows;
        if (id != null) {
            keys.put(model.id, id);
            implicitKey = true;
        }
    }

    final void changeKey() {
        if (!implicitKey) throw new IllegalStateException("Match key already configured");
        implicitKey = false;
        keys.clear();
    }

    /** Multiple ON calls form a composite unique key. No live table is joined. */
    public <V> BatchUpdateFrom<T, R> on(Getter<T, V> target, Function<R, V> source) {
        if (implicitKey) throw new IllegalStateException("Use updateFrom for explicit ON");
        var c = model.column(target);
        if (keys.putIfAbsent(c, Objects.requireNonNull(source)) != null)
            throw new IllegalArgumentException("Duplicate match column: " + c.name());
        return this;
    }

    public <N extends Number> Delta<N> set(Getter<T, N> target) { return new Delta<>(target); }
    public final class Delta<N extends Number> {
        private final Getter<T, N> target;
        private Delta(Getter<T, N> target) { this.target = target; }
        public BatchUpdateFrom<T, R> plus(Function<R, N> amount) { return increment(target, amount); }
        public BatchUpdateFrom<T, R> minus(Function<R, N> amount) { return decrement(target, amount); }
    }

    @Override public <V> RowStep<V> where(Getter<T, V> field) { return new RowStep<>(model.column(field)); }
    @Override public <V> RowStep<V> and(Getter<T, V> field, Void... none) {
        if (none.length != 0) throw new IllegalArgumentException("Expected a single getter");
        return where(field);
    }
    public final class RowStep<V> extends Step<V> {
        private final Model.Col column;
        private RowStep(Model.Col col) { super("AND", col); column = col; }
        /** A mandatory per-row lower bound, outside any optional OR expressions. */
        public BatchUpdateFrom<T, R> ge(Function<R, V> value) {
            changes.add(new Change<>(column, Op.MINIMUM, Objects.requireNonNull(value)));
            return BatchUpdateFrom.this;
        }
    }

    private BatchUpdateFrom<T, R> add(Model.Col col, Op op, Function<R, ?> source) {
        if (col == model.id || changes.stream().anyMatch(c -> c.col == col && c.op != Op.MINIMUM))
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
        Set<List<Object>> seen = new HashSet<>();
        List<Row> result = new ArrayList<>(rows.size());
        for (R row : rows) {
            List<Object> key = new ArrayList<>();
            keys.forEach((col, read) -> {
                Object part = read.apply(row);
                col.check(part);
                if (part == null) throw new IllegalArgumentException("Missing match column: " + col.name());
                key.add(part);
            });
            if (!seen.add(key)) throw new IllegalArgumentException("Duplicate batch key");
            Object[] values = new Object[changes.size()];
            for (int i = 0; i < changes.size(); i++) {
                Change<R> c = changes.get(i);
                Object v = c.source.apply(row);
                c.col.check(v);
                if (c.op == Op.MINIMUM) {
                    if (v == null) throw new IllegalArgumentException("Missing lower bound");
                } else if (c.op == Op.VERSION) {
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

    public long execute() { return run(false, mapper::lessUpdate); }
    public List<SqlPreview> preview() {
        List<SqlPreview> result = new ArrayList<>();
        run(false, sql -> { result.add(SqlPreview.of(sql)); return 0; });
        return List.copyOf(result);
    }

    /** Require exact per-chunk counts. The caller must supply and roll back the transaction. */
    public long executeOrThrow() { return run(true, mapper::lessUpdate); }

    private long run(boolean strict, java.util.function.ToIntFunction<Sql> sink) {
        if (rows.isEmpty()) return 0;
        if (keys.isEmpty()) throw new IllegalStateException("Missing ON for updateFrom");
        if (changes.stream().allMatch(c -> c.op == Op.MINIMUM)) throw new IllegalStateException("No columns to update");
        var fill = mapper.fillRules().snapshot(model);
        for (var c : changes) {
            if (c.op == Op.MINIMUM) continue;
            if (keys.containsKey(c.col)) throw new IllegalArgumentException("Cannot modify match key " + c.col.name());
            fill.checkEditable(c.col);
        }
        List<Row> data = snapshot();
        Sql.Bind fixed = new Sql.Bind();
        String scope = additionalFilter(fixed);
        StringBuilder audit = new StringBuilder();
        fill.updateValues().forEach((c, v) -> {
            if (keys.containsKey(c)) throw new IllegalArgumentException("Auto-filled match key: " + c.name());
            audit.append(", ").append(dialect.column(c.name())).append(" = ").append(fixed.add(v));
        });
        int perRow = keys.size();
        for (var c : changes) perRow += (keys.size() + 1) * (c.op == Op.GUARDED_SUBTRACT ? 2 : 1);
        return Batches.chunks(mapper, data, perRow, fixed.size(), chunk -> {
            Sql sql = render(chunk, fixed.copy(), scope, audit.toString());
            int count = sink.applyAsInt(sql);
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
            String name = dialect.column(change.col.name());
            String lhs = name + " = ";
            switch (change.op) {
                case MINIMUM -> guards.append(" AND ").append(name).append(" >= ").append(cases(chunk, i, b, "NULL"));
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
        String predicate;
        if (keys.size() == 1) {
            predicate = b.in(dialect, keys.keySet().iterator().next(), chunk.stream().map(r -> r.keys.get(0)).toList());
        } else {
            StringJoiner terms = new StringJoiner(" OR ", "(", ")");
            for (var row : chunk) terms.add(match(row, b));
            predicate = terms.toString();
        }
        return b.finish("UPDATE " + dialect.table(model.table) + " SET " + set + audit + " WHERE " + predicate + scope + guards);
    }

    private String match(Row row, Sql.Bind b) {
        StringJoiner term = new StringJoiner(" AND ", "(", ")");
        int i = 0;
        for (var key : keys.keySet()) term.add(dialect.column(key.name()) + " = " + b.add(row.keys.get(i++)));
        return term.toString();
    }

    private String cases(List<Row> chunk, int index, Sql.Bind b, String fallback) {
        StringBuilder expr = new StringBuilder("CASE");
        boolean single = keys.size() == 1;
        if (single) expr.append(" ").append(dialect.column(keys.keySet().iterator().next().name()));
        for (Row row : chunk) {
            String test = single ? b.add(row.keys.get(0)) : match(row, b);
            expr.append(" WHEN ").append(test).append(" THEN ").append(dialect.parameter(b.column(changes.get(index).col), row.values[index]));
        }
        return expr.append(" ELSE ").append(fallback).append(" END").toString();
    }
}
