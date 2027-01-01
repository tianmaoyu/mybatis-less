package io.github.tianmaoyu.less;

public final class Delete<T> extends Where<T, Delete<T>> {
    private final LessMapper<T, ?> mapper;
    Delete(LessMapper<T, ?> mapper) { super(Model.of(mapper)); this.mapper = mapper; }

    public int execute() { return mapper.lessDelete(build()); }
    public SqlPreview preview() { return SqlPreview.of(build()); }
    private Sql build() {
        Sql.Bind b = new Sql.Bind();
        return b.finish("DELETE FROM " + model.table + filter(b, true));
    }
}
