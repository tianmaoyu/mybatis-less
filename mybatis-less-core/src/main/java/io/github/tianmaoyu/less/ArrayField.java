package io.github.tianmaoyu.less;

import java.util.*;
import java.util.function.Consumer;

/** Typed array operations shared by JSON lists and native array columns. */
public interface ArrayField<T, E> {
    ColumnDialect.Path<T, ?> path();
    enum Check { CONTAINS, ANY, ALL, EMPTY, MATCH }
    enum Op { APPEND, PREPEND, APPEND_ALL, APPEND_IF_ABSENT, REMOVE, REMOVE_AT, UPDATE, REMOVE_IF }
    record Test<T>(ColumnDialect.Path<T, ?> path, Check check, Object value) implements ColumnDialect.Predicate<T> {}
    record Edit<E>(Op op, Object value) implements ColumnDialect.Edit<List<E>> {}
    record Size<T>(ColumnDialect.Path<T, ?> path) implements ColumnDialect.Path<T, Integer> {
        @Override public Getter<T, ?> root() { return path.root(); }
    }

    private List<E> items(Collection<? extends E> input) {
        if (input.isEmpty()) throw new IllegalArgumentException("Expected at least one array element");
        return List.copyOf(input);
    }
    default Size<T> size() { return new Size<>(path()); }
    default ColumnDialect.Predicate<T> isEmpty() { return new Test<>(path(), Check.EMPTY, null); }
    default ColumnDialect.Predicate<T> contains(E item) {
        return new Test<>(path(), Check.CONTAINS, Objects.requireNonNull(item));
    }
    default ColumnDialect.Predicate<T> containsAny(Collection<? extends E> values) {
        return new Test<>(path(), Check.ANY, items(values));
    }
    default ColumnDialect.Predicate<T> containsAll(Collection<? extends E> values) {
        return new Test<>(path(), Check.ALL, items(values));
    }

    default ColumnDialect.Edit<List<E>> append(E item) { return new Edit<>(Op.APPEND, Objects.requireNonNull(item)); }
    default ColumnDialect.Edit<List<E>> prepend(E item) { return new Edit<>(Op.PREPEND, Objects.requireNonNull(item)); }
    default ColumnDialect.Edit<List<E>> appendAll(Collection<? extends E> values) {
        return new Edit<>(Op.APPEND_ALL, items(values));
    }
    default ColumnDialect.Edit<List<E>> appendIfAbsent(E item) {
        return new Edit<>(Op.APPEND_IF_ABSENT, Objects.requireNonNull(item));
    }
    default ColumnDialect.Edit<List<E>> remove(E item) { return new Edit<>(Op.REMOVE, Objects.requireNonNull(item)); }
    default ColumnDialect.Edit<List<E>> removeAt(int index) {
        if (index < 0) throw new IllegalArgumentException("Negative array index");
        return new Edit<>(Op.REMOVE_AT, index);
    }

    interface ObjectsPath<T, E> extends ArrayField<T, E> {
        default ColumnDialect.Predicate<T> anyMatch(Consumer<ElementCriteria.Match<E>> callback) {
            return new Test<>(path(), Check.MATCH, ElementCriteria.match(callback));
        }
        default ColumnDialect.Edit<List<E>> update(Consumer<ElementCriteria.Update<E>> callback) {
            return new Edit<>(Op.UPDATE, ElementCriteria.update(callback));
        }
        default ColumnDialect.Edit<List<E>> removeIf(Consumer<ElementCriteria.Match<E>> callback) {
            return new Edit<>(Op.REMOVE_IF, ElementCriteria.match(callback));
        }
    }
}
