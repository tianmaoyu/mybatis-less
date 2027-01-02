package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.ArrayField;
import io.github.tianmaoyu.less.Getter;
import io.github.tianmaoyu.less.ColumnDialect.*;
import java.util.*;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.type.JdbcType;

/** Native one-dimensional PostgreSQL arrays, independent of the JSON codec. */
public final class PgArrays {
    record Field<T, E>(Getter<T, E[]> root) implements ArrayField<T, E>, Path<T, E[]> {
        @Override public Path<T, E[]> path() { return this; }
    }

    /** Register only the concrete array classes used by this data source. */
    public static void register(Configuration configuration, Class<?>... arrayTypes) {
        var registry = configuration.getTypeHandlerRegistry();
        for (Class<?> type : arrayTypes) {
            component(type);
            var existing = registry.getTypeHandler(type, JdbcType.ARRAY);
            if (existing instanceof PgArrayTypeHandler) continue;
            if (existing != null) throw new IllegalArgumentException("Existing array handler for " + type);
            registry.register(type, JdbcType.ARRAY, PgArrayTypeHandler.class);
        }
    }

    private static Class<?> component(Class<?> type) {
        Class<?> item = type.getComponentType();
        if (item != String.class && item != Long.class && item != Integer.class && item != Boolean.class
                && item != UUID.class && item != java.math.BigDecimal.class && item != Double.class
                && item != Float.class && item != Short.class)
            throw new IllegalArgumentException("Expected a supported one-dimensional boxed array: " + type);
        return item;
    }

    private final Column column;
    private final String name;
    private final Class<?> component;
    private final String type;

    PgArrays(Column column) {
        this.column = column;
        name = PgDialect.quote(column.name());
        component = component(column.field().getType());
        type = PgArrayTypeHandler.elementType(component);
    }
    private String scalar(Object value) {
        if (!component.isInstance(value)) throw new IllegalArgumentException("Expected " + component);
        return "CAST(" + column.parameter(value) + " AS " + type + ")";
    }
    private String array(List<?> values) {
        var result = new StringJoiner(", ", "ARRAY[", "]");
        for (var v : values) result.add(scalar(v));
        return result.toString();
    }
    String size() { return "cardinality(" + name + ")"; }
    String test(ArrayField.Test<?> test) {
        return switch (test.check()) {
            case EMPTY -> size() + " = 0";
            case CONTAINS -> name + " @> ARRAY[" + scalar(test.value()) + "]";
            case ANY -> name + " && " + array((List<?>) test.value());
            case ALL -> name + " @> " + array((List<?>) test.value());
            case MATCH -> throw new IllegalArgumentException("Object matching requires JSONB");
        };
    }

    Patch patch(List<Change> changes) {
        if (changes.size() != 1 || !(changes.get(0).value() instanceof ArrayField.Edit<?> edit))
            throw new IllegalArgumentException("Expected one edit per array column");
        var guards = new ArrayList<String>();
        guards.add(name + " IS NOT NULL");
        guards.add(size() + " = 0 OR (array_ndims(" + name + ") = 1 AND array_lower(" + name + ", 1) = 1)");
        Object value = edit.value();
        String result = switch (edit.op()) {
            case APPEND -> "array_append(" + name + ", " + scalar(value) + ")";
            case PREPEND -> "array_prepend(" + scalar(value) + ", " + name + ")";
            case APPEND_ALL -> "array_cat(" + name + ", " + array((List<?>) value) + ")";
            case APPEND_IF_ABSENT, REMOVE -> {
                String item = scalar(value);
                boolean remove = edit.op() == ArrayField.Op.REMOVE;
                guards.add((remove ? "" : "NOT ") + "(" + name + " @> ARRAY[" + item + "])");
                yield (remove ? "array_remove(" : "array_append(") + name + ", " + item + ")";
            }
            case REMOVE_AT -> {
                String index = column.parameter(value);
                guards.add(size() + " > " + index);
                yield "ARRAY(SELECT _less_a.item FROM unnest(" + name + ") WITH ORDINALITY AS _less_a(item, pos)"
                        + " WHERE _less_a.pos - 1 <> " + index + " ORDER BY _less_a.pos)";
            }
            default -> throw new IllegalArgumentException("Object edits require JSONB");
        };
        return new Patch(result, guards);
    }
}
