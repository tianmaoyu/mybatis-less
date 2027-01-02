package io.github.tianmaoyu.less;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.Consumer;
import java.util.stream.Collectors;

public abstract class Select<T, S extends Select<T, S>> extends Where<T, S> {
    private final LessMapper<T, ?> mapper;
    final Set<Model.Col> projection = new LinkedHashSet<>();
    private final Map<Model.Col, String> order = new LinkedHashMap<>();
    private boolean distinct, lock;
    private final Set<Model.Col> groupKeys = new LinkedHashSet<>();
    private String groupPrefix = "";
    private String waitPolicy = "";
    private Integer limit;
    private long offset;

    Select(LessMapper<T, ?> mapper) { super(mapper); this.mapper = mapper; }

    public final <E> ArrayFilter<E> array(Getter<T, E[]> field) {
        return new ArrayFilter<>(dialect.array(field));
    }
    public final class ArrayFilter<E> {
        private final ArrayField<T, E> field;
        private ArrayFilter(ArrayField<T, E> field) { this.field = field; }
        public S contains(E item) { return and(field.contains(item)); }
        public S containsAny(Collection<? extends E> items) { return and(field.containsAny(items)); }
        public S containsAll(Collection<? extends E> items) { return and(field.containsAll(items)); }
        public S isEmpty() { return and(field.isEmpty()); }
        public Step<Integer> size() { return and(field.size()); }
    }

    public final <D> S jsonb(Getter<T, D> field, Consumer<JsonDocument.Filter<T, D>> callback) {
        var path = dialect.document(field);
        return andGroup(group -> new JsonDocument.Filter<>(path, group).collect(callback));
    }

    public final S optional(Consumer<Group<T>> group) { return optionalGroup(group); }
    public final S distinct() {
        if (!groupKeys.isEmpty()) throw new IllegalStateException("Do not mix distinct and distinctOn");
        distinct = true;
        return self();
    }
    @SafeVarargs
    public final S distinctOn(Getter<T, ?>... fields) {
        if (distinct || !groupKeys.isEmpty() || fields.length == 0)
            throw new IllegalArgumentException("Specify distinctOn once with at least one field");
        Set<Model.Col> keys = new LinkedHashSet<>();
        for (var field : fields) {
            if (!keys.add(model.column(field))) throw new IllegalArgumentException("Duplicate distinctOn key");
        }
        groupPrefix = statements.distinctOn(keys.stream().map(c -> dialect.column(c.name())).toList());
        groupKeys.addAll(keys);
        return self();
    }
    public final S forUpdate() { lock = true; return self(); }
    public final S skipLocked() { return waitPolicy(true); }
    public final S nowait() { return waitPolicy(false); }
    private S waitPolicy(boolean skip) {
        if (!lock || !waitPolicy.isEmpty()) throw new IllegalStateException("Choose one policy after forUpdate()");
        waitPolicy = statements.waitPolicy(skip);
        return self();
    }
    public final S limit(int n) {
        if (n < 1) throw new IllegalArgumentException("Limit must be positive");
        limit = n;
        return self();
    }
    public final S offset(long n) {
        if (n < 0) throw new IllegalArgumentException("Negative offset");
        offset = n;
        return self();
    }
    public final S orderByAsc(Getter<T, ?> key) { return orderBy(key).asc(); }
    public final S orderByDesc(Getter<T, ?> key) { return orderBy(key).desc(); }
    public final Order orderBy(Getter<T, ?> key) { return new Order(model.column(key)); }
    public final class Order {
        private final Model.Col col;
        private Order(Model.Col col) { this.col = col; }
        public S asc() { order.put(col, " ASC"); return self(); }
        public S desc() { order.put(col, " DESC"); return self(); }
    }

    private String columns() {
        return projection.isEmpty() ? model.projection(dialect)
                : projection.stream().map(c -> c.select(dialect)).collect(Collectors.joining(", "));
    }

    private Sql build(Integer max, long skip, Object after) {
        if (lock && (distinct || !groupKeys.isEmpty())) throw new IllegalStateException("Cannot lock DISTINCT results");
        if (!waitPolicy.isEmpty() && skip != 0) throw new IllegalStateException("Use limit without offset for locking reads");
        Sql.Bind b = new Sql.Bind();
        String predicate = after == null ? filter(b, false)
                : " WHERE " + dialect.column(model.id.name()) + " > " + b.add(after) + additionalFilter(b);
        String prefix = distinct ? "DISTINCT " : groupPrefix;
        var sorting = new LinkedHashMap<Model.Col, String>();
        for (var key : groupKeys) sorting.put(key, order.getOrDefault(key, " ASC"));
        String sql = "SELECT " + prefix + columns() + " FROM " + dialect.table(model.table) + predicate;
        sorting.putAll(order);
        if (!groupKeys.isEmpty()) sorting.putIfAbsent(model.id, " ASC");
        if (distinct && !projection.isEmpty() && !projection.containsAll(order.keySet()))
            throw new IllegalArgumentException("DISTINCT requires selected order columns");
        if (max != null) {
            if (distinct && !projection.isEmpty()) projection.forEach(c -> sorting.putIfAbsent(c, " ASC"));
            else sorting.putIfAbsent(model.id, " ASC");
        }
        if (!sorting.isEmpty()) {
            StringJoiner keys = new StringJoiner(", ");
            sorting.forEach((col, direction) -> keys.add(dialect.column(col.name()) + direction));
            sql += " ORDER BY " + keys;
        }
        if (skip > 0 && max == null) throw new IllegalArgumentException("Use offset with limit");
        if (max != null) sql += " LIMIT " + b.add(max) + " OFFSET " + b.add(skip);
        return b.finish(sql + (lock ? " FOR UPDATE" + waitPolicy : ""));
    }

