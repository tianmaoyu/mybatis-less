package io.github.tianmaoyu.less;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;

public abstract class Where<T, S extends Where<T, S>> {
    final Model model;
    private Object key;
    private final List<Function<Sql.Bind, String>> parts = new ArrayList<>();
    Where(Model model) { this.model = model; }

    @SuppressWarnings("unchecked")
    private S self() { return (S) this; }

    final S key(Object id) {
        if (key != null) throw new IllegalStateException("Duplicate byId");
        model.id.check(Objects.requireNonNull(id, "Missing id"));
        key = id;
        return self();
    }

    private S append(String connector, Function<Sql.Bind, String> term) {
        String prefix = parts.isEmpty() ? "" : " " + connector + " ";
        parts.add(b -> prefix + term.apply(b));
        return self();
    }

    public final <V> Step<V> where(Getter<T, V> getter) { return and(getter); }
    public final <V> Step<V> and(Getter<T, V> getter) { return new Step<>("AND", model.column(getter)); }
    public final <V> Step<V> or(Getter<T, V> getter) { return new Step<>("OR", model.column(getter)); }
    public final S andGroup(Consumer<Group<T>> group) { return group("AND", group); }
    public final S orGroup(Consumer<Group<T>> group) { return group("OR", group); }

    private S group(String connector, Consumer<Group<T>> callback) {
        Group<T> child = new Group<>(model);
        callback.accept(child);
        Where<T, Group<T>> nested = child;
        var snapshot = List.copyOf(nested.parts);
        return snapshot.isEmpty() ? self() : append(connector, b -> "(" + render(snapshot, b) + ")");
    }

    public static final class Group<T> extends Where<T, Group<T>> {
        private Group(Model model) { super(model); }
    }

    private static String render(List<Function<Sql.Bind, String>> terms, Sql.Bind b) {
        StringBuilder out = new StringBuilder();
        for (var term : terms) out.append(term.apply(b));
        return out.toString();
    }

    /** Group user predicates so OR never escapes the mandatory key and row guards. */
    final String additionalFilter(Sql.Bind b) {
        return parts.isEmpty() ? "" : " AND (" + render(parts, b) + ")";
    }

    final String filter(Sql.Bind b, boolean required) {
        if (key != null) {
            String prefix = " WHERE " + model.id.name() + " = " + b.add(key);
            return prefix + additionalFilter(b);
        }
        if (parts.isEmpty() && required) throw new IllegalStateException("Refusing write without WHERE");
        return parts.isEmpty() ? "" : " WHERE " + render(parts, b);
    }

    public final class Step<V> {
        private final String connector;
        private final Model.Col col;
        private Step(String connector, Model.Col col) { this.connector = connector; this.col = col; }

        private S compare(String op, V value) {
            col.check(Objects.requireNonNull(value, "Use isNull() or isNotNull()"));
            return append(connector, b -> col.name() + op + b.add(value));
        }
        public S eq(V value) { return compare(" = ", value); }
        public S ne(V value) { return compare(" <> ", value); }
        public S gt(V value) { return compare(" > ", value); }
        public S ge(V value) { return compare(" >= ", value); }
        public S lt(V value) { return compare(" < ", value); }
        public S le(V value) { return compare(" <= ", value); }
        public S eqIfPresent(V value) { return value == null ? self() : eq(value); }
        public S isNull() { return append(connector, b -> col.name() + " IS NULL"); }
        public S isNotNull() { return append(connector, b -> col.name() + " IS NOT NULL"); }
        public S like(V pattern) {
            if (!(pattern instanceof String)) throw new IllegalArgumentException("Expected string pattern");
            return compare(" LIKE ", pattern);
        }
        public S between(V from, V to) {
            col.check(Objects.requireNonNull(from));
            col.check(Objects.requireNonNull(to));
            return append(connector, b -> col.name() + " BETWEEN " + b.add(from) + " AND " + b.add(to));
        }
        public S in(Collection<? extends V> values) {
            List<V> copy = List.copyOf(values);
            return append(connector, b -> b.in(col, copy));
        }
    }
}
