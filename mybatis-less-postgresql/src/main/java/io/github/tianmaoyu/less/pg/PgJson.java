package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.*;
import java.lang.reflect.*;
import java.math.*;
import java.util.*;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.type.JdbcType;

/** JSONB renderer for PgMapper. Jackson is loaded only when using the default JSON codec. */
public final class PgJson implements ColumnDialect {
    public static final PgJson DEFAULT = new PgJson();
    private final JsonCodec custom;

    /** Render per-column projections so reserved words and mixed-case aliases stay quoted. */
    @Override public boolean unquotedProjection() { return false; }
    @Override public String table(String name) { return PgDialect.tableName(name); }
    @Override public String column(String name) { return PgDialect.quote(name); }
    private PgJson() { custom = null; }
    public PgJson(JsonCodec codec) { custom = Objects.requireNonNull(codec); }
    private static class Defaults {
        static final JsonCodec CODEC = new JacksonCodec(new com.fasterxml.jackson.databind.ObjectMapper()
                .disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES));
    }
    JsonCodec codec() { return custom == null ? Defaults.CODEC : custom; }

    public static <T, V> JsonPath<T, V> json(Getter<T, V> column) { return new JsonPath<>(column); }

    public static <T, V> JsonPath<T, V> jsonb(Getter<T, V> column) { return json(column); }
    @Override public <T, V> JsonPath<T, V> document(Getter<T, V> field) { return json(field); }

    @Override public <T, E> ArrayField<T, E> array(Getter<T, E[]> field) {
        return new PgArrays.Field<>(field);
    }

    /** Call during configuration, before opening sessions. Do not register broad types such as Map or Object. */
    public void register(Configuration configuration, Class<?>... entities) {
        for (Class<?> entity : entities) {
            for (Class<?> c = entity; c != Object.class; c = c.getSuperclass()) {
                for (Field field : c.getDeclaredFields()) {
                    if (field.isAnnotationPresent(Jsonb.class)) registerType(configuration, field.getType());
                }
            }
        }
    }

    private <V> void registerType(Configuration configuration, Class<V> type) {
        var registry = configuration.getTypeHandlerRegistry();
        if (type.isPrimitive() || type.isInterface() || type.isArray() || type == Object.class
                || type.getTypeParameters().length != 0 || type.getName().startsWith("java."))
            throw new IllegalArgumentException("@Jsonb needs a dedicated document class: " + type);
        var existing = registry.getTypeHandler(type, JdbcType.OTHER);
        if (existing instanceof JsonbTypeHandler<?> handler && handler.uses(codec())) return;
        if (existing != null) throw new IllegalArgumentException("Type handler already registered for " + type);
        registry.register(type, JdbcType.OTHER, new JsonbTypeHandler<>(type, codec()));
    }

    @Override public String parameter(Column column, Object value) {
        return column.field().isAnnotationPresent(Jsonb.class) ? jsonValue(column, value) : column.parameter(value);
    }
    String jsonValue(Column column, Object value) {
        return "CAST(" + column.parameter(value == null ? null : codec().encode(value)) + " AS jsonb)";
    }

    private static final Map<Class<?>, String> SCALARS = Map.ofEntries(
            Map.entry(String.class, "text"), Map.entry(Integer.class, "integer"), Map.entry(Long.class, "bigint"),
            Map.entry(Short.class, "smallint"), Map.entry(Byte.class, "smallint"), Map.entry(BigDecimal.class, "numeric"),
            Map.entry(BigInteger.class, "numeric"), Map.entry(Boolean.class, "boolean"),
            Map.entry(Double.class, "double precision"), Map.entry(Float.class, "real"));

    private static JsonPath<?, ?> checked(Column column, Path<?, ?> path) {
        if (!(path instanceof JsonPath<?, ?> p) || !column.field().isAnnotationPresent(Jsonb.class))
            throw new IllegalArgumentException("Expected a path on an @Jsonb field");
        return p;
    }

    private List<String> keys(Column column, JsonPath<?, ?> path) {
        List<String> keys = new ArrayList<>();
        Class<?> owner = column.field().getType();
        for (Object part : path.parts) {
            if (part instanceof Method method) {
                keys.add(codec().property(owner, method));
                owner = method.getReturnType();
                if (List.class.isAssignableFrom(owner) && method.getGenericReturnType() instanceof ParameterizedType p
                        && p.getActualTypeArguments()[0] instanceof Class<?> element) owner = element;
            } else keys.add(part.toString());
        }
        return keys;
    }

    static String pathSql(Column column, List<String> keys) {
        StringJoiner path = new StringJoiner(", ", "ARRAY[", "]::text[]");
        for (String key : keys) path.add(column.parameter(key));
        return path.toString();
    }
    static String jsonAt(Column column, List<String> keys) {
        String col = PgDialect.quote(column.name());
        return keys.isEmpty() ? col : "(" + col + " #> " + pathSql(column, keys) + ")";
    }
    private static Class<?> boxed(JsonPath<?, ?> path) {
        return java.lang.invoke.MethodType.methodType(path.type).wrap().returnType();
    }
    private static void validate(JsonPath<?, ?> path, Object value) {
        if (!boxed(path).isInstance(value)) throw new IllegalArgumentException("Expected " + path.type);
    }
    static String numericType(JsonPath<?, ?> path, Object amount) {
        validate(path, amount);
        Class<?> type = boxed(path);
        if (type == Byte.class || type == Short.class || !Number.class.isAssignableFrom(type)
                || !SCALARS.containsKey(type))
            throw new IllegalArgumentException("Use Integer, Long, BigDecimal, BigInteger, Float or Double");
        return SCALARS.get(type);
    }

    private JsonArraySql arraySql(Column column, Path<?, ?> path) {
        if (!(checked(column, path) instanceof JsonPath.ArrayPath<?, ?> array))
            throw new IllegalArgumentException("Expected JSON array");
        return new JsonArraySql(this, column, array, jsonAt(column, keys(column, array)));
    }

    @Override public String project(Column column, Path<?, ?> path) {
        var p = checked(column, path);
        if (p.type == List.class && !(p instanceof JsonPath.ArrayPath<?, ?>))
            throw new IllegalArgumentException("Use an array getter for list projection");
        return "CAST(" + jsonAt(column, keys(column, p)) + " AS text)";
    }

    @Override @SuppressWarnings("unchecked")
    public <V> V decode(Path<?, V> path, String value) {
        if ("null".equals(value)) return null;
        if (path instanceof JsonPath.ArrayPath<?, ?> array) return (V) codec().decodeList(value, array.elementType());
        return (V) codec().decode(value, boxed((JsonPath<?, ?>) path));
    }

    @Override public String read(Column column, Path<?, ?> path) {
        if (path instanceof ArrayField.Size<?> length && length.path() instanceof PgArrays.Field<?, ?>)
            return new PgArrays(column).size();
        if (path instanceof ArrayField.Size<?> size) return arraySql(column, size.path()).size();
        var p = checked(column, path);
        var keys = keys(column, p);
        String cast = SCALARS.get(boxed(p));
        if (cast == null) return jsonAt(column, keys);
        String text = "(" + PgDialect.quote(column.name()) + " #>> " + pathSql(column, keys) + ")";
        return cast.equals("text") ? text : "CAST(" + text + " AS " + cast + ")";
    }

    @Override public String argument(Column column, Path<?, ?> path, Object value) {
        if (path instanceof ArrayField.Size<?>) {
            if (!(value instanceof Integer)) throw new IllegalArgumentException("Expected integer array size");
            return column.parameter(value);
        }
        var p = checked(column, path);
        validate(p, value);
        return SCALARS.containsKey(boxed(p)) ? column.parameter(value) : jsonValue(column, value);
    }

    @Override public String test(Column column, Predicate<?> predicate) {
        if (predicate instanceof ArrayField.Test<?> test && test.path() instanceof PgArrays.Field<?, ?>)
            return new PgArrays(column).test(test);
        if (predicate instanceof ArrayField.Test<?> array) return arraySql(column, array.path()).test(array);
        if (!(predicate instanceof JsonPath.Test<?> test)) throw new IllegalArgumentException("Unknown JSON condition");
        var path = checked(column, test.path());
        String expr = jsonAt(column, keys(column, path));
        return switch (test.op()) {
            case EXISTS -> expr + " IS NOT NULL";
            case MISSING -> expr + " IS NULL";
            case JSON_NULL -> expr + " = 'null'::jsonb";
            case HAS_KEY -> {
                String key;
                if (test.value() instanceof Getter<?, ?> getter) {
                    Method method = Getter.method(getter);
                    if (!method.getDeclaringClass().isAssignableFrom(path.type))
                        throw new IllegalArgumentException("Key getter " + method + " does not belong to " + path.type);
                    key = codec().property(path.type, method);
                } else key = test.value().toString();
                // pgjdbc turns "??" into the literal jsonb ? operator and leaves the bind marker alone.
                yield "(" + expr + " ?? CAST(" + column.parameter(key) + " AS text))";
            }
            case CONTAINS_DOC -> "(" + expr + " @> " + jsonValue(column, test.value()) + ")";
        };
    }

    @Override public Patch patch(Column column, List<Change> changes) {
        if (!changes.isEmpty() && changes.get(0).path() instanceof PgArrays.Field<?, ?>)
            return new PgArrays(column).patch(changes);
        var patch = new JsonPatch(column, this);
        for (Change change : changes) {
            var p = checked(column, change.path());
            if (!(change.value() instanceof JsonPath.Edit<?> || change.value() instanceof ArrayField.Edit<?>)) validate(p, change.value());
            patch.apply(p, keys(column, p), change.value());
        }
        return patch.result();
    }
}
