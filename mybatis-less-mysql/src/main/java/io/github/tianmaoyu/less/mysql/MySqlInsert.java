package io.github.tianmaoyu.less.mysql;

import io.github.tianmaoyu.less.*;
import java.util.*;

/** MySQL INSERT supporting ON DUPLICATE KEY UPDATE through the MySQL 8.4 row alias syntax. */
public final class MySqlInsert<T> extends Insert<T> {
    private final MySqlMapper<T, ?> mapper;
    private final List<Getter<T, ?>> updates = new ArrayList<>();
    private boolean upsert;

    @SafeVarargs
    MySqlInsert(MySqlMapper<T, ?> mapper, Getter<T, ?>... fields) {
        super(mapper, fields);
        this.mapper = mapper;
    }

    @Override public MySqlInsert<T> values(T row) { super.values(row); return this; }
    @Override public MySqlInsert<T> values(List<T> rows) { super.values(rows); return this; }

    /**
     * Update these columns when any PRIMARY KEY or UNIQUE index conflicts.
     * MySQL fires on any unique index rather than a caller-selected target; pass conflict-free primary keys
     * unless intentionally updating a primary-key conflict. Returns driver-reported affected rows.
     */
    @SafeVarargs
    public final MySqlInsert<T> onDuplicateKeyUpdate(Getter<T, ?>... fields) {
        if (upsert) throw new IllegalStateException("Duplicate key action already configured");
        if (fields == null || fields.length == 0) throw new IllegalArgumentException("Missing update columns");
        for (var field : fields) updates.add(Objects.requireNonNull(field, "Missing update column"));
        upsert = true;
        return this;
    }

    @Override protected String suffix(InsertContext context, boolean returning) {
        if (returning) throw new IllegalStateException("MySQL does not support RETURNING");
        if (!upsert) return "";
        Map<String, String> assignments = new LinkedHashMap<>();
        for (var field : updates) {
            String col = context.column(field, true);
            if (assignments.putIfAbsent(col, "`less_new`." + col) != null)
                throw new IllegalArgumentException("Duplicate assignment: " + col);
        }
        context.updateBindings().forEach((name, binding) -> assignments.put(name, binding));
        StringJoiner set = new StringJoiner(", ");
        assignments.forEach((name, expr) -> set.add(name + " = " + expr));
        return " AS `less_new` ON DUPLICATE KEY UPDATE " + set;
    }

    @Override public long execute() { return run(false, mapper::lessMysqlInsert); }

    int insertKey(T row) {
        requireGeneratedKey();
        Objects.requireNonNull(row, "Missing row");
        values(row);
        GeneratedKeyHolder holder = new GeneratedKeyHolder();
        int count = Math.toIntExact(run(false, sql -> mapper.lessInsertGeneratedKey(sql, holder)));
        writeGeneratedKey(row, holder.getValue());
        return count;
    }
}
