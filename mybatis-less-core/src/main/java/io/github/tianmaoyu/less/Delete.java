package io.github.tianmaoyu.less;

public final class Delete<T> extends Write<T, Delete<T>> {
    private final LessMapper<T, ?> mapper;
    Delete(LessMapper<T, ?> mapper) { super(mapper); this.mapper = mapper; }

    public int execute() { return mapper.lessDelete(build()); }
    @Override Sql build() {
        Sql.Bind b = new Sql.Bind();
        return b.finish("DELETE FROM " + dialect.table(model.table) + writeFilter(b, ""));
    }
}
