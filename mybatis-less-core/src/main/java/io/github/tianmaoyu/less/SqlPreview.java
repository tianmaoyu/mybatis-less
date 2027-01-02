package io.github.tianmaoyu.less;

import java.lang.reflect.Array;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** JDBC placeholder order. Parameter values are explicitly accessible, never printed by toString. */
public record SqlPreview(String sql, List<Object> parameters) {
    private static final Pattern BIND = Pattern.compile("#\\{s\\.args\\[(\\d+)\\](?:,typeHandler=[A-Za-z0-9_.$]+)?\\}");
    // Skip "??", which PostgreSQL JDBC uses to escape the literal JSONB ? operator.
    private static final Pattern PLACEHOLDER = Pattern.compile("(?<!\\?)\\?(?!\\?)");
    public SqlPreview { parameters = Collections.unmodifiableList(new ArrayList<>(parameters)); }
    static SqlPreview of(Sql statement) {
        var args = new ArrayList<>();
        String text = BIND.matcher(Sql.provideSql(statement)).replaceAll(m -> {
            args.add(statement.getArgs().get(Integer.parseInt(m.group(1))));
            return "?";
        });
        return new SqlPreview(text, args);
    }

    /** Parameters with Java arrays expanded into readable lists; non-array values are unchanged. */
    public List<Object> displayParameters() {
        List<Object> out = new ArrayList<>(parameters.size());
        for (Object value : parameters) out.add(value != null && value.getClass().isArray() ? arrayList(value) : value);
        return List.copyOf(out);
    }

    /** Human-readable SQL for logs and debugging only; never pass it back to JDBC. */
    public String debugSql() {
        var matcher = PLACEHOLDER.matcher(sql);
        StringBuffer out = new StringBuffer();
        int index = 0;
        while (matcher.find()) {
            if (index >= parameters.size()) break;
            matcher.appendReplacement(out, Matcher.quoteReplacement(literal(parameters.get(index++))));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static List<Object> arrayList(Object array) {
        int size = Array.getLength(array);
        List<Object> values = new ArrayList<>(size);
        for (int i = 0; i < size; i++) values.add(Array.get(array, i));
        return List.copyOf(values);
    }

    private static String literal(Object value) {
        if (value == null) return "NULL";
        if (value instanceof String || value instanceof Character || value instanceof java.util.UUID)
            return "'" + value.toString().replace("'", "''") + "'";
        if (value.getClass().isArray()) {
            StringJoiner joiner = new StringJoiner(", ", "{", "}");
            for (Object item : arrayList(value)) joiner.add(literal(item));
            return joiner.toString();
        }
        if (value instanceof Number || value instanceof Boolean) return value.toString();
        return "'" + value.toString().replace("'", "''") + "'";
    }

    @Override public String toString() { return sql; }
}
