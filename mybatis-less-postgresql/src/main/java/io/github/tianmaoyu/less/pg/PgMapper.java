package io.github.tianmaoyu.less.pg;

import java.util.List;
import io.github.tianmaoyu.less.*;
import org.apache.ibatis.annotations.*;

/** Opt-in PostgreSQL statements. Existing LessMapper methods remain available. */
public interface PgMapper<T, ID> extends LessMapper<T, ID> {
    @Override default SqlDialect sqlDialect() { return PgDialect.INSTANCE; }
    @Override default PgJson columnDialect() { return PgJson.DEFAULT; }

    @Override
    @SuppressWarnings("unchecked")
    default PgInsert<T> insertInto(Getter<T, ?>... fields) { return new PgInsert<>(this, fields); }

    /**
     * Insert one row via INSERT ... RETURNING and write the database-generated key back into the
     * entity's @Id property. Requires @Id(generated = true). Transaction ownership stays with the caller.
     */
    default int insertWithGeneratedKey(T row) { return new PgInsert<>(this).insertKey(row); }

    @SelectProvider(value = Sql.class, affectData = true)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<T> lessReturning(@Param("s") Sql sql);
}
