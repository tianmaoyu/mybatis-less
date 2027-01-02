package io.github.tianmaoyu.less;

import java.util.*;

/** Single-statement UPDATE and DELETE results. */
public abstract sealed class Write<T, S extends Write<T, S>> extends Where<T, S> permits Update, Delete {
    private final LessMapper<T, ?> target;

    Write(LessMapper<T, ?> mapper) { super(mapper); target = mapper; }
    abstract Sql build();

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
