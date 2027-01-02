package io.github.tianmaoyu.less.pg;

import java.math.*;
import java.sql.*;
import java.time.*;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.type.ArrayTypeHandler;
import org.apache.ibatis.type.JdbcType;
import static java.util.Map.entry;

/** Used explicitly by UNNEST or registered per concrete array class by PgArrays. */
public final class PgArrayTypeHandler extends ArrayTypeHandler {
    private static final Map<Class<?>, String> TYPES = Map.ofEntries(
            entry(String.class, "text"), entry(Boolean.class, "bool"),
            entry(Byte.class, "int2"), entry(Short.class, "int2"),
            entry(Integer.class, "int4"), entry(Long.class, "int8"),
            entry(BigDecimal.class, "numeric"), entry(BigInteger.class, "numeric"),
            entry(Float.class, "float4"), entry(Double.class, "float8"),
            entry(UUID.class, "uuid"), entry(LocalDate.class, "date"),
            entry(LocalTime.class, "time"), entry(LocalDateTime.class, "timestamp"),
            entry(OffsetDateTime.class, "timestamptz"));

    static boolean supports(Class<?> type) { return TYPES.containsKey(type); }

    static String elementType(Class<?> type) {
        String name = TYPES.get(type);
        if (name == null) throw new IllegalArgumentException("Unsupported UNNEST type " + type + ". Use VALUES instead.");
        return name;
    }

    @Override public void setNonNullParameter(PreparedStatement ps, int index, Object parameter, JdbcType jdbcType)
            throws SQLException {
        Object[] values = (Object[]) parameter;
        String name = elementType(values.getClass().getComponentType());
        Array array = ps.getConnection().createArrayOf(name, values);
        try { ps.setArray(index, array); }
        finally { array.free(); }
    }
}
