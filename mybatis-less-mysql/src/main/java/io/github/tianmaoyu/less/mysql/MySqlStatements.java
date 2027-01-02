package io.github.tianmaoyu.less.mysql;

import java.util.Locale;
import java.util.Set;
import io.github.tianmaoyu.less.Sql;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.builder.annotation.ProviderContext;

/** SQL provider for MySQL-only statements. Rejects known non-MySQL databaseId values. */
public final class MySqlStatements {
    private MySqlStatements() {}

    private static final Set<String> OTHER_VENDORS = Set.of(
            "postgresql", "postgres", "pg", "h2", "oracle", "sqlserver", "microsoft sql server", "db2", "sqlite");

    static void checkDatabase(ProviderContext context) {
        String id = context == null ? null : context.getDatabaseId();
        if (id != null && OTHER_VENDORS.contains(id.toLowerCase(Locale.ROOT)))
            throw new IllegalStateException("MySqlMapper statement cannot run on databaseId: " + id);
    }

    public static String insert(@Param("s") Sql sql, ProviderContext context) {
        checkDatabase(context);
        return Sql.provideSql(sql);
    }

    public static String insertKey(@Param("s") Sql sql, ProviderContext context) {
        checkDatabase(context);
        return Sql.provideSql(sql);
    }
}
