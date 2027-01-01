package io.github.tianmaoyu.less;

import java.util.List;

public record CursorPage<T, K>(List<T> records, K nextCursor, boolean hasNext) {
    public CursorPage { records = List.copyOf(records); }
}
