package io.github.tianmaoyu.less;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;

public abstract class Where<T, S extends Where<T, S>> {
    final Model model;
    private Step<?> pending;
    private boolean optional;
    private boolean keyEquality, hasOr;
    final SqlDialect statements;
    private final List<Function<Sql.Bind, String>> parts = new ArrayList<>();
    final ColumnDialect dialect;
    Where(LessMapper<T, ?> mapper) { this(Model.of(mapper), mapper.columnDialect(), mapper.sqlDialect()); }
    private Where(Model model, ColumnDialect dialect, SqlDialect statements) {
        this.model = model;
        this.dialect = dialect;
        this.statements = statements;
    }

    final boolean singleKey() { return keyEquality && !hasOr; }

    @SuppressWarnings("unchecked")
    final S self() { return (S) this; }

    final void checkComplete() {
        if (pending != null) throw new IllegalStateException("Missing comparison for " + pending.col.name());
    }

    private S append(String connector, Function<Sql.Bind, String> term) {
        checkComplete();
        if (!parts.isEmpty() && connector.equals("OR")) hasOr = true;
        String prefix = parts.isEmpty() ? "" : " " + connector + " ";
        parts.add(b -> prefix + term.apply(b));
        return self();
    }

    public <V> Step<V> where(Getter<T, V> getter) { return new Step<>("AND", model.column(getter)); }

    public final <V> Step<V> where(ColumnDialect.Path<T, V> path) { return and(path); }
    public final <V> Step<V> and(ColumnDialect.Path<T, V> path) { return new Step<>("AND", model.column(path.root()), path); }
    public final <V> Step<V> or(ColumnDialect.Path<T, V> path) { return new Step<>("OR", model.column(path.root()), path); }
    public final S where(ColumnDialect.Predicate<T> test) { return and(test); }
    public final S and(ColumnDialect.Predicate<T> test) { return condition("AND", test); }
    public final S or(ColumnDialect.Predicate<T> test) { return condition("OR", test); }
    private S condition(String connector, ColumnDialect.Predicate<T> test) {
        var col = model.column(test.path().root());
        return append(connector, b -> dialect.test(b.column(col), test));
    }

    // Let javac choose the fixed-arity group overload for implicit lambdas.
    // An unbound entity getter cannot accept a Group, so method references use these overloads.
    public <V> Step<V> and(Getter<T, V> getter, Void... none) {
        if (none.length != 0) throw new IllegalArgumentException("Expected a single getter");
        return where(getter);
    }
    public final <V> Step<V> or(Getter<T, V> getter, Void... none) {
        if (none.length != 0) throw new IllegalArgumentException("Expected a single getter");
        return new Step<>("OR", model.column(getter));
    }
    public final S andGroup(Consumer<Group<T>> group) { return group("AND", group); }
    public final S orGroup(Consumer<Group<T>> group) { return group("OR", group); }

    public final S and(Consumer<Group<T>> callback) { return andGroup(callback); }
    public final S or(Consumer<Group<T>> callback) { return orGroup(callback); }

    final S optionalGroup(Consumer<Group<T>> callback) { return group("AND", callback, true); }

    private S group(String connector, Consumer<Group<T>> callback) {
        return group(connector, callback, optional);
    }

    private S group(String connector, Consumer<Group<T>> callback, boolean skipMissing) {
        Group<T> child = new Group<>(model, dialect, statements);
        Where<T, Group<T>> nested = child;
        nested.optional = skipMissing;
        callback.accept(child);
        nested.checkComplete();
        var snapshot = List.copyOf(nested.parts);
        return snapshot.isEmpty() ? self() : append(connector, b -> "(" + render(snapshot, b) + ")");
    }

    public static final class Group<T> extends Where<T, Group<T>> {
        private Group(Model model, ColumnDialect dialect, SqlDialect statements) { super(model, dialect, statements); }
    }

    private static String render(List<Function<Sql.Bind, String>> terms, Sql.Bind b) {
        StringBuilder out = new StringBuilder();
        for (var term : terms) out.append(term.apply(b));
        return out.toString();
    }

    /** Group user predicates so OR never escapes the mandatory key and row guards. */
    final String additionalFilter(Sql.Bind b) {
        checkComplete();
        return parts.isEmpty() ? "" : " AND (" + render(parts, b) + ")";
    }

    final String filter(Sql.Bind b, boolean required) {
        checkComplete();
        if (parts.isEmpty() && required) throw new IllegalStateException("Refusing write without WHERE");
        // UPDATE may append mandatory JSON path guards or an ifChanged check after this clause.
        if (required && hasOr) return " WHERE (" + render(parts, b) + ")";
        return parts.isEmpty() ? "" : " WHERE " + render(parts, b);
    }

