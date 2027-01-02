package io.github.tianmaoyu.less;

import java.util.*;
import java.util.function.Consumer;

/** One or more AND predicates evaluated against a single JSON object in an array. */
public abstract sealed class ElementCriteria<E, S extends ElementCriteria<E, S>> {
    public enum Operator { EQ, NE, GT, GE, LT, LE }
    public record Condition(Getter<?, ?> field, Operator operator, Object value) {}
    public record Assignment(Getter<?, ?> field, Object value) {}
    public record Plan(List<Condition> conditions, List<Assignment> assignments) {}

    private final List<Condition> conditions = new ArrayList<>();
    private Comparison<?> pending;
    abstract S self();

    public final <V> Comparison<V> get(Getter<E, V> field) {
        if (pending != null) throw new IllegalArgumentException("Missing array element comparison");
        var step = new Comparison<>(Objects.requireNonNull(field));
        pending = step;
        return step;
    }
    public final <V> Comparison<V> where(Getter<E, V> field) { return get(field); }
    public final <V> Comparison<V> and(Getter<E, V> field) { return get(field); }

    public final class Comparison<V> {
        private final Getter<E, V> field;
        private Comparison(Getter<E, V> field) { this.field = field; }
        private S compare(Operator op, V value) {
            if (pending != this) throw new IllegalStateException("Comparison already completed");
            conditions.add(new Condition(field, op, Objects.requireNonNull(value)));
            pending = null;
            return self();
        }
        public S eq(V v) { return compare(Operator.EQ, v); }
        public S ne(V v) { return compare(Operator.NE, v); }
        public S gt(V v) { return compare(Operator.GT, v); }
        public S ge(V v) { return compare(Operator.GE, v); }
        public S lt(V v) { return compare(Operator.LT, v); }
        public S le(V v) { return compare(Operator.LE, v); }
    }

    public static final class Match<E> extends ElementCriteria<E, Match<E>> {
        @Override Match<E> self() { return this; }
    }
    public static final class Update<E> extends ElementCriteria<E, Update<E>> {
        private final List<Assignment> assignments = new ArrayList<>();
        @Override Update<E> self() { return this; }
        public <V> Update<E> set(Getter<E, V> field, V value) {
            assignments.add(new Assignment(Objects.requireNonNull(field), Objects.requireNonNull(value)));
            return this;
        }
    }

    final Plan plan(List<Assignment> assignments) {
        if (pending != null || conditions.isEmpty()) throw new IllegalArgumentException("Missing array element condition");
        return new Plan(List.copyOf(conditions), List.copyOf(assignments));
    }
    static <E> Plan match(Consumer<Match<E>> callback) {
        var builder = new Match<E>();
        callback.accept(builder);
        return builder.plan(List.of());
    }
    static <E> Plan update(Consumer<Update<E>> callback) {
        var builder = new Update<E>();
        callback.accept(builder);
        if (builder.assignments.isEmpty()) throw new IllegalArgumentException("Missing array element assignment");
        return builder.plan(builder.assignments);
    }
}
