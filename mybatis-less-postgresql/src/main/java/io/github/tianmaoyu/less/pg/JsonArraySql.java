package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.*;
import io.github.tianmaoyu.less.ColumnDialect.Column;
import java.util.*;

/** Every element predicate is correlated to one array member, never to another table. */
record JsonArraySql(PgJson dialect, Column column, JsonPath.ArrayPath<?, ?> path, String source) {
    private String json(Object value) { return dialect.jsonValue(column, value); }
    private String valid() { return "jsonb_typeof(" + source + ") = 'array'"; }
    String size() { return "(CASE WHEN " + valid() + " THEN jsonb_array_length(" + source + ") END)"; }

    // The planner may evaluate a subquery before the outer row guards.
    private String elements() {
        return "jsonb_array_elements(CASE WHEN " + valid() + " THEN " + source
                + " ELSE '[]'::jsonb END) WITH ORDINALITY AS _less_j(item, pos)";
    }
    private String exists(String predicate) {
        return "EXISTS (SELECT 1 FROM " + elements() + " WHERE " + predicate + ")";
    }
    private String property(Getter<?, ?> field, Object value) {
        return path.property(dialect.codec(), field, value);
    }
    private String matches(ElementCriteria.Plan plan) {
        var terms = new StringJoiner(" AND ", "(", ")");
        terms.add("jsonb_typeof(_less_j.item) = 'object'");
        for (var term : plan.conditions()) {
            String key = property(term.field(), term.value());
            String left = "(_less_j.item -> CAST(" + column.parameter(key) + " AS text))";
            String right = json(term.value());
            String op = switch (term.operator()) {
                case EQ -> " = ";
                case NE -> " <> ";
                case LT -> " < ";
                case LE -> " <= ";
                case GT -> " > ";
                case GE -> " >= ";
            };
            terms.add("jsonb_typeof(" + left + ") = jsonb_typeof(" + right + ")");
            terms.add(left + op + right);
        }
        return terms.toString();
    }
    String test(ArrayField.Test<?> test) {
        return switch (test.check()) {
            case CONTAINS -> source + " @> " + json(List.of(test.value()));
            case ALL -> source + " @> " + json(test.value());
            case ANY -> "EXISTS (SELECT 1 FROM jsonb_array_elements(" + json(test.value())
                    + ") AS _less_q(val) WHERE " + source + " @> jsonb_build_array(_less_q.val))";
            case EMPTY -> size() + " = 0";
            case MATCH -> exists(matches((ElementCriteria.Plan) test.value()));
        };
    }

    String edit(ArrayField.Edit<?> edit, List<String> guards) {
        guards.add(valid());
        Object value = edit.value();
        return switch (edit.op()) {
            case APPEND -> "(" + source + " || " + json(List.of(value)) + ")";
            case PREPEND -> "(" + json(List.of(value)) + " || " + source + ")";
            case APPEND_ALL -> "(" + source + " || " + json(value) + ")";
            case APPEND_IF_ABSENT -> {
                guards.add("NOT " + exists("_less_j.item = " + json(value)));
                yield "(" + source + " || " + json(List.of(value)) + ")";
            }
            case REMOVE_AT -> {
                String index = column.parameter(value);
                guards.add(size() + " > " + index);
                yield "(" + source + " - CAST(" + index + " AS integer))";
            }
            case REMOVE -> rebuild("_less_j.item = " + json(value), null, guards);
            case REMOVE_IF, UPDATE -> {
                var plan = (ElementCriteria.Plan) value;
                String changed = null;
                if (edit.op() == ArrayField.Op.UPDATE) {
                    var fields = new StringJoiner(", ", "jsonb_build_object(", ")");
                    var seen = new HashSet<String>();
                    for (var assignment : plan.assignments()) {
                        String name = property(assignment.field(), assignment.value());
                        if (!seen.add(name)) throw new IllegalArgumentException("Duplicate array element assignment: " + name);
                        fields.add("CAST(" + column.parameter(name) + " AS text)").add(json(assignment.value()));
                    }
                    changed = "(_less_j.item || " + fields + ")";
                }
                yield rebuild(matches(plan), changed, guards);
            }
        };
    }

    private String rebuild(String match, String changed, List<String> guards) {
        guards.add(exists(match));
        String item = changed == null ? "_less_j.item"
                : "CASE WHEN " + match + " THEN " + changed + " ELSE _less_j.item END";
        String filter = changed == null ? " WHERE (" + match + ") IS NOT TRUE" : "";
        return "(SELECT COALESCE(jsonb_agg(" + item + " ORDER BY _less_j.pos), '[]'::jsonb) FROM "
                + elements() + filter + ")";
    }
}
