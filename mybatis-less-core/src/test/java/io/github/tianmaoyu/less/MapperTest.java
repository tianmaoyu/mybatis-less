package io.github.tianmaoyu.less;

import java.io.StringReader;
import java.lang.reflect.Proxy;
import java.lang.reflect.InvocationHandler;
import java.util.function.BiConsumer;
import java.util.function.Function;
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
        assertThrows(IllegalArgumentException.class, () -> m.update().set(Stock::getCreateId, 0L).where(Stock::getId).eq(1L).execute());
        assertThrows(IllegalArgumentException.class, () -> m.query().where(s -> s.getId()).eq(1L));
        var unfinished = m.update().set(Stock::getCode, "D").where(Stock::getWarehouseId).eq(1L);
        unfinished.and(Stock::getId);
        assertThrows(IllegalStateException.class, unfinished::execute);
        assertThrows(IllegalStateException.class, () -> m.delete().where(Stock::getWarehouseId).eq(1L)
                .and(g -> g.where(Stock::getId)).execute());
        var locked = m.select().forUpdate();
        assertThrows(IllegalStateException.class, locked::count);
        assertThrows(IllegalStateException.class, locked::exists);
        assertThrows(IllegalStateException.class, () -> locked.sum(Stock::getAvailableQty));
        assertThrows(IllegalStateException.class, () -> locked.page(1, 10));
        assertThrows(IllegalStateException.class, () -> locked.slice(1, 10));
        assertThrows(IllegalStateException.class, () -> locked.cursor(null, 10));
        assertThrows(IllegalStateException.class, () -> locked.offset(1).limit(1).list());
        assertThrows(IllegalStateException.class, () -> m.update().set(Stock::getCode, "A")
                .where(Stock::getWarehouseId).eq(1L).executeOrThrow());
        var missing = m.update().set(Stock::getCode, "B").where(Stock::getId).eq(1L);
        missing.set(Stock::getAvailableQty);
        assertThrows(IllegalStateException.class, missing::execute);
        var batch = m.updateFrom(List.of(1L)).on(Stock::getId, id -> id).increment(Stock::getRevision, 1);
        batch.set(Stock::getAvailableQty);
        assertThrows(IllegalStateException.class, batch::execute);
        var bindings = new Sql.Bind();
        String repeated = bindings.add(1);
        assertThrows(IllegalArgumentException.class, () -> bindings.finish(repeated.repeat(Sql.Bind.MAX + 1)));
        assertEquals(2, statements.size());
    }

    @Test void plainMapperRejectsDialectOnlyOperationsBeforeSendingSql() {
        StockMapper m = (StockMapper) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{StockMapper.class}, (proxy, method, args) -> {
                    if (method.isDefault()) return InvocationHandler.invokeDefault(proxy, method, args);
                    throw new AssertionError("Unexpected SQL: " + method);
                });
        assertThrows(UnsupportedOperationException.class, () -> m.select().jsonb(Stock::getCode, j -> {}));
        assertThrows(UnsupportedOperationException.class, () -> m.select().array((Getter<Stock, String[]>) item -> null));
        assertThrows(UnsupportedOperationException.class, () -> m.update().jsonb(Stock::getCode, j -> {}));
        assertThrows(UnsupportedOperationException.class, () -> m.updateFrom(List.of(1L)).unnest());
        assertThrows(UnsupportedOperationException.class, () -> m.select().where(Stock::getCode).ilike("m%"));
        assertThrows(UnsupportedOperationException.class, () -> m.select().distinctOn(Stock::getCode));
        assertThrows(UnsupportedOperationException.class, () -> m.select().forUpdate().nowait());
        assertThrows(UnsupportedOperationException.class, () -> m.select().forUpdate().skipLocked());
        assertThrows(UnsupportedOperationException.class, () -> m.update().set(Stock::getCode, "M").where(Stock::getId).eq(1L).ifChanged().execute());
        assertThrows(UnsupportedOperationException.class, () -> m.delete().where(Stock::getId).eq(1L).returning());
        assertTrue(m.updateFrom(List.of(1L)).on(Stock::getId, v -> v)
                .set(Stock::getAvailableQty, v -> 5).preview().get(0).sql().contains("CASE"));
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

    @Table("sparse_item")
    public static class SparseItem {
        @Id(generated = true) public Long id;
        public Long createId;
        public String label;
    }

    public interface SparseMapper extends LessMapper<SparseItem, Long> {
        java.util.concurrent.atomic.AtomicLong ACTOR = new java.util.concurrent.atomic.AtomicLong();
        FillRules POLICY = FillRules.audit(ACTOR::get, () -> {
            throw new AssertionError("No create_name on this table");
        });
        @Override default FillRules fillRules() { return POLICY; }
    }

    @Test void sparseTableUsesTheCurrentActorAndOmitsGeneratedKey() {
        Configuration cfg = config();
        cfg.addMapper(SparseMapper.class);
        var actors = new ArrayList<Long>();
        SqlSession capture = (SqlSession) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SqlSession.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getConfiguration")) return cfg;
                    var sql = cfg.getMappedStatement((String) args[0]).getBoundSql(args[1]);
                    assertTrue(sql.getSql().startsWith("INSERT INTO sparse_item ("));
                    assertFalse(sql.getSql().contains("update_"));
                    String columns = sql.getSql().split("[()]")[1];
                    List<String> names = Arrays.asList(columns.split(", "));
                    assertEquals(Set.of("create_id", "label"), new HashSet<>(names));
                    var actor = sql.getParameterMappings().get(names.indexOf("create_id"));
                    actors.add((Long) cfg.newMetaObject(sql.getParameterObject()).getValue(actor.getProperty()));
                    return 1;
                });
        SparseMapper m = cfg.getMapper(SparseMapper.class, capture);
        SparseItem row = new SparseItem();
        row.label = "A";
        row.createId = -1L;
        SparseMapper.ACTOR.set(12);
        m.insert(row);
        SparseMapper.ACTOR.set(34);
        m.insert(row);
        assertEquals(List.of(12L, 34L), actors);
        assertEquals(Long.valueOf(-1L), row.createId);
        row.id = 9L;
        assertThrows(IllegalArgumentException.class, () -> m.insert(row));
    }

    @Test void validateEntireBatchBeforeSendingAnyStatement() {
        StockMapper m = (StockMapper) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{StockMapper.class}, (proxy, method, args) -> {
                    if (method.isDefault()) return InvocationHandler.invokeDefault(proxy, method, args);
                    throw new AssertionError("Unexpected SQL: " + method);
                });
        var limits = List.of(new Limit(1L, 1, 3), new Limit(2L, 2, 7), new Limit(3L, 3, null));
        assertThrows(IllegalArgumentException.class, () -> m.updateFrom(limits).on(Stock::getId, Limit::id)
                .set(Stock::getFrozenQty, Limit::bound)
                .where(Stock::getAvailableQty).between(Limit::bound, Limit::upper).execute());
        assertThrows(IllegalArgumentException.class, () -> m.updateFrom(limits).on(Stock::getId, Limit::id)
                .set(Stock::getFrozenQty, Limit::bound).where(Stock::getRevision).ne(Limit::upper).execute());
        assertThrows(IllegalStateException.class, () -> m.updateFrom(limits).on(Stock::getId, Limit::id)
                .where(Stock::getRevision).eq(Limit::bound).execute());
        ReservationCases.invalidInput(m);
    }

    @Test void sqlStyleApi() throws Exception {
        withDatabase((session, m) -> {
            SqlStyleCases.run(m);
            session.rollback();
            assertEquals(0, m.xmlCount());
        });
    }

    private record Limit(Long id, Integer bound, Integer upper) {}

    @Test void rowComparisonsUseTheMatchingDetailInEveryChunk() throws Exception {
        withDatabase((session, m) -> {
            var lines = List.of(new Limit(1L, 4, 5), new Limit(2L, 5, 7), new Limit(3L, 6, 9));
            record Example(Function<BatchUpdateFrom<Stock, Limit>.RowStep<Integer>, BatchUpdateFrom<Stock, Limit>> filter,
                           List<Long> ids) {}
            var examples = List.of(
                    new Example(s -> s.eq(Limit::bound), List.of(2L)),
                    new Example(s -> s.ne(Limit::bound), List.of(1L, 3L)),
                    new Example(s -> s.gt(Limit::bound), List.of(1L)),
                    new Example(s -> s.ge(Limit::bound), List.of(1L, 2L)),
                    new Example(s -> s.lt(Limit::bound), List.of(3L)),
                    new Example(s -> s.le(Limit::bound), List.of(2L, 3L)),
                    new Example(s -> s.between(Limit::bound, Limit::upper), List.of(1L, 2L)));
            for (var example : examples) {
                m.insert(List.of(new Stock(1, 1, "A", 5), new Stock(2, 1, "B", 5),
                        new Stock(3, 2, "C", 5)));
                var step = m.updateFrom(lines).on(Stock::getId, Limit::id)
                        .set(Stock::getFrozenQty, Limit::bound)
                        .where(Stock::getWarehouseId).eq(1L).or(Stock::getWarehouseId).eq(2L)
                        .and(Stock::getAvailableQty);
                var batch = example.filter().apply(step);
                assertEquals(example.ids().size(), batch.execute());
                assertEquals(example.ids(), m.select(Stock::getId).where(Stock::getUpdateId).isNotNull()
                        .orderBy(Stock::getId).asc().values());
                session.rollback();
            }
        });
    }

    @Test void batchReservationAndRollback() throws Exception {
        withDatabase((session, m) -> ReservationCases.run(m, session::commit, session::rollback));
    }

    @Test void databaseAndXmlWithinOneTransaction() throws Exception {
        withDatabase((session, m) -> {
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
        });
    }

    private void withDatabase(BiConsumer<SqlSession, StockMapper> test) throws Exception {
        String url = System.getenv("LESS_JDBC_URL");
        assumeTrue(url != null && !url.isBlank(), "Specify LESS_JDBC_URL for database integration");
        var factory = new SqlSessionFactoryBuilder().build(config());
        try (Connection conn = DriverManager.getConnection(url, System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"))) {
            try (Statement ddl = conn.createStatement()) { ddl.execute(DDL); }
            conn.setAutoCommit(false);
            try (SqlSession session = factory.openSession(conn)) {
                test.accept(session, session.getMapper(StockMapper.class));
            }
        }
    }
}
