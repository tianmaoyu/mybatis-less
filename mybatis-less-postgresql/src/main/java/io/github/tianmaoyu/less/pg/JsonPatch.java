package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.ColumnDialect.Column;
import io.github.tianmaoyu.less.ColumnDialect.Patch;
import java.util.*;
import static io.github.tianmaoyu.less.pg.PgJson.*;

/** One assignment per document. Guards and replacement values refer to the original row. */
final class JsonPatch {
    private final Column column;
    private final PgJson dialect;
    private final List<String> guards = new ArrayList<>();
    private final List<List<String>> edited = new ArrayList<>();
    private String expression;

    JsonPatch(Column column, PgJson dialect) {
        this.column = column;
        this.dialect = dialect;
        expression = column.name();
    }

    void apply(JsonPath<?, ?> path, List<String> keys, Object value) {
        for (var prior : edited) {
            int n = Math.min(prior.size(), keys.size());
            if (prior.subList(0, n).equals(keys.subList(0, n)))
                throw new IllegalArgumentException("Overlapping JSON paths");
        }
        edited.add(keys);
        String current = jsonAt(column, keys);
        if (!keys.isEmpty()) {
            int last = keys.size() - 1;
            var parent = keys.subList(0, last);
            boolean index = path.parts.get(last) instanceof Integer;
            requireType(jsonAt(column, parent), index ? "array" : "object");
            if (index) guards.add(current + " IS NOT NULL");
        }

        String replacement;
        if (value instanceof JsonPath.Edit<?> edit) {
            if (edit.op() == JsonPath.Op.DELETE) {
                if (keys.isEmpty() || path.parts.get(keys.size() - 1) instanceof Integer)
                    throw new IllegalArgumentException("Delete a property, not the root or an array position");
                guards.add(current + " IS NOT NULL");
                expression = "(" + expression + " #- " + pathSql(column, keys) + ")";
                return;
            }
            replacement = replacement(path, current, edit);
        } else replacement = dialect.jsonValue(column, value);
        expression = keys.isEmpty() ? replacement
                : "jsonb_set(" + expression + ", " + pathSql(column, keys) + ", " + replacement + ", true)";
    }

    private void requireType(String expr, String type) {
        guards.add("jsonb_typeof(" + expr + ") = '" + type + "'");
    }

    private String replacement(JsonPath<?, ?> path, String current, JsonPath.Edit<?> edit) {
        if (edit.op() == JsonPath.Op.NULL) return "'null'::jsonb";
        if (edit.op() == JsonPath.Op.INCREMENT || edit.op() == JsonPath.Op.DECREMENT) {
            String type = numericType(path, edit.value());
            String sign = edit.op() == JsonPath.Op.INCREMENT ? " + " : " - ";
            String valid = "jsonb_typeof(" + current + ") = 'number'";
            guards.add(valid);
            // ifChanged also evaluates the expression in WHERE. Never cast non-numeric JSON.
            String left = "CAST((" + current + " #>> '{}') AS " + type + ")";
            String right = "CAST(" + column.parameter(edit.value()) + " AS " + type + ")";
            return "(CASE WHEN " + valid + " THEN to_jsonb(" + left + sign + right + ") END)";
        }
        if (edit.op() == JsonPath.Op.MERGE) {
            requireType(current, "object");
            String object = dialect.jsonValue(column, edit.value());
            requireType(object, "object");
            return "(" + current + " || " + object + ")";
        }
        if (!(path instanceof JsonPath.ArrayPath<?, ?>)) throw new IllegalArgumentException("Expected array path");
        requireType(current, "array");
        if (edit.op() == JsonPath.Op.APPEND)
            return "(" + current + " || " + dialect.jsonValue(column, List.of(edit.value())) + ")";
        String item = dialect.jsonValue(column, edit.value());
        // PostgreSQL can evaluate WHERE terms in any order. Never expand a non-array.
        guards.add("CASE WHEN jsonb_typeof(" + current + ") = 'array' THEN EXISTS "
                + "(SELECT 1 FROM jsonb_array_elements(" + current + ") AS j(val) WHERE j.val = " + item + ") ELSE false END");
        return "(SELECT COALESCE(jsonb_agg(j.val ORDER BY j.pos), '[]'::jsonb) FROM jsonb_array_elements("
                + "CASE WHEN jsonb_typeof(" + current + ") = 'array' THEN " + current + " ELSE '[]'::jsonb END"
                + ") WITH ORDINALITY AS j(val, pos) WHERE j.val <> " + item + ")";
    }

    Patch result() { return new Patch(expression, List.copyOf(guards)); }
}
