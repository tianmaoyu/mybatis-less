package io.github.tianmaoyu.less.pg;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Method;
import java.util.*;

/** Property cache is local to this ObjectMapper, including its mix-ins and naming strategy. */
public final class JacksonCodec implements JsonCodec {
    private final ObjectMapper mapper;
    private final ClassValue<Map<Method, String>> properties = new ClassValue<>() {
        @Override protected Map<Method, String> computeValue(Class<?> owner) {
            var names = new HashMap<Method, String>();
            var bean = mapper.getSerializationConfig().introspect(mapper.constructType(owner));
            for (var p : bean.findProperties()) {
                if (p.getGetter() != null) names.put(p.getGetter().getAnnotated(), p.getName());
            }
            return Map.copyOf(names);
        }
    };

    public JacksonCodec(ObjectMapper mapper) { this.mapper = Objects.requireNonNull(mapper); }

    @Override public String encode(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("Cannot serialize JSON", e); }
    }

    @Override public <V> V decode(String json, Class<V> type) {
        try { return mapper.readValue(json, type); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("Cannot read JSON as " + type, e); }
    }

    @Override public String property(Class<?> owner, Method getter) {
        String name = properties.get(owner).get(getter);
        if (name == null) throw new IllegalArgumentException("Not a serialized JSON property: " + getter);
        return name;
    }
}
