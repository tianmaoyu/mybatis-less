package io.github.tianmaoyu.less.pg;

import io.github.tianmaoyu.less.*;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PgStatementsTest {
    @Table("less_job")
    public static class Job {
        public Long id;
        public String code;
        public Integer warehouse;
        public Integer qty;
        public Integer revision;
        public Long updateId;
        public LocalDateTime updateTime;
        public Long getId() { return id; }
        public String getCode() { return code; }
        public Integer getWarehouse() { return warehouse; }
        public Integer getQty() { return qty; }
        public Integer getRevision() { return revision; }
    }
    public interface Jobs extends PgMapper<Job, Long> {
        @Override default FillRules fillRules() { return FillRules.audit(() -> 51L, () -> "Ada"); }
        @Override default int batchSize() { return 2; }
    }
    public interface BulkJobs extends Jobs {
        @Override default int batchSize() { return 500; }
    }
    private static final String TABLE = "less_job (id bigint PRIMARY KEY, code text, warehouse int, qty int,"
            + "revision int DEFAULT 0, update_id bigint, update_time timestamp, UNIQUE (warehouse,code))";
    private static final String DATA = "INSERT INTO less_job(id,code,warehouse,qty) VALUES"
            + " (1,'Box',1,8),(2,'BOX-2',1,12),(3,'box',2,4),(4,NULL,2,4)";

    private Connection connect() throws SQLException {
        String url = System.getenv("LESS_JDBC_URL");
        assumeTrue(url != null && url.startsWith("jdbc:postgresql:"));
        return DriverManager.getConnection(url, System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"));
    }

    private SqlSession session(Connection conn) throws SQLException {
        var cfg = new Configuration(new Environment("pg", new JdbcTransactionFactory(), new UnpooledDataSource()));
        cfg.addMapper(Jobs.class);
        cfg.addMapper(BulkJobs.class);
        conn.setAutoCommit(false);
        return new SqlSessionFactoryBuilder().build(cfg).openSession(conn);
    }

    private SqlSession fixture() throws SQLException {
        Connection conn = connect();
        try (Statement s = conn.createStatement()) {
            s.execute("CREATE TEMPORARY TABLE " + TABLE);
            s.execute(DATA);
            return session(conn);
        } catch (RuntimeException | SQLException e) {
            conn.close();
            throw e;
        }
    }

    private static Job job(long id, String code, int warehouse, Integer qty, Integer revision) {
        Job row = new Job();
        row.id = id;
        row.code = code;
        row.warehouse = warehouse;
        row.qty = qty;
        row.revision = revision;
        return row;
    }

    @Test void compareValuesAndUnnestOnSameRows() throws Exception {
        try (var session = fixture()) {
            var m = session.getMapper(BulkJobs.class);
            var rows = java.util.stream.IntStream.range(10, 5010)
                    .mapToObj(i -> job(i, "item" + i, 1, i, 0)).toList();
            var values = m.insertInto().values(rows);
            var arrays = m.insertInto().values(rows).unnest();
            assertEquals(2500, values.preview().get(0).parameters().size());
            assertEquals(5, arrays.preview().get(0).parameters().size());
            long[][] timings = new long[2][10];
            for (int i = -2; i < 10; i++) {
                for (int pass = 0; pass < 2; pass++) {
                    int mode = (i + pass) & 1;
                    long start = System.nanoTime();
                    assertEquals(rows.size(), (mode == 0 ? values : arrays).execute());
                    long elapsed = System.nanoTime() - start;
                    assertEquals(5004, m.select().count());
                    session.rollback();
                    if (i >= 0) timings[mode][i] = elapsed;
                }
            }
            for (int mode = 0; mode < 2; mode++) {
                var samples = timings[mode];
                Arrays.sort(samples);
                System.out.printf(Locale.ROOT, "LESS_BENCH pg %s rows=5000 chunk=500 runs=10 median_ms=%.2f max_ms=%.2f%n",
                        mode == 0 ? "values" : "unnest", (samples[4] + samples[5]) / 2e6, samples[9] / 1e6);
            }
        }
    }

    @Test void largeMembershipAndArrayInsertsUseOneBindPerColumn() throws Exception {
        try (var session = fixture()) {
            var m = session.getMapper(Jobs.class);
            List<Long> ids = java.util.stream.LongStream.rangeClosed(1, 30001).boxed().toList();
            var q = m.select().where(Job::getId).in(ids);
            assertTrue(q.preview().sql().contains("= ANY(?)"));
            assertEquals(1, q.preview().parameters().size());
            assertEquals(4, q.count());
            assertEquals(4, m.findByIds(ids).size());
            assertEquals(0, m.select().where(Job::getId).notIn(ids).count());
            var rows = List.of(job(1,"Box",1,11,0), job(5,null,1,2,0), job(6,"J",3,1,0));
            var upsert = m.insertInto().values(rows).unnest().onConflict(Job::getId)
                    .doUpdate(Job::getQty).increment(Job::getRevision, 1).where(Job::getRevision).eqExcluded();
            assertEquals(2, upsert.preview().size());
            assertTrue(upsert.preview().get(0).sql().contains("SELECT * FROM UNNEST"));
            assertEquals(3, upsert.returning().size());
            assertEquals(11, m.findById(1L).orElseThrow().qty.intValue());
            assertEquals(2, upsert.execute());
            assertNull(m.findById(5L).orElseThrow().code);
        }
    }

    @Test void changedBatchReturnsOnlyActualChangesAndSkipsAudit() throws Exception {
        try (var session = fixture()) {
            var m = session.getMapper(Jobs.class);
            var rows = List.of(job(1,"Box",1,8,0), job(2,"Y",1,7,0), job(3,"Z",2,6,0));
            var write = m.update(rows).set(Job::getQty).increment(Job::getRevision, 1)
                    .where(Job::getRevision).eq(Job::getRevision).ifChanged();
            assertEquals(Set.of(2L,3L), new HashSet<>(write.returning(Job::getId)));
            assertNull(m.findById(1L).orElseThrow().updateTime);
            assertTrue(write.unnest().returning().isEmpty());
            assertEquals(1, m.findById(2L).orElseThrow().revision.intValue());
            assertThrows(IllegalStateException.class, () -> m.delete().limit(2).execute());
            assertThrows(IllegalStateException.class, () -> m.delete().where(Job::getQty).gt(0).skipLocked().execute());
            assertEquals(2, m.delete().where(Job::getQty).gt(0).orderBy(Job::getId).desc().limit(2).execute());
            assertEquals(2, m.select().count());
        }
    }

    @Test void upsertCombinesReplacementAdditionAndStoredRowFiltersAcrossChunks() throws Exception {
        try (SqlSession session = fixture()) {
            Jobs m = session.getMapper(Jobs.class);
            var rows = List.of(job(1, "A", 1, 3, 0), job(2, "B", 1, 2, 0),
                    job(3, "C", 2, 2, 0), job(5, "D", 2, 20, 0));
            var sql = m.insertInto().values(rows).onConflict(Job::getId)
                    .doUpdate(Job::getCode).increment(Job::getQty)
                    .where(Job::getWarehouse).eq(1).and(Job::getQty).lt(10)
                    .and(Job::getCode).ne("O'Reilly").ifChanged();
            var preview = sql.preview();
            assertEquals(2, preview.size());
            for (var p : preview) {
                assertTrue(p.sql().contains("qty = _less_target.qty + EXCLUDED.qty"));
                assertFalse(p.sql().contains("O'Reilly"));
                assertEquals(List.of(1, 10, "O'Reilly"), p.parameters().subList(
                        p.parameters().size() - 3, p.parameters().size()));
            }
            var saved = sql.returning();
            assertEquals(Set.of(1L, 5L), new HashSet<>(saved.stream().map(j -> j.id).toList()));
            var first = m.findById(1L).orElseThrow();
            assertEquals("A", first.code);
            assertEquals(11, first.qty.intValue());
            assertEquals(51L, first.updateId.longValue());
            assertNull(m.findById(2L).orElseThrow().updateTime);
            assertNull(m.findById(3L).orElseThrow().updateId);
            var inserted = m.findById(5L).orElseThrow();
            assertEquals(20, inserted.qty.intValue());
            assertNull(inserted.updateTime);
            session.rollback();
            assertEquals(8, m.findById(1L).orElseThrow().qty.intValue());
        }
    }

    @Test void upsertOnlyChangesBusinessValuesBeforeAdvancingOptimisticVersion() throws Exception {
        try (SqlSession session = fixture()) {
            Jobs m = session.getMapper(Jobs.class);
            var rows = List.of(job(1, "Box", 1, 0, 0), job(2, "BOX-2", 1, 7, 1),
                    job(3, "box", 2, 1, 0), job(4, null, 2, 0, 0));
            var write = m.insertInto().values(rows).onConflict(Job::getId)
                    .doUpdate(Job::getCode).increment(Job::getQty).increment(Job::getRevision, 1)
                    .where(Job::getRevision).eqExcluded().ifChanged();
            assertEquals(1, write.execute());
            assertEquals(0, write.execute());
            for (long id : List.of(1L, 2L, 4L)) {
                var skipped = m.findById(id).orElseThrow();
                assertNull(skipped.updateTime);
                assertNull(skipped.updateId);
                assertEquals(0, skipped.revision.intValue());
            }
            var saved = m.findById(3L).orElseThrow();
            assertEquals(5, saved.qty.intValue());
            assertEquals(1, saved.revision.intValue());
            assertEquals(1, m.insertInto().values(job(4, "D", 2, 4, 0)).onConflict(Job::getId)
                    .doUpdate(Job::getCode).where(Job::getCode).isNull().ifChanged().execute());
        }
    }

    @Test void upsertComparisonAloneDoesNotAdvanceRevision() throws Exception {
        try (SqlSession session = fixture()) {
            Jobs m = session.getMapper(Jobs.class);
            var write = m.insertInto().onConflict(Job::getId).doUpdate(Job::getQty)
                    .where(Job::getRevision).eqExcluded();
            assertEquals(1, write.values(job(1, "Box", 1, 9, 0)).execute());
            assertEquals(0, write.values(job(1, "Box", 1, 10, 1)).execute());
            var row = m.findById(1L).orElseThrow();
            assertEquals(9, row.qty.intValue());
            assertEquals(0, row.revision.intValue());
        }
    }

    @Test void upsertTracksNewestSourceRevisionEvenWhenPayloadIsUnchanged() throws Exception {
        try (SqlSession session = fixture()) {
            Jobs m = session.getMapper(Jobs.class);
            var write = m.insertInto().onConflict(Job::getWarehouse, Job::getCode)
                    .doUpdate(Job::getQty).ifNewer(Job::getRevision).ifChanged();
            var saved = write.values(job(10, "Box", 1, 8, 3)).returning().get(0);
            assertEquals(1L, saved.id.longValue());
            assertEquals(3, saved.revision.intValue());
            assertTrue(write.values(job(11, "Box", 1, 99, 2)).returning().isEmpty());
            assertEquals(0, write.values(job(12, "Box", 1, 99, 3)).execute());
            assertEquals(8, m.findById(1L).orElseThrow().qty.intValue());
            assertEquals(1, write.values(job(13, "Box", 1, 10, 4)).execute());
            assertEquals(10, m.findById(1L).orElseThrow().qty.intValue());
        }
    }

    @Test void upsertValidatesAllChunksBeforeWriting() throws Exception {
        try (SqlSession session = fixture()) {
            Jobs m = session.getMapper(Jobs.class);
            var a = job(10, "Box", 1, 1, 0);
            var b = job(11, "BOX-2", 1, 1, 0);
            var write = m.insertInto().onConflict(Job::getWarehouse, Job::getCode)
                    .doUpdate().increment(Job::getQty).increment(Job::getRevision, 1)
                    .where(Job::getRevision).eqExcluded();
            assertThrows(IllegalArgumentException.class, () -> write.values(List.of(a, b, job(12, "Box", 1, 1, 0))).execute());
            assertThrows(IllegalArgumentException.class, () -> write.values(List.of(a, b, job(12, "C", 1, null, 0))).execute());
            assertThrows(IllegalArgumentException.class, () -> write.values(List.of(a, b, job(12, "C", 1, 1, null))).execute());
            assertNull(m.findById(1L).orElseThrow().updateTime);
            assertThrows(IllegalArgumentException.class, () -> m.insertInto().values(a).onConflict(Job::getId)
                    .doUpdate(Job::getQty).increment(Job::getRevision, 1).ifNewer(Job::getRevision).preview());
            assertThrows(IllegalStateException.class, () -> m.insertInto().onConflict(Job::getId).doNothing().ifChanged());
            assertThrows(IllegalArgumentException.class, () -> m.insertInto().values(a).onConflict(Job::getId)
                    .doUpdate(Job::getQty).increment(Job::getQty).preview());
            assertThrows(IllegalArgumentException.class, () -> m.insertInto().values(a).onConflict(Job::getWarehouse)
                    .doUpdate().increment(Job::getWarehouse).preview());
            assertThrows(IllegalArgumentException.class, () -> m.insertInto(Job::getId, Job::getQty).values(a)
                    .onConflict(Job::getId).doUpdate(Job::getQty).increment(Job::getRevision, 1)
                    .where(Job::getRevision).eqExcluded().preview());
            var unfinished = m.insertInto().values(a).onConflict(Job::getId).doUpdate(Job::getQty);
            unfinished.where(Job::getCode);
            assertThrows(IllegalStateException.class, unfinished::execute);
            assertEquals(2, write.values(List.of(a, b)).execute());
        }
    }

    @Test void returningAndChangeDetection() throws Exception {
        try (SqlSession session = fixture()) {
            Jobs m = session.getMapper(Jobs.class);
            assertEquals(0, m.update().set(Job::getCode, "Box").where(Job::getId).eq(1L).ifChanged().execute());
            assertNull(m.findById(1L).orElseThrow().updateTime);
            assertTrue(m.update().setNull(Job::getCode).where(Job::getId).eq(4L).ifChanged().returning().isEmpty());
            Job saved = m.update().set(Job::getQty).minus(3).where(Job::getId).eq(1L)
                    .and(Job::getQty).ge(3).ifChanged().returningOne().orElseThrow();
            assertEquals(5, saved.qty.intValue());
            assertEquals(51L, saved.updateId.longValue());
            assertNotNull(saved.updateTime);
            assertEquals(5, m.findById(1L).orElseThrow().qty.intValue());
            assertEquals(List.of(4L), m.update().set(Job::getCode, "New").set(Job::getQty, 4)
                    .where(Job::getId).eq(4L).ifChanged().returning(Job::getId));
            assertEquals(Collections.singletonList(null), m.update().setNull(Job::getCode).where(Job::getId).eq(4L)
                    .ifChanged().returning(Job::getCode));
            assertThrows(IllegalStateException.class, () -> m.update().setNull(Job::getCode).returning());
            assertThrows(IllegalStateException.class, () -> m.delete().where(Job::getId).eq(1L)
                    .or(Job::getWarehouse).eq(2).returningOne());
            assertEquals(4, m.select().count());
            assertEquals("Box", m.delete().where(Job::getId).eq(1L).returningOne().orElseThrow().code);
            assertTrue(m.delete().where(Job::getId).eq(1L).returningOne().isEmpty());
            assertEquals(Set.of(3L,4L), new HashSet<>(m.delete().where(Job::getWarehouse).eq(2).returning(Job::getId)));
            session.rollback();
            assertEquals(4, m.select().count());
            assertEquals(8, m.findById(1L).orElseThrow().qty.intValue());
        }
    }

    @Test void groupWinnersAndBoundPatterns() throws Exception {
        try (SqlSession session = fixture()) {
            Jobs m = session.getMapper(Jobs.class);
            var q = m.select().distinctOn(Job::getWarehouse).orderBy(Job::getQty).desc();
            assertEquals(List.of(2L,3L), q.list().stream().map(r -> r.id).toList());
            assertEquals(2, q.count());
            assertEquals(3L, q.page(2,1).records().get(0).id.longValue());
            assertEquals(List.of("box","BOX-2"), m.select(Job::getCode).distinctOn(Job::getWarehouse)
                    .where(Job::getCode).ilike("BoX%").orderByDesc(Job::getWarehouse).orderByDesc(Job::getQty).values());
            var pattern = "x%' OR TRUE --";
            var match = m.select().where(Job::getCode).ilike(pattern);
            assertEquals(List.of(pattern), match.preview().parameters());
            assertEquals(0, match.count());
            assertEquals(3, m.select().where(Job::getCode).ilike("%box%").count());
            assertThrows(IllegalStateException.class, () -> q.forUpdate().list());
            assertThrows(IllegalStateException.class, () -> m.select().skipLocked());
            assertThrows(IllegalStateException.class, () -> m.select().forUpdate().skipLocked().nowait());
            assertThrows(IllegalStateException.class, () -> m.select().forUpdate().skipLocked().slice(1,1));
        }
    }

    private record Line(int warehouse, String code, int qty, int version) {}
    private record Rule(long id, String code, String blocked, int low, int high, int amount) {}

    @Test void sameRowFiltersWithValuesAndUnnest() throws Exception {
        try (SqlSession session = fixture()) {
            Jobs m = session.getMapper(Jobs.class);
            var rules = List.of(new Rule(1, "Box", "X", 8, 10, 2),
                    new Rule(2, "BOX-2", "BOX-2", 11, 12, 2),
                    new Rule(3, "box", "X", 3, 4, 1),
                    new Rule(4, "x' OR TRUE --", "X", 3, 5, 1));
            for (boolean unnest : List.of(false, true)) {
                var batch = m.updateFrom(rules).on(Job::getId, Rule::id)
                        .where(Job::getCode).eq(Rule::code)
                        .and(Job::getCode).ne(Rule::blocked)
                        .and(Job::getQty).gt(Rule::amount)
                        .and(Job::getQty).ge(Rule::low)
                        .and(Job::getRevision).lt(Rule::amount)
                        .and(Job::getQty).le(Rule::high)
                        .and(Job::getQty).between(Rule::low, Rule::high)
                        .set(Job::getQty).minus(Rule::amount)
                        .and(Job::getWarehouse).eq(1).or(Job::getWarehouse).eq(2);
                if (unnest) batch.unnest();
                var sql = batch.preview();
                assertEquals(2, sql.size());
                assertTrue(sql.get(0).sql().contains(unnest ? "FROM UNNEST" : "FROM (VALUES"));
                assertFalse(sql.get(1).sql().contains("OR TRUE"));
                assertEquals(2, batch.execute());
                var first = m.findById(1L).orElseThrow();
                var third = m.findById(3L).orElseThrow();
                assertEquals(6, first.qty.intValue());
                assertEquals(3, third.qty.intValue());
                assertNotNull(first.updateTime);
                assertEquals(first.updateTime, third.updateTime);
                assertNull(m.findById(2L).orElseThrow().updateTime);
                assertNull(m.findById(4L).orElseThrow().updateTime);
                session.rollback();
                assertThrows(BatchCountMismatchException.class, batch::executeOrThrow);
                session.rollback();
                assertEquals(8, m.findById(1L).orElseThrow().qty.intValue());
            }
        }
    }

    @Test void valuesBatchPreservesGuardsAndTypedNulls() throws Exception {
        try (SqlSession session = fixture()) {
            Jobs m = session.getMapper(Jobs.class);
            var input = List.of(new Line(1,"Box",3,0), new Line(1,"BOX-2",2,1), new Line(2,"box",20,0));
            var batch = m.updateFrom(input).on(Job::getWarehouse, Line::warehouse).on(Job::getCode, Line::code)
                    .decrementIfEnough(Job::getQty, Line::qty).increment(Job::getRevision, 1)
                    .where(Job::getRevision).eq(Line::version)
                    .and(Job::getWarehouse).eq(1).or(Job::getWarehouse).eq(2);
            assertEquals(2, batch.preview().size());
            assertTrue(batch.preview().get(0).sql().contains("FROM (VALUES"));
            assertFalse(batch.preview().get(0).sql().contains("CASE"));
            assertEquals(1, batch.execute());
            var changed = m.findById(1L).orElseThrow();
            assertEquals(5, changed.qty.intValue());
            assertEquals(1, changed.revision.intValue());
            assertNotNull(changed.updateTime);
            assertNull(m.findById(2L).orElseThrow().updateTime);
            assertNull(m.findById(3L).orElseThrow().updateId);
            assertThrows(BatchCountMismatchException.class, batch::executeOrThrow);
            session.rollback();
            assertEquals(2, m.updateFrom(List.of(1L,2L)).on(Job::getId, id -> id)
                    .set(Job::getQty, id -> null).executeOrThrow());
            assertNull(m.findById(1L).orElseThrow().qty);
            assertEquals(4, m.findById(3L).orElseThrow().qty.intValue());
            assertThrows(IllegalArgumentException.class, () -> m.updateFrom(List.of(2L,2L))
                    .on(Job::getId, id -> id).set(Job::getQty, id -> 7).execute());
        }
    }

    @Test void unnestBindsColumnsInOrderAndPreservesChecksAcrossChunks() throws Exception {
        try (SqlSession session = fixture()) {
            Jobs m = session.getMapper(Jobs.class);
            var rows = List.of(new Line(1,"Box",2,0), new Line(1,"BOX-2",3,0), new Line(2,"box",1,0));
            var update = m.updateFrom(rows).unnest()
                    .on(Job::getWarehouse, Line::warehouse).on(Job::getCode, Line::code)
                    .decrementIfEnough(Job::getQty, Line::qty).increment(Job::getRevision, 1)
                    .where(Job::getRevision).eq(Line::version)
                    .and(Job::getWarehouse).ge(1);
            var preview = update.preview();
            assertEquals(2, preview.size());
            assertEquals(preview.get(0).sql(), preview.get(1).sql());
            assertTrue(preview.get(0).sql().contains("FROM UNNEST(?, ?, ?, ?)"));
            assertFalse(preview.get(0).sql().contains("BOX-2"));
            assertEquals(8, preview.get(0).parameters().size()); // 1 increment, 2 audit values, 4 arrays, 1 filter
            assertArrayEquals(new String[]{"Box","BOX-2"}, (String[]) preview.get(0).parameters().get(4));
            assertArrayEquals(new Integer[]{1}, (Integer[]) preview.get(1).parameters().get(5));
            assertEquals(3, update.executeOrThrow());
            var first = m.findById(1L).orElseThrow();
            var last = m.findById(3L).orElseThrow();
            assertEquals(6, first.qty.intValue());
            assertEquals(9, m.findById(2L).orElseThrow().qty.intValue());
            assertEquals(3, last.qty.intValue());
            assertEquals(1, last.revision.intValue());
            assertEquals(51L, last.updateId.longValue());
            assertEquals(first.updateTime, last.updateTime);
            assertEquals(0, update.execute()); // stale versions
            session.rollback();
            var invalid = List.of(new Line(1,"Box",1,0), new Line(1,"BOX-2",1,0), new Line(2,"box",9,0));
            var strict = m.updateFrom(invalid).on(Job::getWarehouse, Line::warehouse).on(Job::getCode, Line::code)
                    .decrementIfEnough(Job::getQty, Line::qty).unnest();
            assertThrows(BatchCountMismatchException.class, strict::executeOrThrow);
            session.rollback();
            assertEquals(8, m.findById(1L).orElseThrow().qty.intValue());
            assertNull(m.findById(1L).orElseThrow().updateTime);
        }
    }

    @Test void unnestPreservesNullsAndRejectsDuplicateKeysBeforeWriting() throws Exception {
        try (SqlSession session = fixture()) {
            Jobs m = session.getMapper(Jobs.class);
            assertEquals(0, m.updateFrom(List.<Long>of()).unnest().on(Job::getId, v -> v)
                    .set(Job::getQty, v -> 5).execute());
            assertThrows(IllegalArgumentException.class, () -> m.updateFrom(List.of(1L,2L,1L))
                    .on(Job::getId, v -> v).set(Job::getQty, v -> 5).unnest().execute());
            assertNull(m.findById(1L).orElseThrow().updateId);
            String special = "O'Reilly, {齿轮} \"A\" \\ B";
            assertEquals(2, m.updateFrom(List.of(1L, 2L, 3L)).on(Job::getId, v -> v)
                    .set(Job::getQty, v -> null).set(Job::getCode, v -> v == 1L ? special : null)
                    .unnest().where(Job::getWarehouse).eq(1).execute());
            var one = m.findById(1L).orElseThrow();
            assertEquals(special, one.code);
            assertNull(one.qty);
            assertNull(m.findById(2L).orElseThrow().code);
            assertNull(m.findById(2L).orElseThrow().qty);
            assertNull(m.findById(3L).orElseThrow().updateId);
        }
    }

    @Test void concurrentWorkersClaimEveryTaskOnce() throws Exception {
        String schema = "less_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection admin = connect(); Statement ddl = admin.createStatement()) {
            ddl.execute("CREATE SCHEMA " + schema);
            var workers = Executors.newFixedThreadPool(4);
            try {
                ddl.execute("CREATE TABLE " + schema + "." + TABLE);
                ddl.execute("INSERT INTO " + schema + ".less_job (id, qty) SELECT n, n % 5 FROM generate_series(1,1000) n");
                var ready = new CyclicBarrier(4);
                var results = new ArrayList<Future<List<Long>>>();
                for (int i = 0; i < 4; i++) results.add(workers.submit(() -> {
                    try (var worker = session(connect()); var setup = worker.getConnection().createStatement()) {
                        setup.execute("SET search_path TO " + schema);
                        setup.execute("SET statement_timeout = '5s'");
                        var m = worker.getMapper(Jobs.class);
                        var claim = m.update().increment(Job::getRevision, 1).where(Job::getRevision).eq(0)
                                .orderBy(Job::getQty).desc().orderBy(Job::getId).asc().limit(13).skipLocked();
                        var seen = new ArrayList<Long>();
                        ready.await(10, TimeUnit.SECONDS);
                        while (seen.size() <= 1000) {
                            var ids = claim.returning(Job::getId);
                            assertTrue(ids.size() <= 13);
                            worker.commit();
                            if (ids.isEmpty()) return seen;
                            seen.addAll(ids);
                        }
                        throw new IllegalStateException("Repeated claims");
                    }
                }));
                var ids = new HashSet<Long>();
                for (var result : results)
                    for (Long id : result.get(30, TimeUnit.SECONDS)) assertTrue(ids.add(id), "Duplicate claim " + id);
                assertEquals(1000, ids.size());
                try (var rs = ddl.executeQuery("SELECT count(*) FROM " + schema + ".less_job WHERE revision = 1")) {
                    assertTrue(rs.next());
                    assertEquals(1000, rs.getInt(1));
                }
            } finally {
                workers.shutdownNow();
                workers.awaitTermination(10, TimeUnit.SECONDS);
                ddl.execute("DROP TABLE IF EXISTS " + schema + ".less_job");
                ddl.execute("DROP SCHEMA " + schema);
            }
        }
    }

    @Test void twoSessionsSkipOrRejectLockedRows() throws Exception {
        // A temporary table is session-local. Use a unique schema visible to both workers.
        String schema = "less_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection admin = connect(); Statement ddl = admin.createStatement()) {
            ddl.execute("CREATE SCHEMA " + schema);
            try {
                ddl.execute("CREATE TABLE " + schema + "." + TABLE);
                ddl.execute(DATA.replace("less_job", schema + ".less_job"));
                try (SqlSession first = session(connect()); SqlSession second = session(connect())) {
                    for (var worker : List.of(first, second)) {
                        try (Statement s = worker.getConnection().createStatement()) {
                            s.execute("SET LOCAL search_path TO " + schema);
                            s.execute("SET LOCAL lock_timeout = '3s'");
                        }
                    }
                    Jobs a = first.getMapper(Jobs.class), b = second.getMapper(Jobs.class);
                    assertEquals(1L, a.select().where(Job::getId).eq(1L).forUpdate().one().orElseThrow().id.longValue());
                    var claimed = b.update().set(Job::getRevision, 1).where(Job::getRevision).eq(0)
                            .orderBy(Job::getId).asc().limit(1).skipLocked().returning(Job::getId);
                    assertEquals(List.of(2L), claimed);
                    assertEquals(List.of(3L), a.update().set(Job::getRevision, 1)
                            .where(Job::getId).gt(1L).orderBy(Job::getId).asc().limit(1).skipLocked().returning(Job::getId));
                    var take = b.select().orderBy(Job::getId).asc().limit(1).forUpdate().skipLocked();
                    assertEquals(2L, take.list().get(0).id.longValue());
                    first.rollback();
                    assertEquals(1L, take.list().get(0).id.longValue());
                    try (Statement s = first.getConnection().createStatement()) {
                        s.execute("SET LOCAL search_path TO " + schema);
                        s.execute("SET LOCAL lock_timeout = '3s'");
                    }
                    var e = assertThrows(PersistenceException.class,
                            () -> a.select().where(Job::getId).eq(1L).forUpdate().nowait().list());
                    Throwable root = e;
                    while (root.getCause() != null) root = root.getCause();
                    assertEquals("55P03", assertInstanceOf(SQLException.class, root).getSQLState());
                    first.rollback(true);
                    second.rollback(true);
                }
            } finally {
                ddl.execute("DROP TABLE IF EXISTS " + schema + ".less_job");
                ddl.execute("DROP SCHEMA " + schema);
            }
        }
    }
}
