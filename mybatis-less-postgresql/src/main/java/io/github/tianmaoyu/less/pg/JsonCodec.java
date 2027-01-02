package io.github.tianmaoyu.less.pg;

import java.lang.reflect.Method;

/** Use the same codec for the stored document and its path names and values. */
public interface JsonCodec {
    String encode(Object value);
    <V> V decode(String json, Class<V> type);
    @SuppressWarnings("unchecked")
    default <E> java.util.List<E> decodeList(String json, Class<E> element) {
        Class<E[]> array = (Class<E[]>) java.lang.reflect.Array.newInstance(element, 0).getClass();
        return java.util.Arrays.asList(decode(json, array));
    }
    String property(Class<?> owner, Method getter);
}
