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
    private String lockClause = " FOR UPDATE";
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
    public final S forUpdate() {
        if (lock && !" FOR UPDATE".equals(lockClause)) throw new IllegalStateException("Lock strength already chosen");
        lock = true;
        lockClause = " FOR UPDATE";
        return self();
    }
    /** PostgreSQL FOR NO KEY UPDATE: blocks concurrent updates/deletes but not FOR KEY SHARE reads. */
    public final S forNoKeyUpdate() {
        if (lock && !" FOR NO KEY UPDATE".equals(lockClause)) throw new IllegalStateException("Lock strength already chosen");
        String clause = statements.noKeyUpdate();
        lock = true;
        lockClause = clause;
        return self();
    }
    public final S skipLocked() { return waitPolicy(true); }
    public final S nowait() { return waitPolicy(false); }
    private S waitPolicy(boolean skip) {
        if (!lock || !waitPolicy.isEmpty()) throw new IllegalStateException("Choose one policy after forUpdate() or forNoKeyUpdate()");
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

    private record Seek(List<Object> values) {}

    private String seekFilter(Sql.Bind b, Seek cursor) {
        var columns = order.keySet().stream().map(c -> dialect.column(c.name())).toList();
        var directions = new ArrayList<>(order.values());
        var guards = new StringJoiner(" AND ", " WHERE ", "");
        columns.forEach(c -> guards.add(c + " IS NOT NULL"));
        if (!cursor.values.isEmpty()) {
            List<String> args = cursor.values.stream().map(b::add).toList();
            if (new HashSet<>(directions).size() == 1) {
                String op = directions.get(0).equals(" ASC") ? " > " : " < ";
                guards.add("(" + String.join(", ", columns) + ")" + op + "(" + String.join(", ", args) + ")");
            } else {
                StringJoiner alternatives = new StringJoiner(" OR ", "(", ")");
                String prefix = "";
                for (int i = 0; i < columns.size(); i++) {
                    String op = directions.get(i).equals(" ASC") ? " > " : " < ";
                    alternatives.add(prefix + columns.get(i) + op + args.get(i));
                    prefix += columns.get(i) + " = " + args.get(i) + " AND ";
                }
                guards.add(alternatives.toString());
            }
        }
        return guards + additionalFilter(b);
    }

    private Sql build(Integer max, long skip, Object after) {
        if (lock && (distinct || !groupKeys.isEmpty())) throw new IllegalStateException("Cannot lock DISTINCT results");
        if (lock && skip != 0) throw new IllegalStateException("Use limit without offset for locking reads");
        Sql.Bind b = new Sql.Bind();
        String predicate = after instanceof Seek seek ? seekFilter(b, seek) : after == null ? filter(b, false)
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
        return b.finish(sql + (lock ? lockClause + waitPolicy : ""));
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
        if (max == 2 && limit != null && limit == 1)
            throw new IllegalStateException("Use first() with limit(1), one() checks uniqueness");
        if (lock && max == 2 && !singleKey()) throw new IllegalStateException("Use first() or lock one primary key");
        List<T> rows = entities(read(build(max, offset, null)));
        if (rows.size() > 1) throw new IllegalStateException("Expected at most one row");
        return Optional.ofNullable(rows.isEmpty() ? null : rows.get(0));
    }

    private void unlocked() {
        if (lock) throw new IllegalStateException("Use list(), first() or primary-key one() with forUpdate()");
    }

    public final long count() {
        unlocked();
        Sql.Bind b = new Sql.Bind();
        String from = " FROM " + dialect.table(model.table) + filter(b, false);
        if (!groupKeys.isEmpty()) {
            String keys = groupKeys.stream().map(c -> dialect.column(c.name())).collect(Collectors.joining(", "));
            from = " FROM (SELECT DISTINCT " + keys + from + ") less_groups";
        } else if (distinct) from = " FROM (SELECT DISTINCT " + columns() + from + ") less_distinct";
        return mapper.lessCount(b.finish("SELECT COUNT(*)" + from));
    }
    public final boolean exists() {
        unlocked();
        Sql.Bind b = new Sql.Bind();
        return mapper.lessCount(b.finish("SELECT CASE WHEN EXISTS (SELECT 1 FROM " + dialect.table(model.table)
                + filter(b, false) + ") THEN 1 ELSE 0 END")) != 0;
    }
    public final BigDecimal sum(Getter<T, ? extends Number> field) { return number("SUM", field); }
    public final BigDecimal avg(Getter<T, ? extends Number> field) { return number("AVG", field); }
    private BigDecimal number(String op, Getter<T, ?> field) {
        unlocked();
        if (!groupKeys.isEmpty()) throw new IllegalStateException("Aggregate with distinctOn is ambiguous");
        Sql.Bind b = new Sql.Bind();
        String expr = op + "(" + (distinct ? "DISTINCT " : "") + dialect.column(model.column(field).name()) + ")";
        return mapper.lessNumber(b.finish("SELECT " + expr + " FROM " + dialect.table(model.table) + filter(b, false)));
    }
    public final <V> V max(Getter<T, V> field) { return extreme("MAX", field); }
    public final <V> V min(Getter<T, V> field) { return extreme("MIN", field); }
    private <V> V extreme(String op, Getter<T, V> field) {
        unlocked();
        if (!groupKeys.isEmpty()) throw new IllegalStateException("Aggregate with distinctOn is ambiguous");
        Sql.Bind b = new Sql.Bind();
        Model.Col c = model.column(field);
        String expr = op + "(" + dialect.column(c.name()) + ") AS " + dialect.column(c.field().getName());
        var rows = mapper.lessRows(b.finish("SELECT " + expr + " FROM " + dialect.table(model.table) + filter(b, false)));
        return rows.isEmpty() || rows.get(0) == null ? null : field.apply(rows.get(0));
    }

    private long pageOffset(int number, int size) {
        unlocked();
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

    /** Seek over non-null ordered keys. The last sort column must be the unique primary key. */
    public final CursorPage<T, List<Object>> seek(List<?> after, int size) {
        pageOffset(1, size);
        var keys = List.copyOf(order.keySet());
        if (keys.isEmpty() || keys.get(keys.size() - 1) != model.id || distinct || !groupKeys.isEmpty()
                || (!projection.isEmpty() && !projection.containsAll(keys)))
            throw new IllegalArgumentException("Select all seek columns and order by primary key last");
        if (after != null) {
            if (after.size() != keys.size()) throw new IllegalArgumentException("Cursor arity mismatch");
            for (int i = 0; i < after.size(); i++) keys.get(i).check(Objects.requireNonNull(after.get(i)));
        }
        var cursor = new Seek(after == null ? List.of() : List.copyOf(after));
        var rows = read(build(Math.addExact(size, 1), 0, cursor));
        boolean more = rows.size() > size;
        var next = more ? keys.stream().map(c -> c.read(rows.get(size - 1))).toList() : null;
        return new CursorPage<>(rows.subList(0, Math.min(rows.size(), size)), next, more);
    }

    private Model.Col selected(Getter<T, ?> field) {
        var col = model.column(field);
        if (!projection.isEmpty() && !projection.contains(col))
            throw new IllegalArgumentException("Missing selected column " + col.name());
        return col;
    }

    public final <K> Map<K, T> mapBy(Getter<T, K> key) { return index(key, row -> row); }
    public final <K, V> Map<K, V> mapBy(Getter<T, K> key, Getter<T, V> value) {
        selected(value);
        return index(key, value);
    }
    private <K, V> Map<K, V> index(Getter<T, K> key, java.util.function.Function<T, V> value) {
        selected(key);
        Map<K, V> result = new LinkedHashMap<>();
        for (T row : list()) {
            K k = key.apply(row);
            if (result.containsKey(k)) throw new IllegalStateException("Duplicate map key, use groupByKey()");
            result.put(k, value.apply(row));
        }
        return Collections.unmodifiableMap(result);
    }
    public final <K> Map<K, List<T>> groupByKey(Getter<T, K> key) {
        selected(key);
        Map<K, List<T>> groups = new LinkedHashMap<>();
        for (T row : list()) groups.computeIfAbsent(key.apply(row), k -> new ArrayList<>()).add(row);
        groups.replaceAll((k, group) -> List.copyOf(group));
        return Collections.unmodifiableMap(groups);
    }

    public final <K> Aggregates<K> groupBy(Getter<T, K> key) { return new Aggregates<>(model.column(key)); }
    public final class Aggregates<K> {
        private final Model.Col key;
        private Aggregates(Model.Col key) { this.key = key; }
        public Map<K, Long> count() { return aggregate("COUNT(*)", Number::longValue); }
        public Map<K, BigDecimal> sum(Getter<T, ? extends Number> field) { return decimal("SUM", field); }
        public Map<K, BigDecimal> avg(Getter<T, ? extends Number> field) { return decimal("AVG", field); }
        private Map<K, BigDecimal> decimal(String op, Getter<T, ?> field) {
            return aggregate(op + "(" + dialect.column(model.column(field).name()) + ")", n -> new BigDecimal(n.toString()));
        }
        private <V> Map<K, V> aggregate(String expression, java.util.function.Function<Number, V> convert) {
            unlocked();
            if (distinct || !groupKeys.isEmpty() || !order.isEmpty() || limit != null || offset != 0 || !projection.isEmpty())
                throw new IllegalStateException("Use select().where(...).groupBy(...) without projection, sorting or paging");
            var b = new Sql.Bind();
            String column = dialect.column(key.name());
            Sql sql = b.finish("SELECT " + column + " AS less_key, " + expression + " AS less_value FROM "
                    + dialect.table(model.table) + filter(b, false) + " GROUP BY " + column);
            Map<K, V> result = new LinkedHashMap<>();
            for (var row : mapper.lessGroups(sql)) {
                Object raw = row == null ? null : row.get("less_key");
                key.check(raw);
                @SuppressWarnings("unchecked") K k = (K) raw;
                Number n = row == null ? null : (Number) row.get("less_value");
                result.put(k, n == null ? null : convert.apply(n));
            }
            return Collections.unmodifiableMap(result);
        }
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
