package io.github.tianmaoyu.less;

public final class Delete<T> extends Where<T, Delete<T>> {
    private final LessMapper<T, ?> mapper;
    Delete(LessMapper<T, ?> mapper) { super(Model.of(mapper)); this.mapper = mapper; }

    public int execute() {
        Sql.Bind b = new Sql.Bind();
        return mapper.lessDelete(b.finish("DELETE FROM " + model.table + filter(b, true)));
    }
}
