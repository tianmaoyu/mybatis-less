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
        private String alias = "";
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
            return dialect.column(c.name());
        }
        /** Qualify references to the stored row, including fields omitted from INSERT. */
        public void alias(String name) { alias = " AS " + Model.identifier(name); }
        /** Dialect-rendered column name, also valid in qualified expressions such as table.column. */
        public String name(Getter<T, ?> field) { return dialect.column(model.column(field).name()); }
        public String parameter(Getter<T, ?> field, Object value) {
            var col = model.column(field);
            col.check(value);
            return dialect.parameter(bind.column(col), value);
        }
        public void requireValues(Getter<T, ?> field, java.util.function.Predicate<Object> valid) {
            var col = model.column(field);
            for (T row : rows) {
                if (!valid.test(fill.insertValue(col, row)))
                    throw new IllegalArgumentException("Invalid input for " + col.name());
            }
        }
        /** Validate known key tuples across chunks. NULL and database defaults are database-defined. */
        public void checkDistinct(List<Getter<T, ?>> fields) {
            if (rows.size() < 2) return;
            var keys = fields.stream().map(model::column).toList();
            Set<List<Object>> seen = new HashSet<>();
            outer: for (T row : rows) {
                List<Object> tuple = new ArrayList<>(keys.size());
                for (var col : keys) {
                    Object value = fill.insertValue(col, row);
                    if (value == null) continue outer;
                    tuple.add(value instanceof java.math.BigDecimal d ? d.stripTrailingZeros() : value);
                }
                if (!seen.add(tuple)) throw new IllegalArgumentException("Duplicate conflict key in input");
            }
        }
        public Map<String, String> updateBindings() {
            Map<String, String> result = new LinkedHashMap<>();
            fill.updateValues().forEach((col, value) ->
                    result.put(dialect.column(col.name()), dialect.parameter(bind.column(col), value)));
            return result;
        }
        public String projection() { return model.projection(dialect); }
    }

    protected SqlDialect.Unnest insertArrays() { return null; }

    protected String suffix(InsertContext context, boolean returning) { return ""; }

    /** Verify that the entity primary key is database-generated before running a key-returning insert. */
    protected final void requireGeneratedKey() {
        if (!model.generated) throw new IllegalArgumentException("Require @Id(generated = true) on the primary key");
    }

    /** Read the primary key from a database-returned entity (for INSERT ... RETURNING key writes). */
    protected final Object readGeneratedKey(T returned) { return model.id.read(returned); }

    /** Copy a JDBC-generated key into the entity's @Id field, converting common integer key types. */
    protected final void writeGeneratedKey(T row, Object value) {
        requireGeneratedKey();
        if (!(value instanceof Number number))
            throw new IllegalStateException("Expected a numeric generated key, got: " + value);
        long v;
        if (number instanceof java.math.BigInteger big) v = big.longValueExact();
        else if (number instanceof java.math.BigDecimal dec) v = dec.longValueExact();
        else v = number.longValue();
        Class<?> type = model.id.field().getType();
        Object converted;
        if (type == long.class || type == Long.class) converted = v;
        else if (type == int.class || type == Integer.class) converted = Math.toIntExact(v);
        else if (type == short.class || type == Short.class) {
            if (v < Short.MIN_VALUE || v > Short.MAX_VALUE) throw new IllegalArgumentException("Generated key out of short range");
            converted = (short) v;
        } else if (type == byte.class || type == Byte.class) {
            if (v < Byte.MIN_VALUE || v > Byte.MAX_VALUE) throw new IllegalArgumentException("Generated key out of byte range");
            converted = (byte) v;
        } else throw new IllegalArgumentException("Generated key must target an integer property: " + type.getName());
        try {
            model.id.field().set(row, converted);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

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
        String names = cols.stream().map(c -> dialect.column(c.name())).collect(Collectors.joining(", "));
        fill.prepareInsert(rows);
        Sql.Bind fixed = new Sql.Bind();
        var context = new InsertContext(cols, fill, fixed);
        String tail = suffix(context, returning);
        String prefix = "INSERT INTO " + dialect.table(model.table) + context.alias + " (" + names + ")";
        var arrays = insertArrays();
        if (arrays != null) {
            // SELECT cannot express DEFAULT for an individual cell. Check every chunk before writing.
            for (var col : cols) if (col.defaultIfNull() && rows.stream().anyMatch(row -> fill.insertValue(col, row) == null))
                throw new IllegalArgumentException("Use VALUES for per-row DEFAULT: " + col.name());
            return Batches.chunks(mapper, rows, 0, Sql.placeholders(tail) + cols.size(), chunk -> {
                Sql.Bind b = fixed.copy();
                var params = new ArrayList<String>();
                for (var col : cols) params.add(arrays.array(b.arrayColumn(col, arrays), chunk.size(),
                        i -> fill.insertValue(col, chunk.get(i))));
                return sink.applyAsInt(b.finish(prefix + arrays.insert(params) + tail));
            });
        }
        return Batches.chunks(mapper, rows, cols.size(), Sql.placeholders(tail), chunk -> {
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
            return sink.applyAsInt(b.finish(prefix + " VALUES " + values + tail));
        });
    }

    public long execute() { return run(false, mapper::lessInsert); }
    public List<SqlPreview> preview() {
        var result = new ArrayList<SqlPreview>();
        run(false, sql -> { result.add(SqlPreview.of(sql)); return 0; });
        return List.copyOf(result);
    }
}
