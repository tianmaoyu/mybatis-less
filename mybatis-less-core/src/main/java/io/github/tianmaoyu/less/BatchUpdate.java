package io.github.tianmaoyu.less;

import java.util.List;

/** Entity shorthand. Selected columns are replaced, including nulls. */
public final class BatchUpdate<T> extends BatchUpdateFrom<T, T> {
    BatchUpdate(LessMapper<T, ?> mapper, List<T> rows) {
        super(mapper, rows, row -> Model.of(mapper).key(row, false));
    }

    @SafeVarargs
    public final BatchUpdate<T> columns(Getter<T, ?>... getters) {
        for (var getter : getters) {
            var col = model.column(getter);
            replace(col, col::read);
        }
        return this;
    }

    public <V extends Number> BatchUpdate<T> version(Getter<T, V> field) {
        version(field, field);
        return this;
    }
}
