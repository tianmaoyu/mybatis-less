package io.github.tianmaoyu.less;

import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.apache.ibatis.session.*;
import org.junit.jupiter.api.Test;

import static io.github.tianmaoyu.less.StockCases.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class MapperTest {
    private Configuration config() {
        Configuration cfg = new Configuration(new Environment("test", new JdbcTransactionFactory(), new UnpooledDataSource()));
        String xml = """
            <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN"
            "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
            <mapper namespace="%s">
                <select id="xmlCount" resultType="long">SELECT COUNT(*) FROM less_stock</select>
            </mapper>
            """.formatted(StockMapper.class.getName());
        new XMLMapperBuilder(new StringReader(xml), cfg, "StockMapper.xml", cfg.getSqlFragments()).parse();
        return cfg;
    }

    // The MyBatis proxy, annotations, generic result type and parameter paths are real.
    // Only the final session call is captured instead of talking to a database.
    @Test void mapperBindsValuesAndGroupsWithoutLiteralSql() {
        var cfg = config();
        List<BoundSql> statements = new ArrayList<>();
        SqlSession capture = (SqlSession) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SqlSession.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getConfiguration")) return cfg;
                    var ms = cfg.getMappedStatement((String) args[0]);
                    statements.add(ms.getBoundSql(args[1]));
                    if (method.getName().equals("selectList")) {
                        assertEquals(Stock.class, ms.getResultMaps().get(0).getType());
                        return List.of();
                    }
                    return 1;
                });
        StockMapper m = cfg.getMapper(StockMapper.class, capture);
        var q = m.query().where(Stock::getWarehouseId).eq(1L)
                .andGroup(g -> g.where(Stock::getCode).eq("O'Reilly").or(Stock::getCode).eq("M-02"));
        q.list();
        q.list();
        var sql = statements.get(0);
        assertTrue(sql.getSql().endsWith("WHERE warehouse_id = ? AND (material_code = ? OR material_code = ?)"));
        assertEquals(sql.getSql(), statements.get(1).getSql());
        var bound = cfg.newMetaObject(sql.getParameterObject());
        assertEquals(List.of(1L, "O'Reilly", "M-02"), sql.getParameterMappings().stream()
                .map(p -> bound.getValue(p.getProperty())).toList());
        assertThrows(IllegalStateException.class, () -> m.delete().andGroup(g -> g.where(Stock::getCode)
                .eqIfPresent(null)).execute());
        assertThrows(IllegalStateException.class, () -> m.update().setNull(Stock::getNote).execute());
        assertThrows(IllegalArgumentException.class, () -> m.update().set(Stock::getCreateId, 0L).byId(1L).execute());
        assertThrows(IllegalArgumentException.class, () -> m.query().where(s -> s.getId()).eq(1L));
        assertEquals(2, statements.size());
    }

    @Test void invalidFillFailsBeforeTheFirstChunk() {
        var model = Model.of((StockMapper) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{StockMapper.class}, (proxy, method, args) -> { throw new AssertionError(); }));
        var rows = List.of(new Stock(1, 1, "A", 1));
        var missing = FillRules.builder().onInsert("create_id", () -> null).build();
        var wrongType = FillRules.builder().onInsert("create_id", () -> "77").build();
        assertThrows(IllegalStateException.class, () -> missing.snapshot(model).prepareInsert(rows));
        assertThrows(IllegalArgumentException.class, () -> wrongType.snapshot(model).prepareInsert(rows));
        assertThrows(IllegalArgumentException.class, () -> FillRules.builder()
                .onWrite("id", () -> 1L).build().snapshot(model));
    }

    @Test void databaseAndXmlWithinOneTransaction() throws Exception {
        String url = System.getenv("LESS_JDBC_URL");
        assumeTrue(url != null && !url.isBlank(), "Specify LESS_JDBC_URL for database integration");
        var factory = new SqlSessionFactoryBuilder().build(config());
        try (Connection conn = DriverManager.getConnection(url, System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"))) {
            try (Statement ddl = conn.createStatement()) { ddl.execute(DDL); }
            conn.setAutoCommit(false);
            try (SqlSession session = factory.openSession(conn)) {
                StockMapper m = session.getMapper(StockMapper.class);
                StockCases.run(m);
                session.rollback();
                m.insert(new Stock(501, 1, "X", 1));
                assertEquals(1, m.xmlCount());
                session.rollback();
                assertEquals(0, m.xmlCount());
                assertThrows(PersistenceException.class, () -> m.insertBatch(List.of(
                        new Stock(1, 1, "A", 1), new Stock(2, 1, "B", 2), new Stock(3, 1, "C", -1))));
                session.rollback();
                assertEquals(0, m.xmlCount());
            }
        }
    }
}
