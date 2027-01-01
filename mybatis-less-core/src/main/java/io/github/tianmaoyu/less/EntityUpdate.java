package io.github.tianmaoyu.less;

/** The SET step for update(entities). */
public final class EntityUpdate<T> {
    private final BatchUpdate<T> batch;
    EntityUpdate(BatchUpdate<T> batch) { this.batch = batch; }
    @SafeVarargs
    @SuppressWarnings("varargs")
    public final BatchUpdate<T> set(Getter<T, ?>... fields) { return batch.columns(fields); }
}
