package io.github.tianmaoyu.less;

import java.util.*;

public final class Query<T> extends Where<T, Query<T>> {
    private final LessMapper<T, ?> mapper;
    private final Map<Model.Col, String> order = new LinkedHashMap<>();
    private String projection;

    Query(LessMapper<T, ?> mapper) {
        super(Model.of(mapper));
        this.mapper = mapper;
        projection = model.projection;
    }

    public Query<T> orderByAsc(Getter<T, ?> key) { order.put(model.column(key), " ASC"); return this; }
    public Query<T> orderByDesc(Getter<T, ?> key) { order.put(model.column(key), " DESC"); return this; }

    @SafeVarargs
    public final Query<T> select(Getter<T, ?>... fields) {
        if (fields.length == 0) throw new IllegalArgumentException("Select at least one column");
        Set<String> names = new LinkedHashSet<>();
        for (var getter : fields) names.add(model.column(getter).select());
        projection = String.join(", ", names);
        return this;
    }

    private Sql select(Integer limit, long offset) {
        Sql.Bind b = new Sql.Bind();
        String sql = "SELECT " + projection + " FROM " + model.table + filter(b, false);
        var sorting = new LinkedHashMap<>(order);
        if (limit != null) sorting.putIfAbsent(model.id, " ASC");
        if (!sorting.isEmpty()) {
            StringJoiner keys = new StringJoiner(", ");
            sorting.forEach((col, direction) -> keys.add(col.name() + direction));
            sql += " ORDER BY " + keys;
        }
        if (limit != null) sql += " LIMIT " + b.add(limit) + " OFFSET " + b.add(offset);
        return b.finish(sql);
    }

    public List<T> list() { return mapper.lessRows(select(null, 0)); }
    public Optional<T> one() {
        List<T> rows = mapper.lessRows(select(2, 0));
        if (rows.size() > 1) throw new IllegalStateException("Expected at most one row");
        return rows.stream().findFirst();
    }
    public long count() {
        Sql.Bind b = new Sql.Bind();
        return mapper.lessCount(b.finish("SELECT COUNT(*) FROM " + model.table + filter(b, false)));
    }
    public boolean exists() {
        Sql.Bind b = new Sql.Bind();
        return mapper.lessCount(b.finish("SELECT CASE WHEN EXISTS (SELECT 1 FROM " + model.table
                + filter(b, false) + ") THEN 1 ELSE 0 END")) != 0;
    }
    private static long offset(int number, int size) {
        if (number < 1 || size < 1) throw new IllegalArgumentException("Page and size must be positive");
        return (number - 1L) * size;
    }
    public Page<T> page(int number, int size) {
        long offset = offset(number, size);
        long total = count();
        return new Page<>(number, size, total, offset >= total ? List.of() : mapper.lessRows(select(size, offset)));
    }
    public Slice<T> slice(int number, int size) {
        long offset = offset(number, size);
        List<T> rows = mapper.lessRows(select(Math.addExact(size, 1), offset));
        return new Slice<>(number, size, rows.size() > size, rows.subList(0, Math.min(size, rows.size())));
    }
}
