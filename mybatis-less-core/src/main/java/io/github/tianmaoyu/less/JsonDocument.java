package io.github.tianmaoyu.less;

import java.util.*;
import java.util.function.Consumer;

/** A typed document path. The mapper dialect owns path resolution and SQL rendering. */
public interface JsonDocument<T, D> extends ColumnDialect.Path<T, D> {
    <V> JsonDocument<T, V> get(Getter<D, V> field);
    ColumnDialect.Predicate<T> exists();
    ColumnDialect.Predicate<T> missing();
    ColumnDialect.Predicate<T> isJsonNull();
    /** Test object key presence on this path (GIN-indexable at the root document). */
    ColumnDialect.Predicate<T> hasKey(Getter<D, ?> field);
    /** Key presence by an explicit JSON property name. */
    ColumnDialect.Predicate<T> hasKey(String key);
    /** JSONB @> containment on this document. */
    ColumnDialect.Predicate<T> containsDocument(D fragment);
    <E> ArrayField.ObjectsPath<T, E> array(Getter<D, List<E>> field);
    default <E> ColumnDialect.Path<T, Integer> size(Getter<D, List<E>> field) { return array(field).size(); }
    default <E> ColumnDialect.Predicate<T> isEmpty(Getter<D, List<E>> field) { return array(field).isEmpty(); }

    default <E> ColumnDialect.Predicate<T> contains(Getter<D, List<E>> field, E value) {
        return array(field).contains(value);
    }
    default <E> ColumnDialect.Predicate<T> containsAny(Getter<D, List<E>> field, Collection<? extends E> value) {
        return array(field).containsAny(value);
    }
    default <E> ColumnDialect.Predicate<T> containsAll(Getter<D, List<E>> field, Collection<? extends E> value) {
        return array(field).containsAll(value);
    }
    default <E> ColumnDialect.Predicate<T> anyMatch(Getter<D, List<E>> field, Consumer<ElementCriteria.Match<E>> value) {
        return array(field).anyMatch(value);
    }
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
    default <E> Operation<T> append(Getter<D, List<E>> field, E value) {
        var array = array(field);
        return new Operation<>(array.path(), array.append(value));
    }
    default <E> Operation<T> prepend(Getter<D, List<E>> field, E value) {
        var array = array(field);
        return new Operation<>(array.path(), array.prepend(value));
    }
    default <E> Operation<T> appendAll(Getter<D, List<E>> field, Collection<? extends E> value) {
        var array = array(field);
        return new Operation<>(array.path(), array.appendAll(value));
    }
    default <E> Operation<T> appendIfAbsent(Getter<D, List<E>> field, E value) {
        var array = array(field);
        return new Operation<>(array.path(), array.appendIfAbsent(value));
    }
    default <E> Operation<T> remove(Getter<D, List<E>> field, E value) {
        var array = array(field);
        return new Operation<>(array.path(), array.remove(value));
    }
    default <E> Operation<T> removeAt(Getter<D, List<E>> field, int value) {
        var array = array(field);
        return new Operation<>(array.path(), array.removeAt(value));
    }
    default <E> Operation<T> update(Getter<D, List<E>> field, Consumer<ElementCriteria.Update<E>> value) {
        var array = array(field);
        return new Operation<>(array.path(), array.update(value));
    }
    default <E> Operation<T> removeIf(Getter<D, List<E>> field, Consumer<ElementCriteria.Match<E>> value) {
        var array = array(field);
        return new Operation<>(array.path(), array.removeIf(value));
    }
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
        public <E> Editor<T, D> append(Getter<D, List<E>> field, E value) {
            return add(path.append(field, value));
        }
        public <E> Editor<T, D> prepend(Getter<D, List<E>> field, E value) {
            return add(path.prepend(field, value));
        }
        public <E> Editor<T, D> appendAll(Getter<D, List<E>> field, Collection<? extends E> value) {
            return add(path.appendAll(field, value));
        }
        public <E> Editor<T, D> appendIfAbsent(Getter<D, List<E>> field, E value) {
            return add(path.appendIfAbsent(field, value));
        }
        public <E> Editor<T, D> remove(Getter<D, List<E>> field, E value) {
            return add(path.remove(field, value));
        }
        public <E> Editor<T, D> removeAt(Getter<D, List<E>> field, int value) {
            return add(path.removeAt(field, value));
        }
        public <E> Editor<T, D> update(Getter<D, List<E>> field, Consumer<ElementCriteria.Update<E>> value) {
            return add(path.update(field, value));
        }
        public <E> Editor<T, D> removeIf(Getter<D, List<E>> field, Consumer<ElementCriteria.Match<E>> value) {
            return add(path.removeIf(field, value));
        }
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
            return compare(path.get(field));
        }
        public <E> Comparison<Integer> size(Getter<D, List<E>> field) { return compare(path.size(field)); }
        public <E> Filter<T, D> isEmpty(Getter<D, List<E>> field) { return test(path.isEmpty(field)); }
        private <V> Comparison<V> compare(ColumnDialect.Path<T, V> field) {
            if (pending != null) throw new IllegalStateException("Missing comparison");
            var step = new Comparison<>(field);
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
        public Filter<T, D> hasKey(Getter<D, ?> field) { return test(path.hasKey(field)); }
        public Filter<T, D> hasKey(String key) { return test(path.hasKey(key)); }
        public Filter<T, D> containsDocument(D fragment) { return test(path.containsDocument(fragment)); }
        public <E> Filter<T, D> contains(Getter<D, List<E>> field, E value) {
            return test(path.contains(field, value));
        }
        public <E> Filter<T, D> containsAny(Getter<D, List<E>> field, Collection<? extends E> value) {
            return test(path.containsAny(field, value));
        }
        public <E> Filter<T, D> containsAll(Getter<D, List<E>> field, Collection<? extends E> value) {
            return test(path.containsAll(field, value));
        }
        public <E> Filter<T, D> anyMatch(Getter<D, List<E>> field, Consumer<ElementCriteria.Match<E>> value) {
            return test(path.anyMatch(field, value));
        }
        public final class Comparison<V> {
            private final ColumnDialect.Path<T, V> field;
            private Comparison(ColumnDialect.Path<T, V> field) { this.field = field; }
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
