package io.github.tianmaoyu.less;

import java.util.*;
import org.apache.ibatis.annotations.Param;

/** Only this package constructs executable statements. */
public final class Sql {
    private final String text;
    private final List<Object> args;

    private Sql(String text, List<Object> args) {
        // The same MyBatis parameter may occur in both SET and a guard.
        if (placeholders(text) > Bind.MAX) throw new IllegalArgumentException("Too many JDBC parameters");
        this.text = text;
        this.args = Collections.unmodifiableList(new ArrayList<>(args));
    }

    public static String provideSql(@Param("s") Sql sql) { return sql.text; }
    public List<Object> getArgs() { return args; }
    Sql suffix(String clause) { return new Sql(text + clause, args); }

    static int placeholders(String sql) {
        int count = 0;
        for (int i = sql.indexOf("#{"); i >= 0; i = sql.indexOf("#{", i + 2)) count++;
        return count;
    }

    static final class Bind {
        static final int MAX = 30000;
        private final List<Object> args = new ArrayList<>();
        int size() { return args.size(); }
        Bind copy() {
            Bind copy = new Bind();
            copy.args.addAll(args);
            return copy;
        }
        ColumnDialect.Column column(Model.Col c) {
            return new ColumnDialect.Column(c.field(), c.name(), this::add);
        }
        ColumnDialect.Column arrayColumn(Model.Col c, SqlDialect.Unnest strategy) {
            String option = ",typeHandler=" + strategy.handler().getName();
            return new ColumnDialect.Column(c.field(), c.name(), value -> add(value, option));
        }
        String add(Object value) { return add(value, ""); }
        private String add(Object value, String option) {
            if (args.size() >= MAX) throw new IllegalArgumentException("Too many parameters");
            String path = "#{s.args[" + args.size() + "]" + option + "}";
            args.add(value);
            return path;
        }
        String in(ColumnDialect dialect, Model.Col col, Collection<?> values) {
            return in(dialect, col, values, SqlDialect.STANDARD);
        }
        String in(ColumnDialect dialect, Model.Col col, Collection<?> values, SqlDialect statements) {
            Objects.requireNonNull(values, "Missing IN values");
            if (values.isEmpty()) return "1 = 0";
            var arrays = statements.membership(dialect, col.field(), values.size());
            if (arrays != null) {
                List<Object> copy = new ArrayList<>(values.size());
                for (Object v : values) {
                    col.check(Objects.requireNonNull(v, "Null IN value"));
                    copy.add(v);
                }
                return arrays.membership(dialect.column(col.name()), arrays.array(arrayColumn(col, arrays),
                        copy.size(), copy::get));
            }
            StringJoiner list = new StringJoiner(", ", dialect.column(col.name()) + " IN (", ")");
            for (Object v : values) {
                col.check(Objects.requireNonNull(v, "Null IN value"));
                list.add(dialect.parameter(column(col), v));
            }
            return list.toString();
        }
        Sql finish(String text) { return new Sql(text, args); }
    }
}
