package io.github.tianmaoyu.less.mysql;

import io.github.tianmaoyu.less.ColumnDialect;

/** Backtick identifier renderer. Qualified table names quote each segment separately. */
public final class MySqlDialect implements ColumnDialect, io.github.tianmaoyu.less.SqlDialect {
    @Override public String changed(String column, String value) { return "NOT (" + column + " <=> " + value + ")"; }
    @Override public String waitPolicy(boolean skip) { return skip ? " SKIP LOCKED" : " NOWAIT"; }
    public static final MySqlDialect DEFAULT = new MySqlDialect();

    public MySqlDialect() {}

    private static String segment(String name) {
        if (name == null || name.isEmpty() || name.indexOf('`') >= 0 || name.indexOf('.') >= 0)
            throw new IllegalArgumentException("Invalid MySQL identifier segment: " + name);
        return "`" + name + "`";
    }

    @Override public String table(String name) {
        if (name == null) throw new IllegalArgumentException("Missing table name");
        String[] parts = name.split("\\.", -1);
        if (parts.length > 2) throw new IllegalArgumentException("Expected table or schema.table: " + name);
        StringBuilder out = new StringBuilder(segment(parts[0]));
        if (parts.length == 2) out.append('.').append(segment(parts[1]));
        return out.toString();
    }

    @Override public String column(String name) { return segment(name); }
}
