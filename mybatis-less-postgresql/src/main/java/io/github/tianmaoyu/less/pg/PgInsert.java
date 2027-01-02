package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.*;
import java.util.*;

public final class PgInsert<T> extends Insert<T> {
    private static final String TARGET = "_less_target";
    private enum Action { NOTHING, UPDATE }
    private enum Source { EXCLUDED }
    private record Increment<T>(Getter<T, ? extends Number> field, Number amount) {}
    private record Filter<T>(Getter<T, ?> field, String op, Object value) {}

    private final PgMapper<T, ?> mapper;
    private final List<Getter<T, ?>> target = new ArrayList<>();
    private final List<Getter<T, ?>> updates = new ArrayList<>();
    private final List<Increment<T>> increments = new ArrayList<>();
    private final List<Filter<T>> filters = new ArrayList<>();
    private Action action;
    private Getter<T, ? extends Number> newer;
    private boolean changed;
    private SqlDialect.Unnest arrays;

    public PgInsert<T> unnest() {
        arrays = mapper.sqlDialect().unnest(mapper.columnDialect());
        return this;
    }
    @Override protected SqlDialect.Unnest insertArrays() { return arrays; }
    private Condition<?> pending;

    PgInsert(PgMapper<T, ?> mapper, Getter<T, ?>... fields) {
        super(mapper, fields);
        this.mapper = mapper;
    }

    @Override public PgInsert<T> values(T row) { super.values(row); return this; }
    @Override public PgInsert<T> values(List<T> rows) { super.values(rows); return this; }

    @SafeVarargs
    public final PgInsert<T> onConflict(Getter<T, ?>... keys) {
        if (keys.length == 0 || !target.isEmpty()) throw new IllegalArgumentException("Specify the conflict key once");
        for (var key : keys) target.add(key);
        return this;
    }

    private void action(Action next) {
        if (target.isEmpty() || action != null)
            throw new IllegalStateException("Expected one ON CONFLICT target before the action");
        action = next;
    }

    @SafeVarargs
    public final PgInsert<T> doUpdate(Getter<T, ?>... fields) {
        action(Action.UPDATE);
        for (var field : fields) updates.add(field);
        return this;
    }

    public PgInsert<T> doNothing() { action(Action.NOTHING); return this; }

    private void requireUpdate() {
        if (action != Action.UPDATE || pending != null)
            throw new IllegalStateException("Expected DO UPDATE with no unfinished condition");
    }

    /** Add each incoming amount to the stored value in the conflict branch. */
    public PgInsert<T> increment(Getter<T, ? extends Number> field) {
        requireUpdate();
        increments.add(new Increment<>(Objects.requireNonNull(field), null));
        return this;
    }

    /** Add a bound constant instead of the proposed row's value. */
    public <N extends Number> PgInsert<T> increment(Getter<T, N> field, N amount) {
        requireUpdate();
        increments.add(new Increment<>(Objects.requireNonNull(field), Objects.requireNonNull(amount)));
        return this;
    }

    /** Accept a strictly newer incoming value and store it alongside the business fields. */
    public PgInsert<T> ifNewer(Getter<T, ? extends Number> field) {
        requireUpdate();
        if (newer != null) throw new IllegalArgumentException("Only one freshness check is supported");
        newer = Objects.requireNonNull(field);
        return this;
    }

    public PgInsert<T> ifChanged() { requireUpdate(); changed = true; return this; }

    public <V> Condition<V> where(Getter<T, V> field) {
        requireUpdate();
        var step = new Condition<>(Objects.requireNonNull(field));
        pending = step;
        return step;
    }
    public <V> Condition<V> and(Getter<T, V> field) { return where(field); }

    public final class Condition<V> {
        private final Getter<T, V> field;
        private Condition(Getter<T, V> field) { this.field = field; }
        private PgInsert<T> compare(String op, Object value) {
            if (pending != this) throw new IllegalStateException("Condition already completed");
            filters.add(new Filter<>(field, op, value));
            pending = null;
            return PgInsert.this;
        }
        /** Compare the stored column to the same column of this EXCLUDED row. */
        public PgInsert<T> eqExcluded() { return compare(" = ", Source.EXCLUDED); }
        public PgInsert<T> eq(V value) { return compare(" = ", Objects.requireNonNull(value)); }
        public PgInsert<T> ne(V value) { return compare(" <> ", Objects.requireNonNull(value)); }
        public PgInsert<T> gt(V value) { return compare(" > ", Objects.requireNonNull(value)); }
        public PgInsert<T> ge(V value) { return compare(" >= ", Objects.requireNonNull(value)); }
        public PgInsert<T> lt(V value) { return compare(" < ", Objects.requireNonNull(value)); }
        public PgInsert<T> le(V value) { return compare(" <= ", Objects.requireNonNull(value)); }
        public PgInsert<T> isNull() { return compare(" IS NULL", null); }
        public PgInsert<T> isNotNull() { return compare(" IS NOT NULL", null); }
    }

