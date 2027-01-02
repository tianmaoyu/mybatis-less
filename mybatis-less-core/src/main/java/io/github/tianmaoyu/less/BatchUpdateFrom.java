package io.github.tianmaoyu.less;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Function;

/** Applies per-row values from R to a single table T, matched by its primary key. */
public sealed class BatchUpdateFrom<T, R> extends Where<T, BatchUpdateFrom<T, R>> permits BatchUpdate {
    private enum Op {
        SET, ADD, SUBTRACT, GUARDED_SUBTRACT,
        EQ(" = "), NE(" <> "), GT(" > "), GE(" >= "), LT(" < "), LE(" <= ");

        final String comparison;
        Op() { this(null); }
        Op(String comparison) { this.comparison = comparison; }
        boolean isFilter() { return comparison != null; }
    }
    private record Change<R>(Model.Col col, Op op, Function<R, ?> source) {}
    private record Row(List<Object> keys, Object[] values) {}
    private final LessMapper<T, ?> mapper;
    private final List<R> rows;
    private final Map<Model.Col, Function<R, ?>> keys = new LinkedHashMap<>();
    private final Map<Model.Col, Number> fixedIncrements = new LinkedHashMap<>();
    private boolean implicitKey;
    private SqlDialect.Unnest arrays;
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

    private Delta<?> pendingDelta;
    public <N extends Number> Delta<N> set(Getter<T, N> target) {
        if (pendingDelta != null) throw new IllegalStateException("Missing batch assignment");
        var delta = new Delta<>(target);
        pendingDelta = delta;
        return delta;
    }
    public final class Delta<N extends Number> {
        private final Getter<T, N> target;
        private Delta(Getter<T, N> target) { this.target = target; }
        private BatchUpdateFrom<T, R> apply(Op op, Function<R, N> amount) {
            if (pendingDelta != this) throw new IllegalStateException("Assignment already completed");
            var result = add(model.column(target), op, amount);
            pendingDelta = null;
            return result;
        }
        public BatchUpdateFrom<T, R> plus(Function<R, N> amount) { return apply(Op.ADD, amount); }
        public BatchUpdateFrom<T, R> minus(Function<R, N> amount) { return apply(Op.SUBTRACT, amount); }
    }

    @Override public <V> RowStep<V> where(Getter<T, V> field) { return new RowStep<>(model.column(field)); }
    @Override public <V> RowStep<V> and(Getter<T, V> field, Void... none) {
        if (none.length != 0) throw new IllegalArgumentException("Expected a single getter");
        return where(field);
    }
    public final class RowStep<V> extends Step<V> {
        private final Model.Col column;
        private RowStep(Model.Col col) { super("AND", col); column = col; }

        // Row filters are always ANDed with the key and the grouped common predicates.
        private BatchUpdateFrom<T, R> filter(Op op, Function<R, V> read) {
            Objects.requireNonNull(read);
            complete();
            changes.add(new Change<>(column, op, read));
            return BatchUpdateFrom.this;
        }

        public BatchUpdateFrom<T, R> eq(Function<R, V> value) { return filter(Op.EQ, value); }
        public BatchUpdateFrom<T, R> ne(Function<R, V> value) { return filter(Op.NE, value); }
        public BatchUpdateFrom<T, R> gt(Function<R, V> value) { return filter(Op.GT, value); }
        public BatchUpdateFrom<T, R> ge(Function<R, V> value) { return filter(Op.GE, value); }
        public BatchUpdateFrom<T, R> lt(Function<R, V> value) { return filter(Op.LT, value); }
        public BatchUpdateFrom<T, R> le(Function<R, V> value) { return filter(Op.LE, value); }

        /** Inclusive bounds. Each bound occupies a separate input column in VALUES and UNNEST. */
        public BatchUpdateFrom<T, R> between(Function<R, V> lower, Function<R, V> upper) {
            Objects.requireNonNull(upper);
            filter(Op.GE, lower);
            changes.add(new Change<>(column, Op.LE, upper));
            return BatchUpdateFrom.this;
        }
    }

    private void checkAssignment(Model.Col col) {
        if (col == model.id || fixedIncrements.containsKey(col) || changes.stream().anyMatch(c -> c.col == col && !c.op.isFilter()))
            throw new IllegalArgumentException("Cannot update key or duplicate column: " + col.name());
    }

