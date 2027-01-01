package io.github.tianmaoyu.less;

import java.util.List;

public record Slice<T>(int number, int size, boolean hasNext, List<T> records) {
    public Slice { records = List.copyOf(records); }
}
