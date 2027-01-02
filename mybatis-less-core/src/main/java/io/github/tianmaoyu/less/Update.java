package io.github.tianmaoyu.less;

import java.util.*;
import java.util.function.Consumer;

public final class Update<T, ID> extends Write<T, Update<T, ID>> {
    private record Assignment(String op, Object value) {}
    private final LessMapper<T, ID> mapper;
    private boolean ifChanged;
    private final Set<Model.Col> sufficient = new HashSet<>();
    private final Map<Model.Col, List<Assignment>> formulas = new HashMap<>();
    private Model.Col expression;
    private AssignmentStep<?> pendingSet;
    private final Map<Model.Col, Assignment> changes = new LinkedHashMap<>();

    private final Map<Model.Col, List<ColumnDialect.Change>> edits = new LinkedHashMap<>();

    Update(LessMapper<T, ID> mapper) { super(mapper); this.mapper = mapper; }

    private Update<T, ID> assign(Getter<T, ?> getter, String op, Object value) {
        requireSet();
        expression = null;
        Model.Col col = model.column(getter);
        if (!(value instanceof Model.Col)) col.check(value);
        if (col == model.id || edits.containsKey(col) || changes.putIfAbsent(col, new Assignment(op, value)) != null)
            throw new IllegalArgumentException("Cannot assign key or duplicate column: " + col.name());
        return this;
    }
    public <V> Update<T, ID> set(Getter<T, V> getter, V value) {
        return assign(getter, "", Objects.requireNonNull(value, "Use setNull"));
    }
    public <V> Update<T, ID> set(ColumnDialect.Path<T, V> path, V value) {
        return edit(path, Objects.requireNonNull(value, "Specify JSON null or deletion explicitly"));
    }
    public <V> Update<T, ID> set(ColumnDialect.Path<T, V> path, ColumnDialect.Edit<V> edit) {
        return edit(path, Objects.requireNonNull(edit));
    }
    @SafeVarargs
    public final Update<T, ID> patch(JsonDocument.Operation<T>... operations) {
        if (operations.length == 0) throw new IllegalArgumentException("Empty patch");
        for (var op : operations) edit(op.path(), op.value());
        return this;
    }

    public <E> ArrayEdit<E> array(Getter<T, E[]> field) {
        return new ArrayEdit<>(dialect.array(field));
    }
    public final class ArrayEdit<E> {
        private final ArrayField<T, E> field;
        private ArrayEdit(ArrayField<T, E> field) { this.field = field; }
        public Update<T, ID> append(E item) { return edit(field.path(), field.append(item)); }
        public Update<T, ID> prepend(E item) { return edit(field.path(), field.prepend(item)); }
        public Update<T, ID> appendAll(Collection<? extends E> items) { return edit(field.path(), field.appendAll(items)); }
        public Update<T, ID> appendIfAbsent(E item) { return edit(field.path(), field.appendIfAbsent(item)); }
        public Update<T, ID> remove(E item) { return edit(field.path(), field.remove(item)); }
        public Update<T, ID> removeAt(int index) { return edit(field.path(), field.removeAt(index)); }
    }

    public <D> Update<T, ID> jsonb(Getter<T, D> field, Consumer<JsonDocument.Editor<T, D>> callback) {
        var editor = new JsonDocument.Editor<>(dialect.document(field));
        for (var op : editor.collect(callback)) edit(op.path(), op.value());
        return this;
    }

    private Update<T, ID> edit(ColumnDialect.Path<T, ?> path, Object value) {
        requireSet();
        expression = null;
        var col = model.column(path.root());
        if (col == model.id || changes.containsKey(col))
            throw new IllegalArgumentException("Cannot edit key or replace and edit the same column");
        edits.computeIfAbsent(col, ignored -> new ArrayList<>()).add(new ColumnDialect.Change(path, value));
        return this;
    }
    public Update<T, ID> setNull(Getter<T, ?> getter) { return assign(getter, "", null); }
    public <V extends Number> Update<T, ID> increment(Getter<T, V> getter, V delta) {
        return assign(getter, " + ", Objects.requireNonNull(delta));
    }
    public <V extends Number> Update<T, ID> decrement(Getter<T, V> getter, V delta) {
        return assign(getter, " - ", Objects.requireNonNull(delta));
    }

    public <N extends Number> Update<T, ID> decrementIfEnough(Getter<T, N> field, N amount) {
        if (!Batches.positive(amount)) throw new IllegalArgumentException("Expected a positive integer or decimal");
        decrement(field, amount);
        sufficient.add(model.column(field));
        return this;
    }