    private BatchUpdateFrom<T, R> add(Model.Col col, Op op, Function<R, ?> source) {
        checkAssignment(col);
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

    /** A fixed increment is bound once per statement, including VALUES and UNNEST. */
    public BatchUpdateFrom<T, R> increment(Getter<T, ? extends Number> target, Number amount) {
        var col = model.column(target);
        checkAssignment(col);
        col.check(amount);
        if (!Batches.positive(amount)) throw new IllegalArgumentException("Expected positive increment for " + col.name());
        fixedIncrements.put(col, amount);
        return this;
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
            var normalized = key.stream().map(v -> v instanceof BigDecimal d ? d.stripTrailingZeros() : v).toList();
            if (!seen.add(normalized)) throw new IllegalArgumentException("Duplicate batch key");
            Object[] values = new Object[changes.size()];
            for (int i = 0; i < changes.size(); i++) {
                Change<R> c = changes.get(i);
                Object v = c.source.apply(row);
                c.col.check(v);
                if (c.op.isFilter()) {
                    if (v == null) throw new IllegalArgumentException("Missing row filter value for " + c.col.name());
                } else if (c.op != Op.SET && !Batches.positive(v)) {
                    throw new IllegalArgumentException("Expected positive integer or decimal for " + c.col.name());
                }
                values[i] = v;
            }
            result.add(new Row(key, values));
        }
        return result;
    }

    /** Opt into column-wise array binding for all chunks of this update. */
    public BatchUpdateFrom<T, R> unnest() {
        arrays = statements.unnest(dialect);
        return this;
    }

    private boolean changed;
    public BatchUpdateFrom<T, R> ifChanged() { changed = true; return this; }
    public List<T> returning() { return returned(model.projection(dialect)); }
    public <V> List<V> returning(Getter<T, V> field) {
        return returned(model.column(field).select(dialect)).stream()
                .map(row -> row == null ? null : field.apply(row)).toList();
    }
    private List<T> returned(String projection) {
        String clause = statements.returning(projection);
        var result = new ArrayList<T>();
        run(false, sql -> {
            var rows = statements.writeRows(mapper, sql.suffix(clause));
            result.addAll(rows);
            return rows.size();
        });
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
        checkComplete();
        if (pendingDelta != null) throw new IllegalStateException("Missing batch assignment");
        if (rows.isEmpty()) return 0;
        if (keys.isEmpty()) throw new IllegalStateException("Missing ON for updateFrom");
        if (fixedIncrements.isEmpty() && changes.stream().allMatch(c -> c.op.isFilter())) throw new IllegalStateException("No columns to update");
        var fill = mapper.fillRules().snapshot(model);
        for (var c : changes) {
            if (c.op.isFilter()) continue;
            if (keys.containsKey(c.col)) throw new IllegalArgumentException("Cannot modify match key " + c.col.name());
            fill.checkEditable(c.col);
        }
        List<Row> data = snapshot();
        Sql.Bind fixed = new Sql.Bind();
        StringBuilder scope = new StringBuilder(additionalFilter(fixed));
        StringJoiner fixedDifferences = new StringJoiner(" OR ");
        StringJoiner fixedSet = new StringJoiner(", ");
        for (var entry : fixedIncrements.entrySet()) {
            var col = entry.getKey();
            if (keys.containsKey(col)) throw new IllegalArgumentException("Cannot modify match key " + col.name());
            fill.checkEditable(col);
            String name = dialect.column(col.name());
            String sum = name + " + " + fixed.add(entry.getValue());
            fixedSet.add(name + " = " + sum);
            if (changed && changes.stream().noneMatch(c -> c.col == col && c.op == Op.EQ))
                fixedDifferences.add(statements.changed(name, sum));
            scope.append(" AND ").append(name).append(" IS NOT NULL");
        }
        String guards = scope.toString();
        fill.updateValues().forEach((c, v) -> {
            if (keys.containsKey(c)) throw new IllegalArgumentException("Auto-filled match key: " + c.name());
            fixedSet.add(dialect.column(c.name()) + " = " + fixed.add(v));
        });
        var strategy = statements.valuesStrategy();
        int fixedCount = Sql.placeholders(guards) + Sql.placeholders(fixedSet.toString())
                + Sql.placeholders(fixedDifferences.toString());
        int perRow = keys.size() + changes.size();
        if (arrays != null) {
            fixedCount += perRow;
            perRow = 0;
        } else if (strategy == null) {
            perRow = keys.size();
            for (var c : changes) perRow += (keys.size() + 1)
                    * (1 + (c.op == Op.GUARDED_SUBTRACT ? 1 : 0) + (changed && !c.op.isFilter() ? 1 : 0));
        }
        return Batches.chunks(mapper, data, perRow, fixedCount, chunk -> {
            Sql sql = render(chunk, fixed.copy(), guards, fixedSet.toString(), fixedDifferences.toString(), strategy);
            int count = sink.applyAsInt(sql);
            if (strict && count >= 0 && count != chunk.size())
                throw new BatchCountMismatchException(chunk.size(), count);
            return count;
        });
    }

    private record Source(String from, String match, List<String> operands) {}

