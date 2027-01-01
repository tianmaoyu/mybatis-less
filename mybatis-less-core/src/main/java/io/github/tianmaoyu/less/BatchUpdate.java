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

    /** The database must enforce uniqueness on this non-null key tuple. */
    @SafeVarargs
    public final BatchUpdate<T> matchBy(Getter<T, ?>... fields) {
        if (fields.length == 0) throw new IllegalArgumentException("Missing match columns");
        changeKey();
        for (var field : fields) match(field);
        return this;
    }

    private <V> void match(Getter<T, V> field) { on(field, field); }

    public <V extends Number> BatchUpdate<T> version(Getter<T, V> field) {
        version(field, field);
        return this;
    }
}
