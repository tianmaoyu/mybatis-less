package io.github.tianmaoyu.less.pg;

import java.lang.reflect.Method;
import java.util.*;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * Jackson 3 (tools.jackson, e.g. Spring Boot 4) codec. Optional dependency: only loaded when used.
 * Property cache is local to this ObjectMapper, including its mix-ins and naming strategy.
 */
public final class Jackson3Codec implements JsonCodec {
    private final ObjectMapper mapper;
    private final ClassValue<Map<Method, String>> properties = new ClassValue<>() {
        @Override protected Map<Method, String> computeValue(Class<?> owner) {
            var names = new HashMap<Method, String>();
            var config = mapper.serializationConfig();
            var introspector = config.classIntrospectorInstance().forOperation(config);
            var type = mapper.constructType(owner);
            var bean = introspector.introspectForSerialization(type, introspector.introspectClassAnnotations(type));
            for (var p : bean.findProperties()) {
                if (p.getGetter() != null) names.put(p.getGetter().getAnnotated(), p.getName());
            }
            return Map.copyOf(names);
        }
    };

    public Jackson3Codec(ObjectMapper mapper) { this.mapper = Objects.requireNonNull(mapper); }

    @Override public String encode(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (JacksonException e) { throw new IllegalArgumentException("Cannot serialize JSON", e); }
    }

    @Override public <V> V decode(String json, Class<V> type) {
        try { return mapper.readValue(json, type); }
        catch (JacksonException e) { throw new IllegalArgumentException("Cannot read JSON as " + type, e); }
    }

    @Override public String property(Class<?> owner, Method getter) {
        String name = properties.get(owner).get(getter);
        if (name == null) throw new IllegalArgumentException("Not a serialized JSON property: " + getter);
        return name;
    }
}
