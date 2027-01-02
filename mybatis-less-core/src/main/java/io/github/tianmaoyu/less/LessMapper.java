package io.github.tianmaoyu.less;

import java.util.*;
import org.apache.ibatis.annotations.*;

/** Extend on a regular MyBatis mapper. The caller owns sessions and transactions. */
public interface LessMapper<T, ID> {
    default SqlDialect sqlDialect() { return SqlDialect.STANDARD; }
    default ColumnDialect columnDialect() { return ColumnDialect.STANDARD; }
    default FillRules fillRules() { return FillRules.NONE; }
    default int batchSize() { return 500; }

    default Query<T> select() { return new Query<>(this); }
    default Query<T> query() { return select(); }
    default <V> PathQuery<T, V> select(ColumnDialect.Path<T, V> path) { return new PathQuery<>(this, path); }
    default <V> ColumnQuery<T, V> select(Getter<T, V> field) { return new ColumnQuery<>(this, field); }
    @SuppressWarnings("unchecked")
    default Query<T> select(Getter<T, ?> first, Getter<T, ?> second, Getter<T, ?>... rest) {
        return select().project(first, second, rest);
    }
    @SuppressWarnings("unchecked")
    default Insert<T> insertInto(Getter<T, ?>... columns) { return new Insert<>(this, columns); }
    default long insert(List<T> rows) { return insertBatch(rows); }
    default EntityUpdate<T> update(List<T> rows) { return new EntityUpdate<>(updateBatchById(rows)); }
    default <R> BatchUpdateFrom<T, R> updateFrom(List<R> rows) {
        return new BatchUpdateFrom<>(this, List.copyOf(rows), null);
    }
    default Update<T, ID> update() { return new Update<>(this); }
    default Delete<T> delete() { return new Delete<>(this); }

    default Optional<T> findById(ID id) {
        return findByIds(List.of(id)).stream().findFirst();
    }

    default List<T> findByIds(Collection<ID> ids) {
        if (ids.isEmpty()) return List.of();
        Model m = Model.of(this);
        ColumnDialect dialect = columnDialect();
        Sql.Bind b = new Sql.Bind();
        return lessRows(b.finish("SELECT " + m.projection(dialect) + " FROM " + dialect.table(m.table)
                + " WHERE " + b.in(dialect, m.id, ids, sqlDialect())));
    }

    default int insert(T row) { return Math.toIntExact(insertBatch(List.of(row))); }
    @SuppressWarnings("unchecked")
    default long insertBatch(List<T> rows) { return insertInto().values(rows).execute(); }

    default BatchUpdate<T> updateBatchById(List<T> rows) {
        return new BatchUpdate<>(this, List.copyOf(rows));
    }

    /** Batch changes sourced from DTOs. The extractor must return the target primary key. */
    default <R> BatchUpdateFrom<T, R> updateBatchById(List<R> rows, java.util.function.Function<R, ID> id) {
        return new BatchUpdateFrom<>(this, List.copyOf(rows), Objects.requireNonNull(id));
    }

    default int deleteById(ID id) { return Math.toIntExact(deleteByIds(List.of(id))); }

    default long deleteByIds(Collection<ID> ids) {
        return Batches.delete(this, List.copyOf(new LinkedHashSet<>(ids)));
    }

    // Internal mapped statements. Keep these names distinct from application methods.
    @SelectProvider(Sql.class)
    List<T> lessRows(@Param("s") Sql sql);

    // Never satisfy a locking query from MyBatis' session or second-level cache.
    @SelectProvider(value = Sql.class, affectData = true)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<T> lessLockedRows(@Param("s") Sql sql);

    @SelectProvider(Sql.class)
    List<Map<String, Object>> lessGroups(@Param("s") Sql sql);

    @SelectProvider(Sql.class)
    List<String> lessText(@Param("s") Sql sql);

    @SelectProvider(Sql.class)
    long lessCount(@Param("s") Sql sql);

    @SelectProvider(Sql.class)
    java.math.BigDecimal lessNumber(@Param("s") Sql sql);

    @InsertProvider(Sql.class)
    int lessInsert(@Param("s") Sql sql);

    @UpdateProvider(Sql.class)
    int lessUpdate(@Param("s") Sql sql);

    @DeleteProvider(Sql.class)
    int lessDelete(@Param("s") Sql sql);
}
