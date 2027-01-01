package io.github.tianmaoyu.less;

import java.util.*;

/** Each row supplies its own values for precisely the selected columns, including nulls. */
public final class BatchUpdate<T> {
    private final LessMapper<T, ?> mapper;
    private final Model model;
    private final List<T> rows;
    private final Set<Model.Col> columns = new LinkedHashSet<>();

    BatchUpdate(LessMapper<T, ?> mapper, List<T> rows) {
        this.mapper = mapper;
        this.model = Model.of(mapper);
        this.rows = rows;
    }

    @SafeVarargs
    public final BatchUpdate<T> columns(Getter<T, ?>... getters) {
        for (var getter : getters) {
            var col = model.column(getter);
            if (col == model.id || !columns.add(col))
                throw new IllegalArgumentException("Cannot update key or duplicate column: " + col.name());
        }
        return this;
    }

    public long execute() {
        if (rows.isEmpty()) return 0;
        if (columns.isEmpty()) throw new IllegalStateException("Select columns to update");
        Batches.validate(model, rows, false);
        var fill = mapper.fillRules().snapshot(model);
        columns.forEach(fill::checkEditable);
        var extra = fill.updateValues();
        return Batches.chunks(mapper, rows, columns.size() * 2 + 1, extra.size(), chunk -> {
            Sql.Bind b = new Sql.Bind();
            StringJoiner set = new StringJoiner(", ");
            for (var col : columns) {
                StringBuilder expr = new StringBuilder(col.name()).append(" = CASE ").append(model.id.name());
                for (T row : chunk) {
                    expr.append(" WHEN ").append(b.add(model.id.read(row)))
                        .append(" THEN ").append(b.add(col.read(row)));
                }
                set.add(expr.append(" ELSE ").append(col.name()).append(" END").toString());
            }
            extra.forEach((col, val) -> set.add(col.name() + " = " + b.add(val)));
            var ids = chunk.stream().map(model.id::read).toList();
            return mapper.lessUpdate(b.finish("UPDATE " + model.table + " SET " + set
                    + " WHERE " + b.in(model.id, ids)));
        });
    }
}
