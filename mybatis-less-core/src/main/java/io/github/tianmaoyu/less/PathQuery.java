package io.github.tianmaoyu.less;

import java.util.*;

/** A scalar projection, decoded by the column dialect without reading the whole entity. */
public final class PathQuery<T, V> extends Where<T, PathQuery<T, V>> {
    private final LessMapper<T, ?> mapper;
    private final ColumnDialect.Path<T, V> path;
    private final Map<Model.Col, String> order = new LinkedHashMap<>();
    private Integer limit;

    PathQuery(LessMapper<T, ?> mapper, ColumnDialect.Path<T, V> path) {
        super(mapper);
        this.mapper = mapper;
        this.path = Objects.requireNonNull(path);
    }

    public Order orderBy(Getter<T, ?> field) { return new Order(model.column(field)); }
    public final class Order {
        private final Model.Col field;
        private Order(Model.Col field) { this.field = field; }
        public PathQuery<T, V> asc() { order.put(field, " ASC"); return PathQuery.this; }
        public PathQuery<T, V> desc() { order.put(field, " DESC"); return PathQuery.this; }
    }
    public PathQuery<T, V> limit(int n) {
        if (n < 1) throw new IllegalArgumentException("Positive limit required");
        limit = n;
        return this;
    }
    private Sql build(Integer n) {
        var b = new Sql.Bind();
        String projection = dialect.project(b.column(model.column(path.root())), path);
        String sql = "SELECT " + projection + " FROM " + dialect.table(model.table) + filter(b, false);
        var sort = new StringJoiner(", ", " ORDER BY ", "").setEmptyValue("");
        order.forEach((col, direction) -> sort.add(dialect.column(col.name()) + direction));
        if (n != null && !order.containsKey(model.id)) sort.add(dialect.column(model.id.name()) + " ASC");
        return b.finish(sql + sort + (n == null ? "" : " LIMIT " + b.add(n)));
    }
    public SqlPreview preview() { return SqlPreview.of(build(limit)); }
    public List<V> values() {
        return mapper.lessText(build(limit)).stream().map(v -> v == null ? null : dialect.decode(path, v)).toList();
    }
    public Optional<V> value() {
        if (limit != null && limit == 1) throw new IllegalStateException("value() checks uniqueness");
        var rows = mapper.lessText(build(2));
        if (rows.size() > 1) throw new IllegalStateException("Expected at most one value");
        return rows.isEmpty() || rows.get(0) == null ? Optional.empty() : Optional.ofNullable(dialect.decode(path, rows.get(0)));
    }
}
