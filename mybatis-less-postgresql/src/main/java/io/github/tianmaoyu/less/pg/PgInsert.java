package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.*;
import java.util.*;

public final class PgInsert<T> extends Insert<T> {
    private final PgMapper<T, ?> mapper;
    private final List<Getter<T, ?>> target = new ArrayList<>();
    private final List<Getter<T, ?>> updates = new ArrayList<>();
    private boolean ignore;

    PgInsert(PgMapper<T, ?> mapper, Getter<T, ?>[] fields) {
        super(mapper, fields);
        this.mapper = mapper;
    }

    @Override public PgInsert<T> values(T row) { super.values(row); return this; }
    @Override public PgInsert<T> values(List<T> rows) { super.values(rows); return this; }

    @SafeVarargs
    public final PgInsert<T> onConflict(Getter<T, ?>... keys) {
        if (keys.length == 0 || !target.isEmpty()) throw new IllegalArgumentException("Specify the conflict key once");
        for (var key : keys) target.add(key);
        return this;
    }

    private void checkAction() {
        if (target.isEmpty() || ignore || !updates.isEmpty())
            throw new IllegalStateException("Expected one ON CONFLICT target before the action");
    }

    @SafeVarargs
    public final PgInsert<T> doUpdate(Getter<T, ?>... fields) {
        checkAction();
        if (fields.length == 0) throw new IllegalArgumentException("Missing update columns");
        for (var field : fields) updates.add(field);
        return this;
    }

    public PgInsert<T> doNothing() { checkAction(); ignore = true; return this; }

    @Override protected String suffix(InsertContext context, boolean returning) {
        String tail = "";
        if (!target.isEmpty()) {
            Set<String> keys = new LinkedHashSet<>();
            for (var field : target) {
                if (!keys.add(context.column(field, false))) throw new IllegalArgumentException("Duplicate conflict key");
            }
            tail = " ON CONFLICT (" + String.join(", ", keys) + ") DO ";
            if (ignore) tail += "NOTHING";
            else {
                if (updates.isEmpty()) throw new IllegalStateException("Missing DO UPDATE or DO NOTHING");
                Map<String, String> assignments = new LinkedHashMap<>();
                for (var field : updates) {
                    String col = context.column(field, true);
                    if (keys.contains(col) || assignments.put(col, "EXCLUDED." + col) != null)
                        throw new IllegalArgumentException("Duplicate assignment or conflict key: " + col);
                }
                context.updateBindings().forEach((name, binding) -> {
                    if (keys.contains(name)) throw new IllegalArgumentException("Auto-filled conflict key: " + name);
                    assignments.put(name, binding);
                });
                StringJoiner set = new StringJoiner(", ");
                assignments.forEach((name, expr) -> set.add(name + " = " + expr));
                tail += "UPDATE SET " + set;
            }
        }
        return returning ? tail + " RETURNING " + context.projection() : tail;
    }

    public List<T> returning() {
        List<T> result = new ArrayList<>();
        run(true, sql -> {
            var chunk = mapper.lessReturning(sql);
            result.addAll(chunk);
            return chunk.size();
        });
        return result;
    }
}
