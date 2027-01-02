package io.github.tianmaoyu.less;

import java.lang.reflect.Field;
import java.util.List;
import java.util.function.Function;

/** Mapper-owned SQL renderer. Paths and edits are data, never user-supplied SQL snippets. */
public interface ColumnDialect {
    ColumnDialect STANDARD = new ColumnDialect() {};

    interface Path<T, V> { Getter<T, ?> root(); }
    interface Predicate<T> { Path<T, ?> path(); }
    interface Edit<V> {}
    record Change(Path<?, ?> path, Object value) {}
    record Patch(String expression, List<String> guards) {}
    record Column(Field field, String name, Function<Object, String> bind) {
        public String parameter(Object value) { return bind.apply(value); }
    }

    /** Qualified table name ("table" or "schema.table"); default keeps core's unquoted form. */
    default String table(String name) { return name; }
    /** Single column name (also used for result aliases); default keeps core's unquoted form. */
    default boolean unquotedProjection() { return false; }
    default String column(String name) { return name; }
    default <T, D> JsonDocument<T, D> document(Getter<T, D> field) {
        throw new UnsupportedOperationException("JSONB requires a supporting mapper dialect");
    }
    default <T, E> ArrayField<T, E> array(Getter<T, E[]> field) {
        throw new UnsupportedOperationException("Arrays require a supporting mapper dialect");
    }
    default String parameter(Column column, Object value) { return column.parameter(value); }
    default String project(Column column, Path<?, ?> path) { throw unsupported(); }
    default <V> V decode(Path<?, V> path, String value) { throw unsupported(); }
    default String read(Column column, Path<?, ?> path) { throw unsupported(); }
    default String argument(Column column, Path<?, ?> path, Object value) { throw unsupported(); }
    default String test(Column column, Predicate<?> predicate) { throw unsupported(); }
    default Patch patch(Column column, List<Change> changes) { throw unsupported(); }
    private static IllegalArgumentException unsupported() {
        return new IllegalArgumentException("This mapper does not support column paths");
    }
}
