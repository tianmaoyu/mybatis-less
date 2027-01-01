package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.*;
import java.util.*;

public final class PgInsert<T> extends Insert<T> {
    private static final String TARGET = "_less_target";
    private enum Action { NOTHING, UPDATE }
    private record Filter<T>(Getter<T, ?> field, String op, Object value) {}

    private final PgMapper<T, ?> mapper;
    private final List<Getter<T, ?>> target = new ArrayList<>();
    private final List<Getter<T, ?>> updates = new ArrayList<>();
    private final List<Getter<T, ? extends Number>> increments = new ArrayList<>();
    private final List<Filter<T>> filters = new ArrayList<>();
    private Action action;
    private Getter<T, ? extends Number> version;
    private boolean newer, changed;
    private Condition<?> pending;

    PgInsert(PgMapper<T, ?> mapper, Getter<T, ?>[] fields) {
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
        increments.add(Objects.requireNonNull(field));
        return this;
    }

    /** Match the supplied optimistic version and increment the stored version. */
    public PgInsert<T> version(Getter<T, ? extends Number> field) { return version(field, false); }

    /** Accept a strictly newer incoming version and store it alongside the business fields. */
    public PgInsert<T> ifNewer(Getter<T, ? extends Number> field) { return version(field, true); }

    private PgInsert<T> version(Getter<T, ? extends Number> field, boolean incoming) {
        requireUpdate();
        if (version != null) throw new IllegalArgumentException("Only one version check is supported");
        version = Objects.requireNonNull(field);
        newer = incoming;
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
        StringJoiner differences = new StringJoiner(" OR ", "(", ")");
        for (var field : updates) {
            String col = context.column(field, true);
            claim(assigned, col);
            set.add(col + " = EXCLUDED." + col);
            if (changed) differences.add(PgDialect.INSTANCE.changed(TARGET + "." + col, "EXCLUDED." + col));
        }
        for (var field : increments) {
            String col = context.column(field, true);
            claim(assigned, col);
            context.requireValues(field, Number.class::isInstance);
            String current = TARGET + "." + col;
            String sum = current + " + EXCLUDED." + col;
            guards.add(current + " IS NOT NULL");
            set.add(col + " = " + sum);
            if (changed) differences.add(PgDialect.INSTANCE.changed(current, sum));
        }
        for (var filter : filters) {
            String rhs = filter.value == null ? "" : context.parameter(filter.field, filter.value);
            guards.add(TARGET + "." + context.name(filter.field) + filter.op + rhs);
        }
        if (version != null) {
            String col = context.column(version, true);
            claim(assigned, col);
            context.requireValues(version, v -> v instanceof Integer || v instanceof Long);
            String current = TARGET + "." + col;
            guards.add(current + (newer ? " < " : " = ") + "EXCLUDED." + col);
            set.add(col + " = " + (newer ? "EXCLUDED." + col : current + " + 1"));
        }
        // A newer source revision is itself a change. Persist it to exclude late, older events.
        if (changed && !newer) guards.add(differences.toString());
        context.updateBindings().forEach((name, binding) -> {
            claim(assigned, name);
            set.add(name + " = " + binding);
        });
        return "UPDATE SET " + set + guards;
    }

    private static void claim(Set<String> assigned, String name) {
        if (!assigned.add(name)) throw new IllegalArgumentException("Duplicate assignment or conflict key: " + name);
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