    /** Keep generated names disjoint from unqualified entity columns used by WHERE and SET. */
    private Source values(List<Row> chunk, Sql.Bind b, SqlDialect.Values strategy) {
        var names = new HashSet<String>();
        model.columns.forEach(c -> names.add(c.name()));
        names.add(model.table.substring(model.table.lastIndexOf('.') + 1));
        String alias = "_less_data";
        while (names.contains(alias)) alias += "_";
        List<String> aliases = new ArrayList<>();
        for (int i = 0; aliases.size() < keys.size() + changes.size(); i++) {
            if (!names.contains("_less_" + i)) aliases.add("_less_" + i);
        }
        StringJoiner match = new StringJoiner(" AND ");
        int k = 0;
        for (var key : keys.keySet()) match.add(dialect.column(key.name()) + " = " + alias + "." + dialect.column(aliases.get(k++)));
        List<String> operands = new ArrayList<>();
        for (int i = 0; i < changes.size(); i++) operands.add(alias + "." + dialect.column(aliases.get(k + i)));

        if (arrays != null) {
            List<String> parameters = new ArrayList<>(aliases.size());
            int keyIndex = 0;
            for (var key : keys.keySet()) {
                int index = keyIndex++;
                parameters.add(arrays.array(b.arrayColumn(key, arrays), chunk.size(), i -> chunk.get(i).keys.get(index)));
            }
            for (int j = 0; j < changes.size(); j++) {
                int index = j;
                var column = b.arrayColumn(changes.get(index).col, arrays);
                parameters.add(arrays.array(column, chunk.size(), i -> chunk.get(i).values[index]));
            }
            return new Source(arrays.from(parameters, alias, aliases), match.toString(), operands);
        }

        StringJoiner tuples = new StringJoiner(", ");
        for (Row row : chunk) {
            StringJoiner tuple = new StringJoiner(", ", "(", ")");
            int index = 0;
            for (var key : keys.keySet()) tuple.add(dialect.parameter(b.column(key), row.keys.get(index++)));
            for (int i = 0; i < changes.size(); i++) {
                var col = changes.get(i).col;
                Object value = row.values[i];
                tuple.add(value == null ? strategy.typedNull(model.table, col.name())
                        : dialect.parameter(b.column(col), value));
            }
            tuples.add(tuple.toString());
        }
        return new Source(strategy.from(tuples.toString(), alias, aliases), match.toString(), operands);
    }

    private Sql render(List<Row> chunk, Sql.Bind b, String scope, String fixedSet, String fixedDiff, SqlDialect.Values strategy) {
        Source source = strategy == null && arrays == null ? null : values(chunk, b, strategy);
        StringJoiner set = new StringJoiner(", ");
        StringBuilder guards = new StringBuilder();
        StringJoiner differences = new StringJoiner(" OR ");
        if (!fixedDiff.isEmpty()) differences.add(fixedDiff);
        for (int i = 0; i < changes.size(); i++) {
            var change = changes.get(i);
            String name = dialect.column(change.col.name());
            String lhs = name + " = ";
            switch (change.op) {
                case EQ, NE, GT, GE, LT, LE -> guards.append(" AND ").append(name)
                        .append(change.op.comparison).append(operand(source, chunk, i, b, "NULL"));
                case SET -> {
                    String expr = operand(source, chunk, i, b, name);
                    set.add(lhs + expr);
                    if (changed) differences.add(statements.changed(name, expr));
                }
                case ADD, SUBTRACT, GUARDED_SUBTRACT -> {
                    String sign = change.op == Op.ADD ? " + " : " - ";
                    String expr = name + sign + operand(source, chunk, i, b, "0");
                    set.add(lhs + expr);
                    if (changed) differences.add(statements.changed(name, expr));
                    guards.append(" AND ").append(name);
                    if (change.op == Op.GUARDED_SUBTRACT)
                        guards.append(" >= ").append(operand(source, chunk, i, b, "NULL"));
                    else guards.append(" IS NOT NULL");
                }
            }
        }
        if (changed) {
            if (differences.length() == 0) throw new IllegalStateException("ifChanged requires a business assignment");
            guards.append(" AND (").append(differences).append(")");
        }
        if (!fixedSet.isEmpty()) set.add(fixedSet);
        String predicate;
        if (source != null) {
            predicate = source.match;
        } else if (keys.size() == 1) {
            predicate = b.in(dialect, keys.keySet().iterator().next(), chunk.stream().map(r -> r.keys.get(0)).toList());
        } else {
            StringJoiner terms = new StringJoiner(" OR ", "(", ")");
            for (var row : chunk) terms.add(match(row, b));
            predicate = terms.toString();
        }
        return b.finish("UPDATE " + dialect.table(model.table) + " SET " + set
                + (source == null ? "" : source.from) + " WHERE " + predicate + scope + guards);
    }

    private String match(Row row, Sql.Bind b) {
        StringJoiner term = new StringJoiner(" AND ", "(", ")");
        int i = 0;
        for (var key : keys.keySet()) term.add(dialect.column(key.name()) + " = " + b.add(row.keys.get(i++)));
        return term.toString();
    }

    private String operand(Source source, List<Row> chunk, int index, Sql.Bind b, String fallback) {
        if (source != null) return source.operands.get(index);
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
