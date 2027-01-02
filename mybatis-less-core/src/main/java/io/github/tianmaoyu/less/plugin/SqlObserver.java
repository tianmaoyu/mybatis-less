package io.github.tianmaoyu.less.plugin;

import java.sql.Statement;
import java.util.Collection;
import java.util.Objects;
import java.util.function.Consumer;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.plugin.*;
import org.apache.ibatis.session.ResultHandler;

/** Optional JDBC timing. Does not capture SQL text, parameter values, or return values. */
@Intercepts({
    @Signature(type = StatementHandler.class, method = "query", args = {Statement.class, ResultHandler.class}),
    @Signature(type = StatementHandler.class, method = "update", args = {Statement.class})
})
public final class SqlObserver implements Interceptor {
    public record Measurement(String method, int parameters, long nanos, int rows, boolean success) {}
    private final Consumer<Measurement> sink;
    public SqlObserver(Consumer<Measurement> sink) { this.sink = Objects.requireNonNull(sink); }

    @Override public Object intercept(Invocation invocation) throws Throwable {
        StatementHandler handler = (StatementHandler) invocation.getTarget();
        int parameters = handler.getBoundSql().getParameterMappings().size();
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
                        System.nanoTime() - start, rows, success));
            } catch (RuntimeException ignored) {
                // A metrics backend must never turn a successful write into an apparent failure.
            }
        }
    }
}
