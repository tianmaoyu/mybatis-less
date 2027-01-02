package io.github.tianmaoyu.less;

import java.util.List;
import java.util.function.IntFunction;
import org.apache.ibatis.type.TypeHandler;

/** Optional statement features. Unsupported operations fail before a mapper sends SQL. */
public interface SqlDialect {
    SqlDialect STANDARD = new SqlDialect() {};

    default String ilike() { throw unsupported("ilike"); }
    default String distinctOn(List<String> keys) { throw unsupported("distinctOn"); }
    default String waitPolicy(boolean skip) { throw unsupported("lock wait policy"); }
    default String noKeyUpdate() { throw unsupported("forNoKeyUpdate"); }
    default String changed(String column, String value) { throw unsupported("ifChanged"); }
    default String returning(String projection) { throw unsupported("returning"); }
    default <T> List<T> writeRows(LessMapper<T, ?> mapper, Sql sql) { throw unsupported("returning"); }
    default <T> List<T> lockRows(LessMapper<T, ?> mapper, Sql sql) { return mapper.lessLockedRows(sql); }

    default Unnest membership(ColumnDialect columns, java.lang.reflect.Field field, int size) { return null; }

    default String limitedWrite(String table, String key, String predicate, String order, String limit, boolean skip) {
        throw unsupported("limited write");
    }

    /** A null strategy keeps the portable CASE renderer. */
    default Values valuesStrategy() { return null; }
    interface Values {
        String typedNull(String table, String column);
        String from(String tuples, String alias, List<String> aliases);
    }

    /** One JDBC array for each key or input column in a chunk. */
    default Unnest unnest(ColumnDialect columns) { throw unsupported("unnest"); }
    interface Unnest {
        Class<? extends TypeHandler<?>> handler();
        String array(ColumnDialect.Column column, int size, IntFunction<Object> read);
        default String membership(String column, String array) { throw unsupported("array membership"); }
        default String insert(List<String> parameters) { throw unsupported("array insert"); }
        String from(List<String> parameters, String alias, List<String> aliases);
    }

    private static UnsupportedOperationException unsupported(String feature) {
        return new UnsupportedOperationException(feature + " requires a supporting mapper dialect");
    }
}
