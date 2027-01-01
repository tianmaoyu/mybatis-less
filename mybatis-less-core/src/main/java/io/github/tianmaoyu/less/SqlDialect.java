package io.github.tianmaoyu.less;

import java.util.List;

/** Optional statement features. Unsupported operations fail before a mapper sends SQL. */
public interface SqlDialect {
    SqlDialect STANDARD = new SqlDialect() {};

    default String ilike() { throw unsupported("ilike"); }
    default String distinctOn(List<String> keys) { throw unsupported("distinctOn"); }
    default String waitPolicy(boolean skip) { throw unsupported("lock wait policy"); }
    default String changed(String column, String value) { throw unsupported("ifChanged"); }
    default String returning(String projection) { throw unsupported("returning"); }
    default <T> List<T> writeRows(LessMapper<T, ?> mapper, Sql sql) { throw unsupported("returning"); }
    default <T> List<T> lockRows(LessMapper<T, ?> mapper, Sql sql) { return mapper.lessRows(sql); }

    /** A null strategy keeps the portable CASE renderer. */
    default Values valuesStrategy() { return null; }
    interface Values {
        String typedNull(String table, String column);
        String from(String tuples, String alias, List<String> aliases);
    }

    private static UnsupportedOperationException unsupported(String feature) {
        return new UnsupportedOperationException(feature + " requires a supporting mapper dialect");
    }
}
