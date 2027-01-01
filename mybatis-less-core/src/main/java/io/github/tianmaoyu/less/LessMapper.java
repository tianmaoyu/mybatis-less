package io.github.tianmaoyu.less;

import java.util.*;
import org.apache.ibatis.annotations.*;

/** Extend on a regular MyBatis mapper. The caller owns sessions and transactions. */
public interface LessMapper<T, ID> {
    default FillRules fillRules() { return FillRules.NONE; }
    default int batchSize() { return 500; }

    default Query<T> query() { return new Query<>(this); }
    default Update<T, ID> update() { return new Update<>(this); }
    default Delete<T> delete() { return new Delete<>(this); }

    default Optional<T> findById(ID id) {
        return findByIds(List.of(id)).stream().findFirst();
    }

    default List<T> findByIds(Collection<ID> ids) {
        if (ids.isEmpty()) return List.of();
        Model m = Model.of(this);
        Sql.Bind b = new Sql.Bind();
        return lessRows(b.finish("SELECT " + m.projection + " FROM " + m.table + " WHERE " + b.in(m.id, ids)));
    }

    default int insert(T row) { return Math.toIntExact(insertBatch(List.of(row))); }
    default long insertBatch(List<T> rows) { return Batches.insert(this, List.copyOf(rows)); }

    default BatchUpdate<T> updateBatchById(List<T> rows) {
        return new BatchUpdate<>(this, List.copyOf(rows));
    }

    /** Batch changes sourced from DTOs. The extractor must return the target primary key. */
    default <R> BatchUpdateFrom<T, R> updateBatchById(List<R> rows, java.util.function.Function<R, ID> id) {
        return new BatchUpdateFrom<>(this, List.copyOf(rows), id);
    }

    default int deleteById(ID id) { return Math.toIntExact(deleteByIds(List.of(id))); }

    default long deleteByIds(Collection<ID> ids) {
        return Batches.delete(this, List.copyOf(new LinkedHashSet<>(ids)));
    }

    // Internal mapped statements. Keep these names distinct from application methods.
    @SelectProvider(Sql.class)
    List<T> lessRows(@Param("s") Sql sql);

    @SelectProvider(Sql.class)
    long lessCount(@Param("s") Sql sql);

    @InsertProvider(Sql.class)
    int lessInsert(@Param("s") Sql sql);

    @UpdateProvider(Sql.class)
    int lessUpdate(@Param("s") Sql sql);

    @DeleteProvider(Sql.class)
    int lessDelete(@Param("s") Sql sql);
}
