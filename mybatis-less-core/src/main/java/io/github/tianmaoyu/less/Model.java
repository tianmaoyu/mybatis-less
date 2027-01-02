package io.github.tianmaoyu.less;

import java.beans.Introspector;
import java.lang.invoke.MethodType;
import java.lang.invoke.SerializedLambda;
import java.lang.reflect.*;
import java.util.*;
import java.util.stream.Collectors;
import org.apache.ibatis.reflection.TypeParameterResolver;

final class Model {
    record Col(Field field, String name, boolean readOnly, boolean defaultIfNull) {
        Object read(Object entity) {
            try { return field.get(entity); }
            catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        }
        Class<?> type() { return MethodType.methodType(field.getType()).wrap().returnType(); }
        void requireSameType(Col other) {
            if (type() != other.type()) throw new IllegalArgumentException("Mismatched columns " + name + " and " + other.name);
        }
        void check(Object value) {
            Class<?> type = type();
            if (value != null && !type.isInstance(value))
                throw new IllegalArgumentException(name + " expects " + type.getName());
        }
        String select(ColumnDialect dialect) { return dialect.column(name) + " AS " + dialect.column(field.getName()); }
    }

    private static final ClassValue<Model> MODELS = new ClassValue<>() {
        @Override protected Model computeValue(Class<?> mapper) {
            try {
                Method rows = LessMapper.class.getMethod("lessRows", Sql.class);
                Type type = TypeParameterResolver.resolveReturnType(rows, mapper);
                if (type instanceof ParameterizedType list && list.getActualTypeArguments()[0] instanceof Class<?> entity
                        && entity != Object.class) return new Model(entity);
                throw new IllegalArgumentException("Specify LessMapper<Entity, ID> on " + mapper);
            } catch (NoSuchMethodException e) { throw new IllegalStateException(e); }
        }
    };

    static Model of(LessMapper<?, ?> mapper) { return MODELS.get(mapper.getClass()); }

    final Class<?> entity;
    final String table;
    final List<Col> columns;
    final Col id;
    final boolean generated;
    private final Map<String, Col> properties = new LinkedHashMap<>();

    private final String plainProjection;
    String projection(ColumnDialect dialect) {
        if (dialect == ColumnDialect.STANDARD || dialect.unquotedProjection()) return plainProjection;
        return columns.stream().map(c -> c.select(dialect)).collect(Collectors.joining(", "));
    }

    static String identifier(String value) {
        if (!value.matches("[a-z_][a-z0-9_]*"))
            throw new IllegalArgumentException("Expected simple lower-case SQL name: " + value);
        return value;
    }

    private static String snake(String s) {
        return identifier(s.replaceAll("([A-Z]+)([A-Z][a-z])", "$1_$2")
                .replaceAll("([a-z0-9])([A-Z])", "$1_$2").toLowerCase(Locale.ROOT));
    }

    private Model(Class<?> entity) {
        this.entity = entity;
        Table t = entity.getAnnotation(Table.class);
        table = t == null ? snake(entity.getSimpleName())
                : (t.schema().isEmpty() ? "" : identifier(t.schema()) + ".") + identifier(t.value());
        Set<String> names = new HashSet<>();
        Col key = null;
        for (Class<?> c = entity; c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                int flags = f.getModifiers();
                if (Modifier.isStatic(flags) || Modifier.isTransient(flags) || f.isSynthetic()
                        || f.isAnnotationPresent(Ignore.class)) continue;
                if (!f.trySetAccessible() || !f.getName().matches("[A-Za-z_][A-Za-z0-9_]*"))
                    throw new IllegalArgumentException("Unsupported field " + f);
                Column a = f.getAnnotation(Column.class);
                String name = a == null || a.value().isEmpty() ? snake(f.getName()) : identifier(a.value());
                Col col = new Col(f, name, a != null && a.readOnly(), a != null && a.defaultIfNull());
                if (!names.add(name) || properties.put(f.getName(), col) != null)
                    throw new IllegalArgumentException("Duplicate column or property: " + f);
                if (f.isAnnotationPresent(Id.class)) {
                    if (key != null) throw new IllegalArgumentException("Multiple primary keys");
                    key = col;
                }
            }
        }
        id = key == null ? properties.get("id") : key;
        if (id == null || id.readOnly() || id.defaultIfNull())
            throw new IllegalArgumentException("Expected one id or @Id on " + entity);
        generated = id.field().isAnnotationPresent(Id.class) && id.field().getAnnotation(Id.class).generated();
        columns = List.copyOf(properties.values());
        plainProjection = columns.stream().map(c -> c.select(ColumnDialect.STANDARD)).collect(Collectors.joining(", "));
    }

    Object key(Object row, boolean insert) {
        if (!entity.isInstance(row)) throw new IllegalArgumentException("Expected " + entity);
        Object value = id.read(row);
        if (insert && generated) {
            if (value != null) throw new IllegalArgumentException("Generated key must be null");
        } else if (value == null) throw new IllegalArgumentException("Missing key: " + id.name());
        return value;
    }

    // Lambda classes are scoped to the calling class loader. Never hold an application instance.
    private final ClassValue<java.util.concurrent.atomic.AtomicReference<Col>> cache = new ClassValue<>() {
        @Override protected java.util.concurrent.atomic.AtomicReference<Col> computeValue(Class<?> type) {
            return new java.util.concurrent.atomic.AtomicReference<>();
        }
    };
    Col column(Getter<?, ?> getter) {
        var slot = cache.get(getter.getClass());
        Col cached = slot.get();
        if (cached != null) return cached;
        Col col = resolve(getter);
        slot.set(col);
        return col;
    }

    private Col resolve(Getter<?, ?> getter) {
        try {
            Method replace = getter.getClass().getDeclaredMethod("writeReplace");
            replace.setAccessible(true);
            SerializedLambda lambda = (SerializedLambda) replace.invoke(getter);
            String name = lambda.getImplMethodName();
            boolean bool = name.startsWith("is");
            if (lambda.getCapturedArgCount() == 0 && (bool || name.startsWith("get"))) {
                Col col = properties.get(Introspector.decapitalize(name.substring(bool ? 2 : 3)));
                Method method = entity.getMethod(name);
                if (col != null && !Modifier.isStatic(method.getModifiers())
                        && method.getReturnType() == col.field().getType()
                        && (!bool || method.getReturnType() == boolean.class || method.getReturnType() == Boolean.class)
                        && Class.forName(lambda.getImplClass().replace('/', '.'), false, entity.getClassLoader())
                                .isAssignableFrom(entity)) return col;
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("Expected an entity getter reference", e);
        }
        throw new IllegalArgumentException("Use Entity::getProperty for a mapped field");
    }
}
