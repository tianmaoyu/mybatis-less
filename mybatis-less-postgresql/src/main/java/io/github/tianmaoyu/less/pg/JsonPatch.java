package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.ArrayField;
import io.github.tianmaoyu.less.ColumnDialect.Column;
import io.github.tianmaoyu.less.ColumnDialect.Patch;
import java.math.BigInteger;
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
        expression = PgDialect.quote(column.name());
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
        if (value instanceof ArrayField.Edit<?> edit) {
            if (!(path instanceof JsonPath.ArrayPath<?, ?> array)) throw new IllegalArgumentException("Expected array path");
            replacement = new JsonArraySql(dialect, column, array, current).edit(edit, guards);
        } else if (value instanceof JsonPath.Edit<?> edit) {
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
            Class<?> target = java.lang.invoke.MethodType.methodType(path.type).wrap().returnType();
            // Integer targets must never round a stored fractional value like 3.5 via ::integer.
            // Regex runs on text, so it never casts non-numeric JSON even if reordered in WHERE.
            if (target == Integer.class || target == Long.class || target == BigInteger.class)
                valid += " AND (" + current + " #>> '{}') ~ '^-?[0-9]+$'";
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
        throw new IllegalArgumentException("Unknown JSON edit");
    }

    Patch result() { return new Patch(expression, List.copyOf(guards)); }
}
