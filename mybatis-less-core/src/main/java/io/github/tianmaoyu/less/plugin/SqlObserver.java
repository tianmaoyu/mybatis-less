package io.github.tianmaoyu.less.plugin;

import java.lang.reflect.Field;
import java.sql.Statement;
import java.util.Collection;
import java.util.Objects;
import java.util.function.Consumer;
import org.apache.ibatis.executor.statement.BaseStatementHandler;
import org.apache.ibatis.executor.statement.RoutingStatementHandler;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.ResultHandler;

/** Optional JDBC timing. Does not capture SQL text, parameter values, or return values. */
@Intercepts({
    @Signature(type = StatementHandler.class, method = "query", args = {Statement.class, ResultHandler.class}),
    @Signature(type = StatementHandler.class, method = "update", args = {Statement.class})
})
public final class SqlObserver implements Interceptor {
    public record Measurement(String method, int parameters, long nanos, int rows, boolean success,
                              String statementId) {
        /** Compatibility constructor without a MappedStatement id. */
        public Measurement(String method, int parameters, long nanos, int rows, boolean success) {
            this(method, parameters, nanos, rows, success, null);
        }
    }

    private static final Field MAPPED_STATEMENT = accessibleField(BaseStatementHandler.class, "mappedStatement");
    private static final Field DELEGATE = accessibleField(RoutingStatementHandler.class, "delegate");

    private static Field accessibleField(Class<?> owner, String name) {
        try {
            Field field = owner.getDeclaredField(name);
            return field.trySetAccessible() ? field : null;
        } catch (RuntimeException | NoSuchFieldException e) {
            return null;
        }
    }

    private static String statementId(Object target) {
        if (MAPPED_STATEMENT == null) return null;
        try {
            Object current = target;
            while (current != null && !(current instanceof BaseStatementHandler)) {
                if (DELEGATE == null || !DELEGATE.getDeclaringClass().isInstance(current)) return null;
                current = DELEGATE.get(current);
            }
            if (current == null) return null;
            MappedStatement ms = (MappedStatement) MAPPED_STATEMENT.get(current);
            return ms == null ? null : ms.getId();
        } catch (RuntimeException | IllegalAccessException e) {
            return null;
        }
    }

    private final Consumer<Measurement> sink;
    public SqlObserver(Consumer<Measurement> sink) { this.sink = Objects.requireNonNull(sink); }

    @Override public Object intercept(Invocation invocation) throws Throwable {
        StatementHandler handler = (StatementHandler) invocation.getTarget();
        int parameters = handler.getBoundSql().getParameterMappings().size();
        String statementId = statementId(handler);
        long start = System.nanoTime();
        boolean success = false;
        int rows = -1;
        try {
            Object result = invocation.proceed();
            if (result instanceof Number n) rows = n.intValue();
            if (result instanceof Collection<?> list) rows = list.size();
            success = true;
            return result;
        } finally {
            try {
                sink.accept(new Measurement(invocation.getMethod().getName(), parameters,
                        System.nanoTime() - start, rows, success, statementId));
            } catch (RuntimeException ignored) {
                // A metrics backend must never turn a successful write into an apparent failure.
            }
        }
    }
}