    public class Step<V> {
        private final String connector;
        private final Model.Col col;
        private final ColumnDialect.Path<T, V> path;
        Step(String connector, Model.Col col) { this(connector, col, null); }
        private Step(String connector, Model.Col col, ColumnDialect.Path<T, V> path) {
            checkComplete();
            pending = this;
            this.connector = connector;
            this.col = col;
            this.path = path;
        }

        final S complete() {
            if (pending != this) throw new IllegalStateException("Comparison already completed");
            pending = null;
            return self();
        }

        private S addTerm(Function<Sql.Bind, String> term) {
            complete();
            return append(connector, term);
        }

        private String left(Sql.Bind b) { return path == null ? dialect.column(col.name()) : dialect.read(b.column(col), path); }
        private void check(Object value) {
            Objects.requireNonNull(value, "Use isNull() or isNotNull()");
            if (path == null) col.check(value);
        }
        private String argument(Sql.Bind b, V value) {
            return path == null ? dialect.parameter(b.column(col), value) : dialect.argument(b.column(col), path, value);
        }
        private String membership(Sql.Bind b, List<V> values) {
            if (path == null) return b.in(dialect, col, values, statements);
            if (values.isEmpty()) return "1 = 0";
            StringJoiner list = new StringJoiner(", ", left(b) + " IN (", ")");
            for (V v : values) { check(v); list.add(argument(b, v)); }
            return list.toString();
        }

        private boolean missing(V value) {
            return optional && (value == null || value instanceof String text && text.isBlank());
        }
        private S compare(String op, V value) {
            if (missing(value)) return complete();
            check(value);
            S result = addTerm(b -> left(b) + op + argument(b, value));
            if (path == null && col == model.id && op.equals(" = ")) keyEquality = true;
            return result;
        }
        private S compareColumn(String op, Getter<T, V> other, Void[] none) {
            if (path != null || none.length != 0) throw new IllegalArgumentException("Expected a mapped column");
            var right = model.column(other);
            col.requireSameType(right);
            return addTerm(b -> left(b) + op + dialect.column(right.name()));
        }
        // Fixed-arity value and batch row overloads keep priority, including optional eq(null).
        public S eq(Getter<T, V> other, Void... none) { return compareColumn(" = ", other, none); }
        public S ne(Getter<T, V> other, Void... none) { return compareColumn(" <> ", other, none); }
        public S lt(Getter<T, V> other, Void... none) { return compareColumn(" < ", other, none); }
        public S le(Getter<T, V> other, Void... none) { return compareColumn(" <= ", other, none); }
        public S gt(Getter<T, V> other, Void... none) { return compareColumn(" > ", other, none); }
        public S ge(Getter<T, V> other, Void... none) { return compareColumn(" >= ", other, none); }
        public S eq(V value) { return compare(" = ", value); }
        public S ne(V value) { return compare(" <> ", value); }
        public S gt(V value) { return compare(" > ", value); }
        public S ge(V value) { return compare(" >= ", value); }
        public S lt(V value) { return compare(" < ", value); }
        public S le(V value) { return compare(" <= ", value); }
        public S eqIfPresent(V value) { return value == null ? complete() : eq(value); }
        public S isNull() { return addTerm(b -> left(b) + " IS NULL"); }
        public S isNotNull() { return addTerm(b -> left(b) + " IS NOT NULL"); }
        public S like(V pattern) {
            if (missing(pattern)) return complete();
            if (!(pattern instanceof String)) throw new IllegalArgumentException("Expected string pattern");
            return compare(" LIKE ", pattern);
        }
        public S ilike(V pattern) {
            if (missing(pattern)) return complete();
            if (!(pattern instanceof String)) throw new IllegalArgumentException("Expected string pattern");
            return compare(statements.ilike(), pattern);
        }
        public S between(V from, V to) {
            if (missing(from) || missing(to)) return complete();
            check(from);
            check(to);
            return addTerm(b -> left(b) + " BETWEEN " + argument(b, from) + " AND " + argument(b, to));
        }
        private List<V> copyValues(Collection<? extends V> values) {
            Objects.requireNonNull(values, "Missing IN values");
            List<V> copy = new ArrayList<>(values.size());
            for (V v : values) copy.add(Objects.requireNonNull(v, "Null IN value"));
            return List.copyOf(copy);
        }
        public S in(Collection<? extends V> values) {
            if (optional && values == null) return complete();
            List<V> copy = copyValues(values);
            return addTerm(b -> membership(b, copy));
        }
        public S notIn(Collection<? extends V> values) {
            if (optional && values == null) return complete();
            List<V> copy = copyValues(values);
            if (copy.isEmpty()) throw new IllegalArgumentException("Empty NOT IN could match every row");
            return addTerm(b -> "NOT (" + membership(b, copy) + ")");
        }
    }
}
