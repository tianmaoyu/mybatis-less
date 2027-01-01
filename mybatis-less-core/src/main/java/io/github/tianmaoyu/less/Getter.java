package io.github.tianmaoyu.less;

import java.io.Serializable;
import java.util.function.Function;

@FunctionalInterface
public interface Getter<T, V> extends Function<T, V>, Serializable {}
