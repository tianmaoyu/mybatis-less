package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.*;
import java.lang.invoke.SerializedLambda;
import java.lang.reflect.*;
import java.util.*;

/** Immutable getter path. SQL names are resolved later with the mapper's codec. */
public sealed class JsonPath<T, V> implements JsonDocument<T, V> permits JsonPath.ArrayPath {
    @FunctionalInterface public interface ListGetter<A, E> extends Getter<A, List<E>> {}
    enum Op { NULL, DELETE, MERGE, INCREMENT, DECREMENT }
    record Edit<V>(Op op, Object value) implements ColumnDialect.Edit<V> {}
    enum Check { EXISTS, MISSING, JSON_NULL }
    record Test<T>(JsonPath<T, ?> path, Check op, Object value) implements ColumnDialect.Predicate<T> {}

    private final Getter<T, ?> root;
    final List<Object> parts;
    final Class<?> type;

    JsonPath(Getter<T, V> root) {
        this.root = root;
        this.parts = List.of();
        this.type = getter(root).getReturnType();
    }

    private JsonPath(JsonPath<T, ?> parent, Object part, Class<?> type) {
        this.root = parent.root;
        var steps = new ArrayList<>(parent.parts);
        steps.add(part);
        this.parts = List.copyOf(steps);
        this.type = type;
    }

    @Override public Getter<T, ?> root() { return root; }

    private static final ClassValue<java.util.concurrent.atomic.AtomicReference<Method>> METHODS = new ClassValue<>() {
        @Override protected java.util.concurrent.atomic.AtomicReference<Method> computeValue(Class<?> type) {
            return new java.util.concurrent.atomic.AtomicReference<>();
        }
    };

    private static Method getter(Getter<?, ?> ref) {
        var slot = METHODS.get(ref.getClass());
        Method cached = slot.get();
        if (cached != null) return cached;
        Method resolved = resolve(ref);
        slot.set(resolved);
        return resolved;
    }

    private static Method resolve(Getter<?, ?> ref) {
        try {
            Method replace = ref.getClass().getDeclaredMethod("writeReplace");
            replace.setAccessible(true);
            SerializedLambda lambda = (SerializedLambda) replace.invoke(ref);
            if (lambda.getCapturedArgCount() != 0) throw new IllegalArgumentException("Use a getter reference");
            Class<?> owner = Class.forName(lambda.getImplClass().replace('/', '.'), false, ref.getClass().getClassLoader());
            Method m = owner.getMethod(lambda.getImplMethodName());
            if (!Modifier.isStatic(m.getModifiers()) && m.getReturnType() != void.class) return m;
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("Use a public getter reference", e);
        }
        throw new IllegalArgumentException("Use a public getter reference");
    }

    private Method child(Getter<V, ?> ref) {
        Method m = getter(ref);
        if (!m.getDeclaringClass().isAssignableFrom(type)) throw new IllegalArgumentException("Mismatched getter " + m);
        return m;
    }

    public <R> JsonPath<T, R> get(Getter<V, R> ref) {
        var m = child(ref);
        return new JsonPath<>(this, m, m.getReturnType());
    }
    public <E> ArrayPath<T, E> get(ListGetter<V, E> ref) { return new ArrayPath<>(this, child(ref)); }
    public <A, R> JsonPath<T, R> get(Getter<V, A> a, Getter<A, R> b) { return get(a).get(b); }
    public <A, B, R> JsonPath<T, R> get(Getter<V, A> a, Getter<A, B> b, Getter<B, R> c) {
        return get(a).get(b).get(c);
    }

    public ColumnDialect.Predicate<T> exists() { return new Test<>(this, Check.EXISTS, null); }
    public ColumnDialect.Predicate<T> missing() { return new Test<>(this, Check.MISSING, null); }
    public ColumnDialect.Predicate<T> isJsonNull() { return new Test<>(this, Check.JSON_NULL, null); }
    public ColumnDialect.Edit<V> jsonNull() { return new Edit<>(Op.NULL, null); }
    public ColumnDialect.Edit<V> delete() { return new Edit<>(Op.DELETE, null); }
    public ColumnDialect.Edit<V> merge(V object) { return new Edit<>(Op.MERGE, Objects.requireNonNull(object)); }

    @Override public Operation<T> setNull(Getter<V, ?> field) {
        var path = get(field);
        return new Operation<>(path, path.jsonNull());
    }
    @Override public Operation<T> delete(Getter<V, ?> field) {
        var path = get(field);
        return new Operation<>(path, path.delete());
    }
    @Override public <R> Operation<T> merge(Getter<V, R> field, R object) {
        var path = get(field);
        return new Operation<>(path, path.merge(object));
    }
    @Override public <E> ArrayPath<T, E> array(Getter<V, List<E>> field) {
        return new ArrayPath<>(this, child(field));
    }
    @Override public <N extends Number> Operation<T> increment(Getter<V, N> field, N amount) {
        return new Operation<>(get(field), new Edit<>(Op.INCREMENT, Objects.requireNonNull(amount)));
    }
    @Override public <N extends Number> Operation<T> decrement(Getter<V, N> field, N amount) {
        return new Operation<>(get(field), new Edit<>(Op.DECREMENT, Objects.requireNonNull(amount)));
    }

    public static final class ArrayPath<T, E> extends JsonPath<T, List<E>> implements ArrayField.ObjectsPath<T, E> {
        private final Class<?> element;
        Class<?> elementType() { return element; }
        private ArrayPath(JsonPath<T, ?> parent, Method getter) {
            super(parent, getter, getter.getReturnType());
            if (!(getter.getGenericReturnType() instanceof ParameterizedType p)
                    || !(p.getActualTypeArguments()[0] instanceof Class<?> e))
                throw new IllegalArgumentException("Use List<Element> with a concrete element class");
            element = e;
        }
        public JsonPath<T, E> at(int index) {
            if (index < 0) throw new IllegalArgumentException("Negative array index");
            return new JsonPath<>(this, index, element);
        }
        @Override public ArrayPath<T, E> path() { return this; }
        String property(JsonCodec codec, Getter<?, ?> ref, Object value) {
            Method method = getter(ref);
            if (!method.getDeclaringClass().isAssignableFrom(element))
                throw new IllegalArgumentException("Getter does not belong to array element " + element);
            var type = java.lang.invoke.MethodType.methodType(method.getReturnType()).wrap().returnType();
            if (!type.isInstance(value)) throw new IllegalArgumentException("Expected " + type);
            return codec.property(element, method);
        }
    }
}
