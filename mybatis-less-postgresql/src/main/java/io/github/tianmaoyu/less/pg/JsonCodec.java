package io.github.tianmaoyu.less.pg;

import java.lang.reflect.Method;

/** Use the same codec for the stored document and its path names and values. */
public interface JsonCodec {
    String encode(Object value);
    <V> V decode(String json, Class<V> type);
    String property(Class<?> owner, Method getter);
}