    @Override protected String suffix(InsertContext context, boolean returning) {
        String tail = "";
        if (!target.isEmpty()) {
            Set<String> keys = new LinkedHashSet<>();
            for (var field : target) {
                if (!keys.add(context.column(field, false))) throw new IllegalArgumentException("Duplicate conflict key");
            }
            tail = " ON CONFLICT (" + String.join(", ", keys) + ") DO ";
            tail += action == Action.NOTHING ? "NOTHING" : update(context, keys);
        }
        return returning ? tail + " RETURNING " + context.projection() : tail;
    }

    private String update(InsertContext context, Set<String> keys) {
        requireUpdate();
        if (updates.isEmpty() && increments.isEmpty()) throw new IllegalStateException("Missing update columns");
        context.alias(TARGET);
        context.checkDistinct(target);
        Set<String> assigned = new HashSet<>(keys);
        StringJoiner set = new StringJoiner(", ");
        StringJoiner guards = new StringJoiner(" AND ", " WHERE ", "").setEmptyValue("");
        StringJoiner differences = new StringJoiner(" OR ", "(", ")").setEmptyValue("");
        for (var field : updates) {
            String col = context.column(field, true);
            claim(assigned, col);
            set.add(col + " = EXCLUDED." + col);
            if (changed) differences.add(PgDialect.INSTANCE.changed(TARGET + "." + col, "EXCLUDED." + col));
        }
        Set<String> compared = new HashSet<>();
        for (var filter : filters) {
            String col = context.name(filter.field);
            String rhs;
            if (filter.value == Source.EXCLUDED) {
                context.column(filter.field, false);
                context.requireValues(filter.field, Objects::nonNull);
                compared.add(col);
                rhs = "EXCLUDED." + col;
            } else {
                rhs = filter.value == null ? "" : context.parameter(filter.field, filter.value);
            }
            guards.add(TARGET + "." + col + filter.op + rhs);
        }
        for (var add : increments) {
            var field = add.field;
            String col = context.column(field, true);
            claim(assigned, col);
            String current = TARGET + "." + col;
            String rhs;
            if (add.amount == null) {
                context.requireValues(field, Number.class::isInstance);
                rhs = "EXCLUDED." + col;
            } else {
                rhs = context.parameter(field, add.amount);
            }
            String sum = current + " + " + rhs;
            guards.add(current + " IS NOT NULL");
            set.add(col + " = " + sum);
            // An explicitly incremented comparison token must not defeat ifChanged().
            if (changed && (add.amount == null || !compared.contains(col)))
                differences.add(PgDialect.INSTANCE.changed(current, sum));
        }
        if (newer != null) {
            String col = context.column(newer, true);
            claim(assigned, col);
            if (compared.contains(col)) throw new IllegalArgumentException("Conflicting comparisons for " + col);
            context.requireValues(newer, v -> v instanceof Integer || v instanceof Long);
            guards.add(TARGET + "." + col + " < EXCLUDED." + col);
            set.add(col + " = EXCLUDED." + col);
        } else if (changed) {
            if (differences.length() == 0) throw new IllegalStateException("ifChanged needs a business assignment");
            guards.add(differences.toString());
        }
        context.updateBindings().forEach((name, binding) -> {
            claim(assigned, name);
            set.add(name + " = " + binding);
        });
        return "UPDATE SET " + set + guards;
    }

    private static void claim(Set<String> assigned, String name) {
        if (!assigned.add(name)) throw new IllegalArgumentException("Duplicate assignment or conflict key: " + name);
    }

    int insertKey(T row) {
        requireGeneratedKey();
        Objects.requireNonNull(row, "Missing row");
        values(row);
        List<T> inserted = new ArrayList<>();
        run(true, sql -> {
            List<T> chunk = mapper.lessReturning(sql);
            inserted.addAll(chunk);
            return chunk.size();
        });
        if (inserted.size() != 1)
            throw new IllegalStateException("Expected one inserted row, got " + inserted.size());
        writeGeneratedKey(row, readGeneratedKey(inserted.get(0)));
        return 1;
    }

    public List<T> returning() {
        List<T> result = new ArrayList<>();
        run(true, sql -> {
            var chunk = mapper.lessReturning(sql);
            result.addAll(chunk);
            return chunk.size();
        });
        return result;
    }
}
