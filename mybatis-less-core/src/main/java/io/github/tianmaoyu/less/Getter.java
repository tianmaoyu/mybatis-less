package io.github.tianmaoyu.less;

import java.io.Serializable;
import java.lang.invoke.SerializedLambda;
import java.lang.reflect.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

@FunctionalInterface
public interface Getter<T, V> extends Function<T, V>, Serializable {
    /** Resolve an unbound accessor once per lambda class. Column validation remains model-specific. */
    static Method method(Getter<?, ?> ref) { return Accessors.getter(ref); }
}

final class Accessors {
    private Accessors() {}
    private static final ClassValue<AtomicReference<Method>> METHODS = new ClassValue<>() {
        @Override protected AtomicReference<Method> computeValue(Class<?> type) {
            return new AtomicReference<>();
        }
    };

    static Method getter(Getter<?, ?> ref) {
        var slot = METHODS.get(ref.getClass());
        Method cached = slot.get();
        if (cached != null) return cached;
        Method resolved = resolve(ref);
        slot.set(resolved);
        return resolved;
    }

    private static Method resolve(Getter<?, ?> ref) {
        if (!ref.getClass().isSynthetic()) throw new IllegalArgumentException("Use a method reference");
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
}
