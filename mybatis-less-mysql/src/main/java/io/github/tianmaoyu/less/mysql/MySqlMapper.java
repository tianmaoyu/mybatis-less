package io.github.tianmaoyu.less.mysql;

import io.github.tianmaoyu.less.*;
import org.apache.ibatis.annotations.*;

/** Opt-in MySQL extensions with backtick identifiers. Existing LessMapper methods remain available. */
public interface MySqlMapper<T, ID> extends LessMapper<T, ID> {
    @Override default SqlDialect sqlDialect() { return MySqlDialect.DEFAULT; }
    @Override default MySqlDialect columnDialect() { return MySqlDialect.DEFAULT; }

    @Override
    @SuppressWarnings("unchecked")
    default MySqlInsert<T> insertInto(Getter<T, ?>... columns) { return new MySqlInsert<>(this, columns); }

    /**
     * Insert one row and write the database-generated key back into the entity's @Id property.
     * Requires @Id(generated = true) and a SIMPLE or REUSE executor. Transaction ownership stays with the caller.
     */
    default int insertWithGeneratedKey(T row) { return new MySqlInsert<T>(this).insertKey(row); }

    // Internal mapped statements. Keep these names distinct from application methods.
    @InsertProvider(value = MySqlStatements.class, method = "insert")
    @Options(useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int lessMysqlInsert(@Param("s") Sql sql);

    @InsertProvider(value = MySqlStatements.class, method = "insertKey")
    @Options(useGeneratedKeys = true, keyProperty = "holder.value", useCache = false, flushCache = Options.FlushCachePolicy.TRUE)
    int lessInsertGeneratedKey(@Param("s") Sql sql, @Param("holder") GeneratedKeyHolder holder);
}
