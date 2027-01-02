package io.github.tianmaoyu.less;

import io.github.tianmaoyu.less.plugin.SqlObserver;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.LongStream;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Real-database scenarios for core features shared by PostgreSQL and MySQL. */
class CrossDatabaseIntegrationTest {
    @Table("less_lock_scope")
    public static class LockRow {
        public Long id;
        public Integer qty;
        public LockRow() {}
        public Long getId() { return id; }
        public Integer getQty() { return qty; }
    }
    public interface LockMapper extends LessMapper<LockRow, Long> {}

    @Table("less_budget_item")
    public static class BudgetItem {
        public Long id;
        public Integer alpha, beta, gamma, delta, epsilon, zeta, eta, theta;
        public Long getId() { return id; }
        public Integer getAlpha() { return alpha; }
        public Integer getBeta() { return beta; }
        public Integer getGamma() { return gamma; }
        public Integer getDelta() { return delta; }
        public Integer getEpsilon() { return epsilon; }
        public Integer getZeta() { return zeta; }
        public Integer getEta() { return eta; }
        public Integer getTheta() { return theta; }
    }
    public interface BudgetMapper extends LessMapper<BudgetItem, Long> {
        @Override default int batchSize() { return 10_000; }
    }

    @Table("less_seek_item")
    public static class SeekItem {
        public Long id;
        public Integer warehouse;
        public Integer rankNo;
        public Long getId() { return id; }
        public Integer getWarehouse() { return warehouse; }
        public Integer getRankNo() { return rankNo; }
    }
    public interface SeekMapper extends LessMapper<SeekItem, Long> {}

    @Table("less_observer_item")
    public static class ObsItem {
        public Long id;
        public String label;
        public ObsItem() {}
        public ObsItem(long id, String label) { this.id = id; this.label = label; }
        public Long getId() { return id; }
        public String getLabel() { return label; }
    }
    public interface ObsMapper extends LessMapper<ObsItem, Long> {}

