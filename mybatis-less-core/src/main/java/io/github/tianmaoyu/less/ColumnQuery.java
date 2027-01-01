package io.github.tianmaoyu.less;

import java.util.*;

/** Preserve the inferred column type through filters and ordering. */
public final class ColumnQuery<T, V> extends Select<T, ColumnQuery<T, V>> {
    private final Getter<T, V> field;
    ColumnQuery(LessMapper<T, ?> mapper, Getter<T, V> field) {
        super(mapper);
        this.field = field;
        projection.add(model.column(field));
    }
    public List<V> values() {
        return rawRows().stream().map(row -> row == null ? null : field.apply(row)).toList();
    }
    public Optional<V> value() { return one().map(field); }
}
