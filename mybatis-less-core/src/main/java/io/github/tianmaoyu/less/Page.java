package io.github.tianmaoyu.less;

import java.util.List;

public record Page<T>(int number, int size, long total, List<T> records) {
    public Page { records = List.copyOf(records); }
}
