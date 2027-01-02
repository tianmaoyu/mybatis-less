package io.github.tianmaoyu.less;

import java.util.*;
import java.util.function.Consumer;

/** A typed document path. The mapper dialect owns path resolution and SQL rendering. */
public interface JsonDocument<T, D> extends ColumnDialect.Path<T, D> {
    <V> JsonDocument<T, V> get(Getter<D, V> field);
    ColumnDialect.Predicate<T> exists();
    ColumnDialect.Predicate<T> missing();
    ColumnDialect.Predicate<T> isJsonNull();
    <E> ColumnDialect.Predicate<T> contains(Getter<D, List<E>> field, E item);

    /** A reusable edit bound to its entity and document path. */
    record Operation<T>(ColumnDialect.Path<T, ?> path, Object value) {
        public Operation {
            Objects.requireNonNull(path);
            Objects.requireNonNull(value, "Use setNull or delete");
        }
    }

    default <V> Operation<T> set(Getter<D, V> field, V value) { return new Operation<>(get(field), value); }
    Operation<T> setNull(Getter<D, ?> field);
    Operation<T> delete(Getter<D, ?> field);
    <V> Operation<T> merge(Getter<D, V> field, V object);
    <E> Operation<T> append(Getter<D, List<E>> field, E item);
    <E> Operation<T> remove(Getter<D, List<E>> field, E item);
    <N extends Number> Operation<T> increment(Getter<D, N> field, N amount);
    <N extends Number> Operation<T> decrement(Getter<D, N> field, N amount);

    /** Collect operations first, so a failed callback does not change the UPDATE. */
    final class Editor<T, D> {
        private final JsonDocument<T, D> path;
        private final List<Operation<T>> operations = new ArrayList<>();

        Editor(JsonDocument<T, D> path) { this.path = path; }
        List<Operation<T>> collect(Consumer<Editor<T, D>> callback) {
            callback.accept(this);
            if (operations.isEmpty()) throw new IllegalArgumentException("Empty JSONB edit");
            return operations;
        }
        private Editor<T, D> add(Operation<T> op) { operations.add(op); return this; }
        public <V> Editor<T, D> get(Getter<D, V> field, Consumer<Editor<T, V>> callback) {
            operations.addAll(new Editor<>(path.get(field)).collect(callback));
            return this;
        }
        public <V> Editor<T, D> set(Getter<D, V> field, V value) { return add(path.set(field, value)); }
        public Editor<T, D> setNull(Getter<D, ?> field) { return add(path.setNull(field)); }
        public Editor<T, D> delete(Getter<D, ?> field) { return add(path.delete(field)); }
        public <V> Editor<T, D> merge(Getter<D, V> field, V object) { return add(path.merge(field, object)); }
        public <E> Editor<T, D> append(Getter<D, List<E>> field, E item) { return add(path.append(field, item)); }
        public <E> Editor<T, D> remove(Getter<D, List<E>> field, E item) { return add(path.remove(field, item)); }
        public <N extends Number> Editor<T, D> increment(Getter<D, N> field, N amount) {
            return add(path.increment(field, amount));
        }
        public <N extends Number> Editor<T, D> decrement(Getter<D, N> field, N amount) {
            return add(path.decrement(field, amount));
        }
    }

    /** All predicates use the ordinary WHERE renderer and are grouped with AND. */
    final class Filter<T, D> {
        private final JsonDocument<T, D> path;
        private final Where.Group<T> group;
        private boolean populated;
        private Comparison<?> pending;

        Filter(JsonDocument<T, D> path, Where.Group<T> group) { this.path = path; this.group = group; }
        void collect(Consumer<Filter<T, D>> callback) {
            callback.accept(this);
            if (!populated || pending != null) throw new IllegalArgumentException("Empty or incomplete JSONB filter");
        }
        public <V> Comparison<V> get(Getter<D, V> field) {
            if (pending != null) throw new IllegalStateException("Missing comparison");
            var step = new Comparison<>(path.get(field));
            pending = step;
            return step;
        }
        public <V> Filter<T, D> get(Getter<D, V> field, Consumer<Filter<T, V>> callback) {
            new Filter<>(path.get(field), group).collect(callback);
            populated = true;
            return this;
        }
        private Filter<T, D> test(ColumnDialect.Predicate<T> condition) {
            group.and(condition);
            populated = true;
            return this;
        }
        public Filter<T, D> exists(Getter<D, ?> field) { return test(path.get(field).exists()); }
        public Filter<T, D> missing(Getter<D, ?> field) { return test(path.get(field).missing()); }
        public Filter<T, D> isJsonNull(Getter<D, ?> field) { return test(path.get(field).isJsonNull()); }
        public <E> Filter<T, D> contains(Getter<D, List<E>> field, E item) { return test(path.contains(field, item)); }

        public final class Comparison<V> {
            private final JsonDocument<T, V> field;
            private Comparison(JsonDocument<T, V> field) { this.field = field; }
            private Filter<T, D> compare(Consumer<Where<T, Where.Group<T>>.Step<V>> comparison) {
                if (pending != this) throw new IllegalStateException("Comparison already completed");
                comparison.accept(group.where(field));
                pending = null;
                populated = true;
                return Filter.this;
            }
            public Filter<T, D> eq(V value) { return compare(s -> s.eq(value)); }
            public Filter<T, D> ne(V value) { return compare(s -> s.ne(value)); }
            public Filter<T, D> gt(V value) { return compare(s -> s.gt(value)); }
            public Filter<T, D> ge(V value) { return compare(s -> s.ge(value)); }
            public Filter<T, D> lt(V value) { return compare(s -> s.lt(value)); }
            public Filter<T, D> le(V value) { return compare(s -> s.le(value)); }
            public Filter<T, D> between(V min, V max) { return compare(s -> s.between(min, max)); }
        }
    }
}
