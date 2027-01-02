package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.*;
import java.util.List;

enum PgDialect implements SqlDialect, SqlDialect.Values {
    INSTANCE;

    @Override public String ilike() { return " ILIKE "; }
    @Override public String distinctOn(List<String> keys) {
        return "DISTINCT ON (" + String.join(", ", keys) + ") ";
    }
    @Override public String waitPolicy(boolean skip) { return skip ? " SKIP LOCKED" : " NOWAIT"; }
    @Override public String changed(String column, String value) { return column + " IS DISTINCT FROM " + value; }
    @Override public String returning(String projection) { return " RETURNING " + projection; }
    @Override public <T> List<T> writeRows(LessMapper<T, ?> mapper, Sql sql) {
        return ((PgMapper<T, ?>) mapper).lessReturning(sql);
    }
    @Override public Unnest membership(ColumnDialect columns, java.lang.reflect.Field field, int size) {
        if (size < 64 || field.isAnnotationPresent(Jsonb.class)) return null;
        Class<?> type = java.lang.invoke.MethodType.methodType(field.getType()).wrap().returnType();
        return PgArrayTypeHandler.supports(type) ? unnest(columns) : null;
    }
    @Override public String limitedWrite(String table, String key, String predicate, String order, String limit, boolean skip) {
        return " WHERE " + key + " IN (SELECT " + key + " FROM " + table + predicate + " ORDER BY " + order
                + " LIMIT " + limit + " FOR UPDATE" + (skip ? " SKIP LOCKED" : "") + ")";
    }
    @Override public Unnest unnest(ColumnDialect columns) { return new PgUnnest((PgJson) columns); }
    @Override public Values valuesStrategy() { return this; }
    @Override public String typedNull(String table, String column) {
        // An all-NULL VALUES column would otherwise resolve to text.
        return "(NULL::" + table + ")." + column;
    }
    @Override public String from(String tuples, String alias, List<String> aliases) {
        return " FROM (VALUES " + tuples + ") AS " + alias + "(" + String.join(", ", aliases) + ")";
    }
}
