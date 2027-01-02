package io.github.tianmaoyu.less.mysql;

import io.github.tianmaoyu.less.*;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class MySqlConcurrencyIntegrationTest {
    @Table("less_mysql_lock_case")
    public static class RankRow {
        public Long id;
        public Integer rank;
        public String label;
        public Long getId() { return id; }
        public Integer getRank() { return rank; }
        public String getLabel() { return label; }
    }
    public interface RankMapper extends MySqlMapper<RankRow, Long> {}

    @Table("less_mysql_ifchanged")
    public static class NoteRow {
        public Long id;
        public String note;
        public Integer qty;
        public LocalDateTime updateTime;
        public Long getId() { return id; }
        public String getNote() { return note; }
        public Integer getQty() { return qty; }
        public LocalDateTime getUpdateTime() { return updateTime; }
    }
    public interface NoteMapper extends MySqlMapper<NoteRow, Long> {
        AtomicLong TICKS = new AtomicLong();
        FillRules RULES = FillRules.builder()
                .onUpdate("update_time", () -> LocalDateTime.of(2027, 1, 1, 0, 0).plusSeconds(TICKS.incrementAndGet()))
                .build();
        @Override default FillRules fillRules() { return RULES; }
    }

    private static Connection connect() throws SQLException {
        String url = System.getenv("LESS_MYSQL_JDBC_URL");
        if (url == null || url.isBlank()) url = System.getenv("LESS_JDBC_URL");
        assumeTrue(url != null && url.startsWith("jdbc:mysql:"));
        return DriverManager.getConnection(url, System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"));
    }

    private static Throwable rootCause(Throwable t) {
        while (t.getCause() != null && t.getCause() != t) t = t.getCause();
        return t;
    }

    @Test void twoSessionsSkipLockedAndNowaitAgainstReservedColumn() throws Exception {
        try (Connection setup = connect(); Statement s = setup.createStatement()) {
            s.execute("DROP TABLE IF EXISTS less_mysql_lock_case");
            s.execute("CREATE TABLE less_mysql_lock_case (id BIGINT PRIMARY KEY, `rank` INT NOT NULL, label VARCHAR(32)) ENGINE=InnoDB");
            s.execute("INSERT INTO less_mysql_lock_case(id, `rank`) VALUES (1, 10), (2, 20)");
        }

        Configuration cfg = new Configuration(new Environment("mysql-lock", new JdbcTransactionFactory(), new UnpooledDataSource()));
        cfg.addMapper(RankMapper.class);
        var factory = new SqlSessionFactoryBuilder().build(cfg);

        try (Connection connA = connect(); Connection connB = connect()) {
            connA.setAutoCommit(false);
            connB.setAutoCommit(false);
            try (SqlSession sa = factory.openSession(connA); SqlSession sb = factory.openSession(connB)) {
                try {
                    RankMapper a = sa.getMapper(RankMapper.class);
                    RankMapper b = sb.getMapper(RankMapper.class);

                    assertEquals(10, a.select().where(RankRow::getId).eq(1L).forUpdate().one().orElseThrow().rank.intValue());

                    // Row 1 is locked by session A; SKIP LOCKED only returns unlocked row 2.
                    List<RankRow> skipped = b.select().where(RankRow::getId).in(List.of(1L, 2L))
                            .orderBy(RankRow::getId).asc().forUpdate().skipLocked().list();
                    assertEquals(1, skipped.size());
                    assertEquals(2L, skipped.get(0).id.longValue());
                    assertEquals(1, b.select().where(RankRow::getId).in(List.of(1L, 2L))
                            .forUpdate().skipLocked().list().size(), "Repeated lock reads must not be served from session cache");

                    // NOWAIT fails immediately on the locked row with a database error rather than waiting.
                    long start = System.nanoTime();
                    PersistenceException nowaitError = assertThrows(PersistenceException.class,
                            () -> b.select().where(RankRow::getId).eq(1L).forUpdate().nowait().one());
                    long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
                    assertTrue(elapsedMs < 4000, "NOWAIT must not block on lock: " + elapsedMs + "ms");
                    assertInstanceOf(SQLException.class, rootCause(nowaitError), "Expected JDBC cause for NOWAIT failure");

                    // Non-locking reads are not blocked by FOR UPDATE.
                    assertEquals(10, b.select().where(RankRow::getId).eq(1L).one().orElseThrow().rank.intValue());

                    // Releasing session A makes NOWAIT succeed immediately.
                    sa.rollback();
                    assertEquals(10, b.select().where(RankRow::getId).eq(1L).forUpdate().nowait().one().orElseThrow().rank.intValue());
                    sb.rollback();
                } catch (Exception | AssertionError e) {
                    try { sa.rollback(); } catch (Exception ignored) {}
                    try { sb.rollback(); } catch (Exception ignored) {}
                    throw e;
                }
            }
        } finally {
            try (Connection c = connect(); Statement s = c.createStatement()) {
                s.execute("DROP TABLE IF EXISTS less_mysql_lock_case");
            }
        }
    }

    @Test void mySqlPartialDialectSupportsLockPoliciesButRejectsOtherDialectOnlyFeatures() {
        RankMapper m = (RankMapper) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{RankMapper.class}, (proxy, method, args) -> {
                    if (method.isDefault()) return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                    throw new AssertionError("SQL must not be sent for rejected feature: " + method);
                });
        // MySQL dialect implements waitPolicy and changed; these build SQL without touching the connection proxy.
        assertTrue(m.select().where(RankRow::getId).eq(1L).forUpdate().skipLocked().preview().sql()
                .endsWith("FOR UPDATE SKIP LOCKED"));
        assertTrue(m.select().where(RankRow::getId).eq(1L).forUpdate().nowait().preview().sql()
                .endsWith("FOR UPDATE NOWAIT"));
        assertTrue(m.update().set(RankRow::getRank, 5).where(RankRow::getId).eq(1L)
                .ifChanged().preview().sql().contains("<=>"));

        assertThrows(UnsupportedOperationException.class,
                () -> m.select().where(RankRow::getLabel).ilike("1%"));
        assertThrows(UnsupportedOperationException.class,
                () -> m.select().distinctOn(RankRow::getRank));
        assertThrows(UnsupportedOperationException.class, () -> m.select().forNoKeyUpdate());
        assertThrows(UnsupportedOperationException.class,
                () -> m.update().set(RankRow::getRank, 1).where(RankRow::getId).eq(1L).returning());
        assertThrows(UnsupportedOperationException.class,
                () -> m.update().set(RankRow::getRank, 1).where(RankRow::getId).eq(1L).limit(1).execute());
        assertThrows(UnsupportedOperationException.class,
                () -> m.delete().where(RankRow::getId).eq(1L).limit(1).execute());
    }

    @Test void ifChangedUsesMysqlNullSafeComparisonAndSkipsAuditOnNoop() throws Exception {
        Configuration cfg = new Configuration(new Environment("mysql-ifchanged", new JdbcTransactionFactory(), new UnpooledDataSource()));
        cfg.addMapper(NoteMapper.class);
        var factory = new SqlSessionFactoryBuilder().build(cfg);

        try (Connection conn = connect()) {
            try (Statement s = conn.createStatement()) {
                s.execute("CREATE TEMPORARY TABLE less_mysql_ifchanged (id BIGINT PRIMARY KEY, note VARCHAR(32) NULL,"
                        + "qty INT NOT NULL, update_time TIMESTAMP NULL)");
            }
            conn.setAutoCommit(false);
            try (SqlSession session = factory.openSession(conn)) {
                NoteMapper m = session.getMapper(NoteMapper.class);
                NoteRow r1 = new NoteRow();
                r1.id = 1L; r1.note = null; r1.qty = 5;
                assertEquals(1, m.insert(r1));

                // NULL -> NULL is unchanged under <=>, so row count and update_time both stay untouched.
                assertEquals(0, m.update().setNull(NoteRow::getNote).where(NoteRow::getId).eq(1L).ifChanged().execute());
                assertEquals(0, m.update().set(NoteRow::getQty, 5).where(NoteRow::getId).eq(1L).ifChanged().execute());
                NoteRow afterNoop = m.findById(1L).orElseThrow();
                assertNull(afterNoop.updateTime);
                assertNull(afterNoop.note);

                // NULL -> value and value -> NULL are real changes.
                assertEquals(1, m.update().set(NoteRow::getNote, "abc").where(NoteRow::getId).eq(1L).ifChanged().execute());
                assertEquals(1, m.update().setNull(NoteRow::getNote).where(NoteRow::getId).eq(1L).ifChanged().execute());
                assertNull(m.findById(1L).orElseThrow().note);
                assertNotNull(m.findById(1L).orElseThrow().updateTime);
            }
        }
    }
}
