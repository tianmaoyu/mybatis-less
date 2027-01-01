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

    // A repeated locking read must reach the database even in the same SqlSession.
    @SelectProvider(value = Sql.class, affectData = true)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<T> lessLockedRows(@Param("s") Sql sql);

    @SelectProvider(value = Sql.class, affectData = true)
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    List<T> lessReturning(@Param("s") Sql sql);
}
