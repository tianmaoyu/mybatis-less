package io.github.tianmaoyu.less;

import java.util.*;
import java.util.function.ToIntFunction;

final class Batches {
    private Batches() {}

    static <T> long chunks(LessMapper<?, ?> mapper, List<T> rows, int perRow, int fixed,
                           ToIntFunction<List<T>> execute) {
        if (fixed > Sql.Bind.MAX) throw new IllegalArgumentException("Too many fixed batch parameters");
        int size = mapper.batchSize();
        if (perRow > 0) size = Math.min(size, (Sql.Bind.MAX - fixed) / perRow);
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

    static boolean positive(Object n) {
        if (n instanceof java.math.BigDecimal decimal) return decimal.signum() > 0;
        if (n instanceof java.math.BigInteger integer) return integer.signum() > 0;
        return (n instanceof Integer || n instanceof Long || n instanceof Short || n instanceof Byte)
                && ((Number) n).longValue() > 0;
    }

    static void validate(Model model, List<?> rows, boolean insert) {
        Set<Object> ids = new HashSet<>();
        for (Object row : rows) {
            Object key = model.key(row, insert);
            if (key != null && !ids.add(key)) throw new IllegalArgumentException("Duplicate row key");
        }
    }

    static long delete(LessMapper<?, ?> mapper, List<?> ids) {
        if (ids.isEmpty()) return 0;
        Model m = Model.of(mapper);
        ids.forEach(m.id::check);
        return chunks(mapper, ids, 1, 0, chunk -> {
            Sql.Bind b = new Sql.Bind();
            return mapper.lessDelete(b.finish("DELETE FROM " + mapper.columnDialect().table(m.table)
                    + " WHERE " + b.in(mapper.columnDialect(), m.id, chunk, mapper.sqlDialect())));
        });
    }
}
