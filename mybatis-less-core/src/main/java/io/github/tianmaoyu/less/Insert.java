package io.github.tianmaoyu.less;

import java.util.*;
import java.util.stream.Collectors;

/** Single or multi-row INSERT with optional column selection. */
public class Insert<T> {
    final LessMapper<T, ?> mapper;
    final Model model;
    private final ColumnDialect dialect;
    private final Set<Model.Col> selected = new LinkedHashSet<>();
    private List<T> rows;

    protected Insert(LessMapper<T, ?> mapper, Getter<T, ?>[] fields) {
        this.mapper = mapper;
        model = Model.of(mapper);
        dialect = mapper.columnDialect();
        for (var field : fields) {
            var c = model.column(field);
            if (c.readOnly() || (model.generated && c == model.id) || !selected.add(c))
                throw new IllegalArgumentException("Cannot insert column: " + c.name());
        }
    }

    public Insert<T> values(T row) { return values(List.of(row)); }
    public Insert<T> values(List<T> input) { rows = List.copyOf(input); return this; }

    /** Extension hook. Column names and update metadata stay validated by the core. */
    protected final class InsertContext {
        private final List<Model.Col> columns;
        private final FillRules.Snapshot fill;
        private final Sql.Bind bind;
        private InsertContext(List<Model.Col> columns, FillRules.Snapshot fill, Sql.Bind bind) {
            this.columns = columns;
            this.fill = fill;
            this.bind = bind;
        }
        public String column(Getter<T, ?> field, boolean forUpdate) {
            var c = model.column(field);
            if (!columns.contains(c)) throw new IllegalArgumentException("Missing insert column: " + c.name());
            if (forUpdate) {
                if (c == model.id) throw new IllegalArgumentException("Cannot modify a primary key");
                fill.checkEditable(c);
            }
            return c.name();
        }
        public Map<String, String> updateBindings() {
            Map<String, String> result = new LinkedHashMap<>();
            fill.updateValues().forEach((col, value) -> result.put(col.name(), dialect.parameter(bind.column(col), value)));
            return result;
        }
        public String projection() { return model.projection; }
    }

    protected String suffix(InsertContext context, boolean returning) { return ""; }

    protected final long run(boolean returning, java.util.function.ToIntFunction<Sql> sink) {
        if (rows == null) throw new IllegalStateException("Missing VALUES");
        if (rows.isEmpty()) return 0;
        Batches.validate(model, rows, true);
        var fill = mapper.fillRules().snapshot(model);
        var cols = model.columns.stream().filter(c -> c != model.id || !model.generated)
                .filter(fill::insertable)
                .filter(c -> selected.isEmpty() || selected.contains(c) || fill.managed(c)).toList();
        if (cols.isEmpty() || (!model.generated && !cols.contains(model.id)))
            throw new IllegalArgumentException("Select insertable columns including the assigned primary key");
        String names = cols.stream().map(Model.Col::name).collect(Collectors.joining(", "));
        fill.prepareInsert(rows);
        Sql.Bind fixed = new Sql.Bind();
        String tail = suffix(new InsertContext(cols, fill, fixed), returning);
        return Batches.chunks(mapper, rows, cols.size(), fixed.size(), chunk -> {
            Sql.Bind b = fixed.copy();
            StringJoiner values = new StringJoiner(", ");
            for (T row : chunk) {
                StringJoiner tuple = new StringJoiner(", ", "(", ")");
                for (Model.Col col : cols) {
                    Object value = fill.insertValue(col, row);
                    tuple.add(value == null && col.defaultIfNull() ? "DEFAULT" : dialect.parameter(b.column(col), value));
                }
                values.add(tuple.toString());
            }
            return sink.applyAsInt(b.finish("INSERT INTO " + model.table + " (" + names + ") VALUES " + values + tail));
        });
    }

    public long execute() { return run(false, mapper::lessInsert); }
    public List<SqlPreview> preview() {
        var result = new ArrayList<SqlPreview>();
        run(false, sql -> { result.add(SqlPreview.of(sql)); return 0; });
        return List.copyOf(result);
    }
}