    private void requireSet() {
        if (pendingSet != null) throw new IllegalStateException("Incomplete SET");
    }
    public <V> AssignmentStep<V> set(Getter<T, V> field) {
        requireSet();
        var step = new AssignmentStep<>(field);
        pendingSet = step;
        return step;
    }
    public final class AssignmentStep<V> {
        private final Getter<T, V> field;
        private AssignmentStep(Getter<T, V> field) { this.field = field; }
        public Update<T, ID> plus(V delta) { return arithmetic(" + ", delta); }
        public Update<T, ID> minus(V delta) { return arithmetic(" - ", delta); }
        private void finish() {
            if (pendingSet != this) throw new IllegalStateException("SET already completed");
            pendingSet = null;
        }
        private Update<T, ID> arithmetic(String op, V delta) {
            finish();
            if (!(delta instanceof Number)) throw new IllegalArgumentException("Expected a numeric delta");
            return assign(field, op, delta);
        }
        public Update<T, ID> to(Getter<T, V> source) {
            var dest = model.column(field);
            dest.requireSameType(model.column(source));
            finish();
            assign(field, "", model.column(source));
            expression = dest;
            return Update.this;
        }
    }

    private Update<T, ID> operation(String op, Object value) {
        if (expression == null || pendingSet != null) throw new IllegalStateException("Start with set(field).to(source)");
        if (!op.equals("COALESCE") && !Number.class.isAssignableFrom(expression.type()))
            throw new IllegalArgumentException("Numeric expression required");
        if (value instanceof Model.Col source) expression.requireSameType(source);
        else expression.check(Objects.requireNonNull(value));
        if (op.equals("/") && value instanceof Number n && n.doubleValue() == 0)
            throw new IllegalArgumentException("Division by zero");
        formulas.computeIfAbsent(expression, c -> new ArrayList<>()).add(new Assignment(op, value));
        return this;
    }
    public Update<T, ID> plus(Getter<T, ?> field) { return operation("+", model.column(field)); }
    public Update<T, ID> plus(Number value) { return operation("+", value); }
    public Update<T, ID> minus(Getter<T, ?> field) { return operation("-", model.column(field)); }
    public Update<T, ID> minus(Number value) { return operation("-", value); }
    public Update<T, ID> multiply(Getter<T, ?> field) { return operation("*", model.column(field)); }
    public Update<T, ID> multiply(Number value) { return operation("*", value); }
    public Update<T, ID> divide(Getter<T, ?> field) { return operation("/", model.column(field)); }
    public Update<T, ID> divide(Number value) { return operation("/", value); }
    public Update<T, ID> coalesce(Getter<T, ?> field) { return operation("COALESCE", model.column(field)); }
    public Update<T, ID> coalesce(Object value) { return operation("COALESCE", value); }
    public Update<T, ID> greatest(Getter<T, ?> field) { return operation("GREATEST", model.column(field)); }
    public Update<T, ID> greatest(Number value) { return operation("GREATEST", value); }
    public Update<T, ID> least(Getter<T, ?> field) { return operation("LEAST", model.column(field)); }
    public Update<T, ID> least(Number value) { return operation("LEAST", value); }

    private String argument(Sql.Bind b, Model.Col column, Object value) {
        if (value instanceof Model.Col source) return dialect.column(source.name());
        return value == null ? "NULL" : dialect.parameter(b.column(column), value);
    }

    /** Compare business expressions only, before audit fields are added. */
    public Update<T, ID> ifChanged() { ifChanged = true; return this; }

    public int execute() { return mapper.lessUpdate(build()); }

    /** A zero count can also mean a missing row or an unmet business predicate. */
    public int executeOrThrow() {
        if (!singleKey()) throw new IllegalStateException("Expected primary-key equality without top-level OR");
        int count = execute();
        if (count != 1) throw new IllegalStateException("Expected one updated row, got " + count);
        return count;
    }

    @Override Sql build() {
        requireSet();
        if (changes.isEmpty() && edits.isEmpty()) throw new IllegalStateException("Missing SET");
        var fill = mapper.fillRules().snapshot(model);
        Sql.Bind b = new Sql.Bind();
        StringJoiner set = new StringJoiner(", ");
        StringJoiner differences = new StringJoiner(" OR ", " AND (", ")");
        StringBuilder guards = new StringBuilder();
        changes.forEach((col, a) -> {
            fill.checkEditable(col);
            String name = dialect.column(col.name());
            String expr = a.op.isEmpty() ? "" : name + a.op;
            String rhs = argument(b, col, a.value);
            expr += rhs;
            if (sufficient.contains(col)) guards.append(" AND ").append(name).append(" >= ").append(rhs);
            for (var part : formulas.getOrDefault(col, List.of())) {
                String next = argument(b, col, part.value);
                expr = part.op.length() == 1 ? "(" + expr + " " + part.op + " " + next + ")"
                        : part.op + "(" + expr + ", " + next + ")";
            }
            set.add(name + " = " + expr);
            if (ifChanged) differences.add(statements.changed(name, expr));
        });
        edits.forEach((col, values) -> {
            fill.checkEditable(col);
            var patch = dialect.patch(b.column(col), List.copyOf(values));
            String name = dialect.column(col.name());
            set.add(name + " = " + patch.expression());
            if (ifChanged) differences.add(statements.changed(name, patch.expression()));
            for (String guard : patch.guards()) guards.append(" AND (").append(guard).append(")");
        });

        if (ifChanged) guards.append(differences);
        String where = writeFilter(b, guards.toString());
        fill.updateValues().forEach((c, v) -> set.add(dialect.column(c.name()) + " = " + b.add(v)));
        return b.finish("UPDATE " + dialect.table(model.table) + " SET " + set + where);
    }
}
