package io.github.tianmaoyu.less;

import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Supplier;

/** Reusable configuration. No user or timestamp is stored in the policy itself. */
public final class FillRules {
    private enum Mode { INSERT, DEFAULT, WRITE, UPDATE }
    private record Rule(Mode mode, Supplier<?> source) {}
    public static final FillRules NONE = new FillRules(Map.of());
    private final Map<String, Rule> rules;

    private FillRules(Map<String, Rule> rules) { this.rules = Map.copyOf(rules); }
    public static Builder builder() { return new Builder(); }

    /** Creation fields on INSERT, modification fields on UPDATE. Request identity is read lazily. */
    public static FillRules audit(Supplier<?> userId, Supplier<String> userName) {
        return builder().audit(userId, userName, LocalDateTime::now).build();
    }

    public static final class Builder {
        /** Use a project-specific clock or timestamp type, and optionally add more column rules. */
        public Builder audit(Supplier<?> userId, Supplier<String> userName, Supplier<?> updateTime) {
            return onInsert("create_id", userId)
                    .onInsert("create_name", userName)
                    .onUpdate("update_id", userId)
                    .onUpdate("update_time", updateTime);
        }

        private final Map<String, Rule> rules = new LinkedHashMap<>();
        private Builder add(String name, Mode mode, Supplier<?> source) {
            String key = Model.identifier(name);
            if (rules.putIfAbsent(key, new Rule(mode, Objects.requireNonNull(source))) != null)
                throw new IllegalArgumentException("Duplicate fill rule: " + key);
            return this;
        }
        /** Authoritative on insert. Reject subsequent assignments. */
        public Builder onInsert(String name, Supplier<?> source) { return add(name, Mode.INSERT, source); }
        /** Supply a missing insert value. The column remains editable. */
        public Builder defaultOnInsert(String name, Supplier<?> source) { return add(name, Mode.DEFAULT, source); }
        /** Authoritative on both insert and update. */
        public Builder onWrite(String name, Supplier<?> source) { return add(name, Mode.WRITE, source); }
        /** Omit on insert, supply on update. */
        public Builder onUpdate(String name, Supplier<?> source) { return add(name, Mode.UPDATE, source); }
        public FillRules build() { return new FillRules(rules); }
    }

    Snapshot snapshot(Model model) { return new Snapshot(model); }

    final class Snapshot {
        private final Map<Model.Col, Rule> active = new LinkedHashMap<>();
        private final Map<Model.Col, Object> values = new HashMap<>();

        Snapshot(Model model) {
            for (Model.Col col : model.columns) {
                Rule rule = rules.get(col.name());
                if (rule == null) continue;
                if (col == model.id || col.readOnly())
                    throw new IllegalArgumentException("Cannot auto-fill key or read-only column: " + col.name());
                active.put(col, rule);
            }
        }

        void checkEditable(Model.Col col) {
            Rule rule = active.get(col);
            if (col.readOnly() || (rule != null && rule.mode != Mode.DEFAULT))
                throw new IllegalArgumentException("Protected column: " + col.name());
        }

        boolean managed(Model.Col col) { return active.containsKey(col); }

        boolean insertable(Model.Col col) {
            Rule r = active.get(col);
            return !col.readOnly() && (r == null || r.mode != Mode.UPDATE);
        }

        private Object value(Model.Col col) {
            return values.computeIfAbsent(col, c -> {
                Object supplied = active.get(c).source.get();
                if (supplied == null) throw new IllegalStateException("Missing fill value: " + c.name());
                c.check(supplied);
                return supplied;
            });
        }

        void prepareInsert(List<?> rows) {
            active.forEach((c, r) -> {
                if (r.mode == Mode.UPDATE) return;
                if (r.mode != Mode.DEFAULT || rows.stream().anyMatch(row -> c.read(row) == null)) value(c);
            });
        }

        Object insertValue(Model.Col col, Object entity) {
            Rule r = active.get(col);
            if (r != null && r.mode != Mode.DEFAULT) return value(col);
            Object original = col.read(entity);
            return r != null && original == null ? value(col) : original;
        }

        Map<Model.Col, Object> updateValues() {
            Map<Model.Col, Object> result = new LinkedHashMap<>();
            active.forEach((c, r) -> {
                if (r.mode == Mode.WRITE || r.mode == Mode.UPDATE) result.put(c, value(c));
            });
            return result;
        }
    }
}
