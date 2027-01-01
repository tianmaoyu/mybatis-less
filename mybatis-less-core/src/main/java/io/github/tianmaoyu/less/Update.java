package io.github.tianmaoyu.less;

import java.util.*;

public final class Update<T, ID> extends Where<T, Update<T, ID>> {
    private record Assignment(String op, Object value) {}
    private final LessMapper<T, ID> mapper;
    private final Map<Model.Col, Assignment> changes = new LinkedHashMap<>();

    Update(LessMapper<T, ID> mapper) { super(Model.of(mapper)); this.mapper = mapper; }

    private Update<T, ID> assign(Getter<T, ?> getter, String op, Object value) {
        Model.Col col = model.column(getter);
        if (!(value instanceof Model.Col)) col.check(value);
        if (col == model.id || changes.putIfAbsent(col, new Assignment(op, value)) != null)
            throw new IllegalArgumentException("Cannot assign key or duplicate column: " + col.name());
        return this;
    }
    public <V> Update<T, ID> set(Getter<T, V> getter, V value) {
        return assign(getter, "", Objects.requireNonNull(value, "Use setNull"));
    }
    public Update<T, ID> setNull(Getter<T, ?> getter) { return assign(getter, "", null); }
    public <V extends Number> Update<T, ID> increment(Getter<T, V> getter, V delta) {
        return assign(getter, " + ", Objects.requireNonNull(delta));
    }
    public <V extends Number> Update<T, ID> decrement(Getter<T, V> getter, V delta) {
        return assign(getter, " - ", Objects.requireNonNull(delta));
    }

    public <V> AssignmentStep<V> set(Getter<T, V> field) { return new AssignmentStep<>(field); }
    public final class AssignmentStep<V> {
        private final Getter<T, V> field;
        private AssignmentStep(Getter<T, V> field) { this.field = field; }
        public Update<T, ID> plus(V delta) { return arithmetic(" + ", delta); }
        public Update<T, ID> minus(V delta) { return arithmetic(" - ", delta); }
        private Update<T, ID> arithmetic(String op, V delta) {
            if (!(delta instanceof Number)) throw new IllegalArgumentException("Expected a numeric delta");
            return assign(field, op, delta);
        }
        public Update<T, ID> to(Getter<T, V> source) {
            return assign(field, "", model.column(source));
        }
    }

    public Update<T, ID> byId(ID id) { return key(id); }

    public int execute() { return mapper.lessUpdate(build()); }
    public SqlPreview preview() { return SqlPreview.of(build()); }

    private Sql build() {
        if (changes.isEmpty()) throw new IllegalStateException("Missing SET");
        var fill = mapper.fillRules().snapshot(model);
        Sql.Bind b = new Sql.Bind();
        StringJoiner set = new StringJoiner(", ");
        changes.forEach((col, a) -> {
            fill.checkEditable(col);
            String expr = a.op.isEmpty() ? "" : col.name() + a.op;
            String rhs = a.value instanceof Model.Col source ? source.name()
                    : a.value == null ? "NULL" : b.add(a.value);
            set.add(col.name() + " = " + expr + rhs);
        });
        String where = filter(b, true);
        fill.updateValues().forEach((c, v) -> set.add(c.name() + " = " + b.add(v)));
        return b.finish("UPDATE " + model.table + " SET " + set + where);
    }
}