    private static Connection connect() throws SQLException {
        String url = System.getenv("LESS_JDBC_URL");
        assumeTrue(url != null && !url.isBlank(), "Specify LESS_JDBC_URL for database integration");
        return DriverManager.getConnection(url, System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"));
    }

    private static Configuration config() {
        var cfg = new Configuration(new Environment("it", new JdbcTransactionFactory(), new UnpooledDataSource()));
        cfg.addMapper(LockMapper.class);
        cfg.addMapper(BudgetMapper.class);
        cfg.addMapper(SeekMapper.class);
        cfg.addMapper(ObsMapper.class);
        return cfg;
    }

    @Test void forUpdateBypassesSessionCacheAndBlocksSecondTransaction() throws Exception {
        try (Connection setup = connect(); Statement ddl = setup.createStatement()) {
            ddl.execute("DROP TABLE IF EXISTS less_lock_scope");
            ddl.execute("CREATE TABLE less_lock_scope (id BIGINT PRIMARY KEY, qty INT NOT NULL)");
            ddl.execute("INSERT INTO less_lock_scope(id, qty) VALUES (1, 10)");
        }
        var factory = new SqlSessionFactoryBuilder().build(config());
        try (Connection connA = connect(); Connection connB = connect()) {
            connA.setAutoCommit(false);
            connB.setAutoCommit(false);
            try (SqlSession sa = factory.openSession(connA);
                 SqlSession sb = factory.openSession(connB)) {
                LockMapper a = sa.getMapper(LockMapper.class);
                LockMapper b = sb.getMapper(LockMapper.class);
                assertEquals(10, a.select().where(LockRow::getId).eq(1L).one().orElseThrow().qty.intValue());
                assertEquals(1, b.update().set(LockRow::getQty, 20).where(LockRow::getId).eq(1L).execute());
                sb.commit();

                // Plain select in the same SqlSession is still served from MyBatis' local cache.
                assertEquals(10, a.select().where(LockRow::getId).eq(1L).one().orElseThrow().qty.intValue());
                // Locking read must go to the database and return the latest committed row.
                assertEquals(20, a.select().where(LockRow::getId).eq(1L).forUpdate().one().orElseThrow().qty.intValue());

                // While session A holds the FOR UPDATE lock on id=1, another transaction must wait for it.
                ExecutorService pool = Executors.newSingleThreadExecutor();
                CountDownLatch done = new CountDownLatch(1);
                ConcurrentLinkedQueue<Object> outcome = new ConcurrentLinkedQueue<>();
                try {
                    pool.submit(() -> {
                        try {
                            Integer qty;
                            try (Connection connC = connect(); SqlSession sc = factory.openSession(connC)) {
                                connC.setAutoCommit(false);
                                var row = sc.getMapper(LockMapper.class)
                                        .select().where(LockRow::getId).eq(1L).forUpdate().one();
                                qty = row.orElseThrow().qty;
                                sc.rollback();
                            }
                            outcome.add(qty);
                        } catch (Exception e) {
                            outcome.add(e);
                        } finally {
                            done.countDown();
                        }
                    });
                    assertFalse(done.await(400, TimeUnit.MILLISECONDS), "Second locker should be blocked by row lock");
                } finally {
                    sa.rollback(); // Release the lock on session A.
                }
                assertTrue(done.await(5, TimeUnit.SECONDS), "Blocked locker should complete after lock release");
                pool.shutdownNow();
                assertEquals(1, outcome.size());
                assertInstanceOf(Integer.class, outcome.peek(), "Unexpected result: " + outcome.peek());
                assertEquals(20, ((Integer) outcome.peek()).intValue());
            }
        } finally {
            try (Connection c = connect(); Statement s = c.createStatement()) {
                s.execute("DROP TABLE IF EXISTS less_lock_scope");
            }
        }
    }

    @Test void sqlObserverReportsJdbcSuccessFailureAndIgnoresBrokenSink() throws Exception {
        var cfg = config();
        List<SqlObserver.Measurement> measured = new CopyOnWriteArrayList<>();
        cfg.addInterceptor(new SqlObserver(measured::add));
        cfg.addInterceptor(new SqlObserver(m -> { throw new IllegalStateException("metrics backend down"); }));
        var factory = new SqlSessionFactoryBuilder().build(cfg);

        try (Connection conn = connect()) {
            try (Statement ddl = conn.createStatement()) {
                ddl.execute("CREATE TEMPORARY TABLE less_observer_item (id BIGINT PRIMARY KEY, label VARCHAR(32))");
            }
            conn.setAutoCommit(false);
            try (SqlSession session = factory.openSession(conn)) {
                ObsMapper m = session.getMapper(ObsMapper.class);
                int beforePreview = measured.size();
                m.select().where(ObsItem::getId).eq(1L).preview();
                assertEquals(beforePreview, measured.size(), "SQL preview must not emit JDBC measurements");

                assertEquals(1, m.insert(new ObsItem(1L, "alpha")));
                var inserted = measured.get(measured.size() - 1);
                assertEquals("update", inserted.method());
                assertTrue(inserted.success());
                assertEquals(1, inserted.rows());
                assertEquals(2, inserted.parameters());
                assertTrue(inserted.nanos() >= 0);
                assertNotNull(inserted.statementId());
                assertTrue(inserted.statementId().endsWith(".lessInsert"), inserted.statementId());

                List<ObsItem> found = m.select().where(ObsItem::getId).ge(0L).list();
                var queried = measured.get(measured.size() - 1);
                assertEquals("query", queried.method());
                assertTrue(queried.success());
                assertEquals(found.size(), queried.rows());
                assertEquals(1, queried.parameters());
                assertNotNull(queried.statementId());
                assertTrue(queried.statementId().endsWith(".lessRows"), queried.statementId());
                assertNull(new SqlObserver.Measurement("query", 0, 1L, 1, true).statementId());

                // A failing insert against a real constraint still notifies the sink and propagates the SQL error.
                int countBeforeFailure = measured.size();
                assertThrows(PersistenceException.class, () -> m.insert(new ObsItem(1L, "duplicate")));
                assertEquals(countBeforeFailure + 1, measured.size());
                var failed = measured.get(measured.size() - 1);
                assertFalse(failed.success());
                assertEquals(-1, failed.rows());
                assertEquals("update", failed.method());
                assertNotNull(failed.statementId());
                assertTrue(failed.statementId().endsWith(".lessInsert"), failed.statementId());

                // Rollback recovers the session and the observer still observes subsequent statements.
                session.rollback();
                assertEquals(1, m.insert(new ObsItem(2L, "after rollback")));
                session.rollback();
            }
        }
    }

    @Test void parameterBudgetShrinksInsertAndBatchUpdateChunks() throws Exception {
        try (Connection conn = connect()) {
            try (Statement ddl = conn.createStatement()) {
                ddl.execute("CREATE TEMPORARY TABLE less_budget_item (id BIGINT PRIMARY KEY,"
                        + "alpha INT, beta INT, gamma INT, delta INT, epsilon INT, zeta INT, eta INT, theta INT)");
            }
            conn.setAutoCommit(false);
            try (SqlSession session = new SqlSessionFactoryBuilder().build(config()).openSession(conn)) {
                BudgetMapper m = session.getMapper(BudgetMapper.class);
                var rows = LongStream.rangeClosed(1, 4000).mapToObj(i -> {
                    var item = new BudgetItem();
                    item.id = i;
                    item.alpha = 1; item.beta = 2; item.gamma = 3; item.delta = 4;
                    item.epsilon = 5; item.zeta = 6; item.eta = 7; item.theta = 8;
                    return item;
                }).toList();

                var insert = m.insertInto(BudgetItem::getId, BudgetItem::getAlpha, BudgetItem::getBeta,
                        BudgetItem::getGamma, BudgetItem::getDelta, BudgetItem::getEpsilon,
                        BudgetItem::getZeta, BudgetItem::getEta, BudgetItem::getTheta).values(rows);
                var insertPreview = insert.preview();
                assertTrue(insertPreview.size() > 1, "Configured batchSize exceeds placeholder budget and must shrink");
                for (SqlPreview chunk : insertPreview) assertTrue(chunk.parameters().size() <= 30_000);
                assertEquals(4000, insert.execute());
                assertEquals(4000, m.select().count());
                assertEquals(8, m.findById(4000L).orElseThrow().theta.intValue());

                var update = m.updateFrom(rows).on(BudgetItem::getId, BudgetItem::getId)
                        .set(BudgetItem::getAlpha, r -> 11).set(BudgetItem::getBeta, r -> 12)
                        .set(BudgetItem::getGamma, r -> 13).set(BudgetItem::getDelta, r -> 14)
                        .set(BudgetItem::getEpsilon, r -> 15).set(BudgetItem::getZeta, r -> 16)
                        .set(BudgetItem::getEta, r -> 17).set(BudgetItem::getTheta, r -> 18);
                var updatePreview = update.preview();
                assertTrue(updatePreview.size() > 1, "CASE batch update must shrink to fit parameter budget");
                for (SqlPreview chunk : updatePreview) assertTrue(chunk.parameters().size() <= 30_000);
                assertEquals(4000, update.execute());
                assertEquals(18, m.findById(1L).orElseThrow().theta.intValue());
                assertEquals(18, m.findById(4000L).orElseThrow().theta.intValue());
            }
        }
    }

    @Test void multiColumnSeekTraversesTiesAcrossPages() throws Exception {
        try (Connection conn = connect()) {
            try (Statement ddl = conn.createStatement()) {
                ddl.execute("CREATE TEMPORARY TABLE less_seek_item (id BIGINT PRIMARY KEY, warehouse INT NOT NULL, rank_no INT NOT NULL)");
            }
            conn.setAutoCommit(false);
            try (SqlSession session = new SqlSessionFactoryBuilder().build(config()).openSession(conn)) {
                SeekMapper m = session.getMapper(SeekMapper.class);
                // Deliberately duplicate warehouse and rank_no values across rows.
                for (int i = 1; i <= 17; i++) {
                    SeekItem item = new SeekItem();
                    item.id = (long) i;
                    item.warehouse = (i % 3) + 1;
                    item.rankNo = (i % 4) + 10;
                    assertEquals(1, m.insert(item));
                }

                var q1 = m.select().where(SeekItem::getId).ge(1L)
                        .orderBy(SeekItem::getWarehouse).asc()
                        .orderBy(SeekItem::getRankNo).desc()
                        .orderBy(SeekItem::getId).desc();
                List<Long> expected1 = q1.list().stream().map(r -> r.id).toList();
                assertEquals(17, expected1.size());
                assertSeekMatches(q1, 3, expected1);
                assertSeekMatches(q1, 5, expected1);

                var q2 = m.select().where(SeekItem::getWarehouse).ge(1)
                        .orderByDesc(SeekItem::getWarehouse)
                        .orderByAsc(SeekItem::getRankNo)
                        .orderByDesc(SeekItem::getId);
                assertSeekMatches(q2, 4, q2.list().stream().map(r -> r.id).toList());
            }
        }
    }

    private static void assertSeekMatches(Query<SeekItem> query, int pageSize, List<Long> expected) {
        List<Long> seen = new ArrayList<>();
        List<?> cursor = null;
        int guard = 0;
        while (true) {
            CursorPage<SeekItem, List<Object>> page = query.seek(cursor, pageSize);
            page.records().forEach(r -> seen.add(r.id));
            assertTrue(++guard < 50, "Cursor must make progress");
            if (!page.hasNext()) {
                assertNull(page.nextCursor());
                break;
            }
            assertFalse(page.records().isEmpty(), "Non-final page must not be empty");
            cursor = page.nextCursor();
        }
        assertEquals(expected, seen, "Seek pages must reproduce full sorted result without duplicates or gaps");
    }
}
