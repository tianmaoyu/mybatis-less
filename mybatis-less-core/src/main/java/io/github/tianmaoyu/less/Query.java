package io.github.tianmaoyu.less;

public final class Query<T> extends Select<T, Query<T>> {
    Query(LessMapper<T, ?> mapper) { super(mapper); }

    @SafeVarargs
    public final Query<T> select(Getter<T, ?>... fields) {
        if (fields.length == 0) throw new IllegalArgumentException("Select at least one column");
        projection.clear();
        for (var field : fields) projection.add(model.column(field));
        return this;
    }

    Query<T> project(Getter<T, ?> first, Getter<T, ?> second, Getter<T, ?>[] more) {
        select(first, second);
        for (var field : more) projection.add(model.column(field));
        return this;
    }
}