    public final SqlPreview preview() { return SqlPreview.of(build(limit, offset, null)); }
    private List<T> read(Sql sql) {
        return lock ? statements.lockRows(mapper, sql) : mapper.lessRows(sql);
    }
    final List<T> rawRows() { return read(build(limit, offset, null)); }
    private List<T> entities(List<T> rows) {
        // MyBatis may return a null element for a projection containing only SQL NULL.
        if (rows.stream().noneMatch(Objects::isNull)) return rows;
        List<T> result = new ArrayList<>(rows);
        try {
            var ctor = model.entity.getDeclaredConstructor();
            ctor.setAccessible(true);
            for (int i = 0; i < result.size(); i++) if (result.get(i) == null) {
                @SuppressWarnings("unchecked") T blank = (T) ctor.newInstance();
                for (var c : projection) if (!c.field().getType().isPrimitive()) c.field().set(blank, null);
                result.set(i, blank);
            }
            return result;
        } catch (ReflectiveOperationException e) { throw new IllegalStateException("Need a JavaBean constructor", e); }
    }

    public final List<T> list() { return entities(rawRows()); }
    public final Optional<T> first() { return fetchOne(1); }
    public final Optional<T> one() { return fetchOne(2); }
    private Optional<T> fetchOne(int max) {
        List<T> rows = read(build(limit == null ? max : Math.min(limit, max), offset, null));
        if (rows.size() > 1) throw new IllegalStateException("Expected at most one row");
        return Optional.ofNullable(rows.isEmpty() ? null : rows.get(0));
    }

    public final long count() {
        Sql.Bind b = new Sql.Bind();
        String from = " FROM " + dialect.table(model.table) + filter(b, false);
        if (!groupKeys.isEmpty()) {
            String keys = groupKeys.stream().map(c -> dialect.column(c.name())).collect(Collectors.joining(", "));
            from = " FROM (SELECT DISTINCT " + keys + from + ") less_groups";
        } else if (distinct) from = " FROM (SELECT DISTINCT " + columns() + from + ") less_distinct";
        return mapper.lessCount(b.finish("SELECT COUNT(*)" + from));
    }
    public final boolean exists() {
        Sql.Bind b = new Sql.Bind();
        return mapper.lessCount(b.finish("SELECT CASE WHEN EXISTS (SELECT 1 FROM " + dialect.table(model.table)
                + filter(b, false) + ") THEN 1 ELSE 0 END")) != 0;
    }
    public final BigDecimal sum(Getter<T, ? extends Number> field) { return number("SUM", field); }
    public final BigDecimal avg(Getter<T, ? extends Number> field) { return number("AVG", field); }
    private BigDecimal number(String op, Getter<T, ?> field) {
        if (!groupKeys.isEmpty()) throw new IllegalStateException("Aggregate with distinctOn is ambiguous");
        Sql.Bind b = new Sql.Bind();
        String expr = op + "(" + (distinct ? "DISTINCT " : "") + dialect.column(model.column(field).name()) + ")";
        return mapper.lessNumber(b.finish("SELECT " + expr + " FROM " + dialect.table(model.table) + filter(b, false)));
    }
    public final <V> V max(Getter<T, V> field) { return extreme("MAX", field); }
    public final <V> V min(Getter<T, V> field) { return extreme("MIN", field); }
    private <V> V extreme(String op, Getter<T, V> field) {
        if (!groupKeys.isEmpty()) throw new IllegalStateException("Aggregate with distinctOn is ambiguous");
        Sql.Bind b = new Sql.Bind();
        Model.Col c = model.column(field);
        String expr = op + "(" + dialect.column(c.name()) + ") AS " + dialect.column(c.field().getName());
        var rows = mapper.lessRows(b.finish("SELECT " + expr + " FROM " + dialect.table(model.table) + filter(b, false)));
        return rows.isEmpty() || rows.get(0) == null ? null : field.apply(rows.get(0));
    }

    private long pageOffset(int number, int size) {
        if (!waitPolicy.isEmpty()) throw new IllegalStateException("Use limit().list() with a lock wait policy");
        if (limit != null || offset != 0) throw new IllegalStateException("Do not mix pagination modes");
        if (number < 1 || size < 1) throw new IllegalArgumentException("Page and size must be positive");
        return (number - 1L) * size;
    }
    public final Page<T> page(int number, int size) {
        long start = pageOffset(number, size);
        long total = count();
        return new Page<>(number, size, total, start >= total ? List.of() : entities(read(build(size, start, null))));
    }
    public final Slice<T> slice(int number, int size) {
        long start = pageOffset(number, size);
        var rows = entities(read(build(Math.addExact(size, 1), start, null)));
        return new Slice<>(number, size, rows.size() > size, rows.subList(0, Math.min(size, rows.size())));
    }

    /** Ascending primary-key seek. No OFFSET scan, no count. */
    public final <K> CursorPage<T, K> cursor(K after, int size) {
        pageOffset(1, size);
        model.id.check(after);
        if (distinct || !groupKeys.isEmpty() || (!projection.isEmpty() && !projection.contains(model.id))
                || (!order.isEmpty() && (order.size() != 1 || !" ASC".equals(order.get(model.id)))))
            throw new IllegalArgumentException("Cursor requires the selected ascending primary key");
        var rows = read(build(Math.addExact(size, 1), 0, after));
        boolean more = rows.size() > size;
        @SuppressWarnings("unchecked") K next = more ? (K) model.id.read(rows.get(size - 1)) : null;
        return new CursorPage<>(rows.subList(0, Math.min(rows.size(), size)), next, more);
    }
}
