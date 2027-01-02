package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.*;
import java.util.List;
import java.util.Set;

enum PgDialect implements SqlDialect, SqlDialect.Values {
    INSTANCE;

    // PostgreSQL keywords with catcode R, C or T (cannot be used bare as a column/table or alias).
    private static final Set<String> RESERVED = Set.copyOf(new java.util.HashSet<>(List.of(
            "ALL", "ANALYSE", "ANALYZE", "AND", "ANY", "ARRAY", "AS", "ASC", "ASYMMETRIC", "AUTHORIZATION",
            "BETWEEN", "BIGINT", "BINARY", "BIT", "BOOLEAN", "BOTH", "CASE", "CAST", "CHAR", "CHARACTER",
            "CHECK", "COALESCE", "COLLATE", "COLLATION", "COLUMN", "CONCURRENTLY", "CONSTRAINT", "CREATE",
            "CROSS", "CURRENT_CATALOG", "CURRENT_DATE", "CURRENT_ROLE", "CURRENT_SCHEMA", "CURRENT_TIME",
            "CURRENT_TIMESTAMP", "CURRENT_USER", "DEC", "DECIMAL", "DEFAULT", "DEFERRABLE", "DESC", "DISTINCT",
            "DO", "ELSE", "END", "EXCEPT", "EXISTS", "EXTRACT", "FALSE", "FETCH", "FLOAT", "FOR", "FOREIGN",
            "FREEZE", "FROM", "FULL", "GRANT", "GREATEST", "GROUP", "GROUPING", "HAVING", "ILIKE", "IN",
            "INITIALLY", "INNER", "INOUT", "INT", "INTEGER", "INTERSECT", "INTERVAL", "INTO", "IS", "ISNULL",
            "JOIN", "JSON", "JSON_ARRAY", "JSON_ARRAYAGG", "JSON_EXISTS", "JSON_OBJECT", "JSON_OBJECTAGG",
            "JSON_EXISTS", "JSON_QUERY", "JSON_SCALAR", "JSON_SERIALIZE", "JSON_TABLE", "JSON_VALUE", "LATERAL",
            "LEADING", "LEAST", "LEFT", "LIKE", "LIMIT", "LOCALTIME", "LOCALTIMESTAMP", "MERGE_ACTION",
            "NATIONAL", "NATURAL", "NCHAR", "NONE", "NORMALIZE", "NOT", "NOTNULL", "NULL", "NULLIF", "NUMERIC",
            "OFFSET", "ON", "ONLY", "OR", "ORDER", "OUT", "OUTER", "OVERLAPS", "OVERLAY", "PLACING", "POSITION",
            "PRECISION", "PRIMARY", "REAL", "REFERENCES", "RETURNING", "RIGHT", "ROW", "SELECT", "SESSION_USER",
            "SETOF", "SIMILAR", "SMALLINT", "SOME", "SUBSTRING", "SYMMETRIC", "SYSTEM_USER", "TABLE",
            "TABLESAMPLE", "THEN", "TIME", "TIMESTAMP", "TO", "TRAILING", "TREAT", "TRIM", "TRUE", "UNION",
            "UNIQUE", "USER", "USING", "VALUES", "VARCHAR", "VARIADIC", "VERBOSE", "WHEN", "WHERE", "WINDOW",
            "WITH", "XMLATTRIBUTES", "XMLCONCAT", "XMLELEMENT", "XMLEXISTS", "XMLFOREST", "XMLNAMESPACES",
            "XMLPARSE", "XMLPI", "XMLROOT", "XMLSERIALIZE", "XMLTABLE")));

    private static String segment(String name) {
        if (name == null || name.isEmpty()) throw new IllegalArgumentException("Missing PostgreSQL identifier");
        if (name.matches("[a-z_][a-z0-9_]*") && !RESERVED.contains(name.toUpperCase(java.util.Locale.ROOT))) return name;
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    /** Quote only when required, keeping ordinary lower-case non-keywords readable. */
    static String quote(String name) { return segment(name); }

    /** Quote each segment of "table" or "schema.table" separately. */
    static String tableName(String name) {
        if (name == null) throw new IllegalArgumentException("Missing table name");
        String[] parts = name.split("\\.", -1);
        if (parts.length > 2) throw new IllegalArgumentException("Expected table or schema.table: " + name);
        return parts.length == 1 ? segment(parts[0]) : segment(parts[0]) + "." + segment(parts[1]);
    }

    @Override public String ilike() { return " ILIKE "; }
    @Override public String noKeyUpdate() { return " FOR NO KEY UPDATE"; }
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
        return "(NULL::" + tableName(table) + ")." + quote(column);
    }
    @Override public String from(String tuples, String alias, List<String> aliases) {
        return " FROM (VALUES " + tuples + ") AS " + alias + "(" + String.join(", ", aliases) + ")";
    }
}
