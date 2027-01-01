package io.github.tianmaoyu.less.pg;

import java.sql.*;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;

/** Registered for each dedicated document class on one MyBatis Configuration. */
public final class JsonbTypeHandler<V> extends BaseTypeHandler<V> {
    private final Class<V> type;
    private final JsonCodec codec;
    public JsonbTypeHandler(Class<V> type, JsonCodec codec) { this.type = type; this.codec = codec; }

    @Override public void setNonNullParameter(PreparedStatement ps, int i, V value, JdbcType jdbcType) throws SQLException {
        ps.setObject(i, codec.encode(value), Types.OTHER);
    }
    boolean uses(JsonCodec other) { return codec == other; }
    private V read(String json) { return json == null ? null : codec.decode(json, type); }
    @Override public V getNullableResult(ResultSet rs, String column) throws SQLException { return read(rs.getString(column)); }
    @Override public V getNullableResult(ResultSet rs, int i) throws SQLException { return read(rs.getString(i)); }
    @Override public V getNullableResult(CallableStatement cs, int i) throws SQLException { return read(cs.getString(i)); }
}
