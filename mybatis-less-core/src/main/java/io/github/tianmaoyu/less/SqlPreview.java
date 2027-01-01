package io.github.tianmaoyu.less;

import java.util.*;
import java.util.regex.Pattern;

/** JDBC placeholder order. Parameter values are explicitly accessible, never printed by toString. */
public record SqlPreview(String sql, List<Object> parameters) {
    private static final Pattern BIND = Pattern.compile("#\\{s\\.args\\[(\\d+)\\](?:,typeHandler=[A-Za-z0-9_.$]+)?\\}");
    public SqlPreview { parameters = Collections.unmodifiableList(new ArrayList<>(parameters)); }
    static SqlPreview of(Sql statement) {
        var args = new ArrayList<>();
        String text = BIND.matcher(Sql.provideSql(statement)).replaceAll(m -> {
            args.add(statement.getArgs().get(Integer.parseInt(m.group(1))));
            return "?";
        });
        return new SqlPreview(text, args);
    }
    @Override public String toString() { return sql; }
}
