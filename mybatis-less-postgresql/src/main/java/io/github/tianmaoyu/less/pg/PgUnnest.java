package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.ColumnDialect;
import io.github.tianmaoyu.less.SqlDialect;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.util.List;
import java.util.function.IntFunction;
import org.apache.ibatis.type.TypeHandler;

/** Pack columns in the same row order, including SQL NULL slots. */
record PgUnnest(PgJson json) implements SqlDialect.Unnest {
    @Override public Class<? extends TypeHandler<?>> handler() { return PgArrayTypeHandler.class; }

    @Override public String array(ColumnDialect.Column column, int size, IntFunction<Object> read) {
        boolean document = column.field().isAnnotationPresent(Jsonb.class);
        Class<?> type = document ? String.class : MethodType.methodType(column.field().getType()).wrap().returnType();
        PgArrayTypeHandler.elementType(type);
        Object[] values = (Object[]) Array.newInstance(type, size);
        for (int i = 0; i < size; i++) {
            Object value = read.apply(i);
            values[i] = document && value != null ? json.codec().encode(value) : value;
        }
        String parameter = column.parameter(values);
        return document ? "CAST(" + parameter + " AS jsonb[])" : parameter;
    }

    @Override public String membership(String column, String array) { return column + " = ANY(" + array + ")"; }

    @Override public String insert(List<String> parameters) {
        return " SELECT * FROM UNNEST(" + String.join(", ", parameters) + ")";
    }

    @Override public String from(List<String> parameters, String alias, List<String> aliases) {
        return " FROM UNNEST(" + String.join(", ", parameters) + ") AS " + alias
                + "(" + String.join(", ", aliases) + ")";
    }
}
