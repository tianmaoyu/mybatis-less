package io.github.tianmaoyu.less;

import java.util.*;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;

final class Batches {
    private Batches() {}

    static <T> long chunks(LessMapper<?, ?> mapper, List<T> rows, int perRow, int fixed,
                           ToIntFunction<List<T>> execute) {
        int size = Math.min(mapper.batchSize(), (Sql.Bind.MAX - fixed) / Math.max(perRow, 1));
        if (size < 1) throw new IllegalArgumentException("Invalid batch size or parameter budget");
        long total = 0;
        for (int start = 0; start < rows.size();) {
            int end = start + Math.min(size, rows.size() - start);
            int count = execute.applyAsInt(rows.subList(start, end));
            if (count < 0) throw new IllegalStateException("Use MyBatis SIMPLE or REUSE executor");
            total += count;
            start = end;
        }
        return total;
    }

    static void validate(Model model, List<?> rows, boolean insert) {
        Set<Object> ids = new HashSet<>();
        for (Object row : rows) {
            Object key = model.key(row, insert);
            if (key != null && !ids.add(key)) throw new IllegalArgumentException("Duplicate row key");
        }
    }

    static <T> long insert(LessMapper<T, ?> mapper, List<T> rows) {
        if (rows.isEmpty()) return 0;
        Model m = Model.of(mapper);
        validate(m, rows, true);
        var fill = mapper.fillRules().snapshot(m);
        var cols = m.columns.stream().filter(c -> c != m.id || !m.generated).filter(fill::insertable).toList();
        if (cols.isEmpty()) throw new IllegalArgumentException("No insertable columns");
        String names = cols.stream().map(Model.Col::name).collect(Collectors.joining(", "));
        fill.prepareInsert(rows);
        return chunks(mapper, rows, cols.size(), 0, chunk -> {
            Sql.Bind b = new Sql.Bind();
            StringJoiner values = new StringJoiner(", ");
            for (T row : chunk) {
                StringJoiner tuple = new StringJoiner(", ", "(", ")");
                for (Model.Col col : cols) {
                    Object value = fill.insertValue(col, row);
                    tuple.add(value == null && col.defaultIfNull() ? "DEFAULT" : b.add(value));
                }
                values.add(tuple.toString());
            }
            return mapper.lessInsert(b.finish("INSERT INTO " + m.table + " (" + names + ") VALUES " + values));
        });
    }

    static long delete(LessMapper<?, ?> mapper, List<?> ids) {
        if (ids.isEmpty()) return 0;
        Model m = Model.of(mapper);
        ids.forEach(m.id::check);
        return chunks(mapper, ids, 1, 0, chunk -> {
            Sql.Bind b = new Sql.Bind();
            return mapper.lessDelete(b.finish("DELETE FROM " + m.table + " WHERE " + b.in(m.id, chunk)));
        });
    }
}
