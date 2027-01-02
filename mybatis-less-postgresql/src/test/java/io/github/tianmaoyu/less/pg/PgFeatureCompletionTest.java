package io.github.tianmaoyu.less.pg;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.tianmaoyu.less.*;
import java.sql.*;
import java.util.*;
import java.util.stream.LongStream;
import org.apache.ibatis.datasource.unpooled.UnpooledDataSource;
import org.apache.ibatis.exceptions.PersistenceException;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.*;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class PgFeatureCompletionTest {
    @Table("user")
    public static class ReservedRow {
        public Long id;
        @Column("user") public String owner;
        @Column("values") public String values;
        @Column("displayName") public String displayName;
        @Column("array") public String[] tags;
        @Column("order") @Jsonb public Doc doc;
        public Long getId() { return id; }
        public String getOwner() { return owner; }
        public String getValues() { return values; }
        public String getDisplayName() { return displayName; }
        public String[] getTags() { return tags; }
        public Doc getDoc() { return doc; }
    }
    public interface ReservedMapper extends PgMapper<ReservedRow, Long> {}

    @Table(schema = "shop", value = "order")
    public static class QualifiedRow {
        public Long id;
        @Column("user") public String owner;
        public Long getId() { return id; }
        public String getOwner() { return owner; }
    }
    public interface QualifiedMapper extends PgMapper<QualifiedRow, Long> {}

    public static class BadRow {
        public Long id;
        @Column("user; DROP TABLE x") public String bad;
        public Long getId() { return id; }
        public String getBad() { return bad; }
    }
    public interface BadIdentifierMapper extends PgMapper<BadRow, Long> {}

    @Table("less_gen_row")
    public static class GenRow {
        @Id(generated = true) @Column("gen_id") public Long genId;
        public String label;
        @Column("user") public String owner;
        public Long getGenId() { return genId; }
        public String getLabel() { return label; }
        public String getOwner() { return owner; }
    }
    public interface GenMapper extends PgMapper<GenRow, Long> {}

    @Table("less_plain_gen")
    public static class PlainRow {
        public Long id;
        public String label;
        public Long getId() { return id; }
        public String getLabel() { return label; }
    }
    public interface PlainMapper extends PgMapper<PlainRow, Long> {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Doc {
        public String name;
        public Integer age;
        @JsonProperty("user_label") public String label;
        public List<Item> items;
        public Doc() {}
        public Doc(String name, Integer age) { this.name = name; this.age = age; }
        public String getName() { return name; }
        public Integer getAge() { return age; }
        public String getLabel() { return label; }
        public List<Item> getItems() { return items; }
    }
    public static class Item {
        public String sku;
        public Item() {}
        public Item(String sku) { this.sku = sku; }
        public String getSku() { return sku; }
    }

    @Table("less_nokey_lock")
    public static class LockRow {
        public Long id;
        public Integer qty;
        public Long getId() { return id; }
        public Integer getQty() { return qty; }
    }
    public interface LockMapper extends PgMapper<LockRow, Long> {}

    @Table("less_gin_doc")
    public static class GinRow {
        public Long id;
        @Jsonb public Doc doc;
        public Long getId() { return id; }
        public Doc getDoc() { return doc; }
    }
    public interface GinMapper extends PgMapper<GinRow, Long> {}

    @Table("less_j3_doc")
    public static class J3Row {
        public Long id;
        @Jsonb public Doc doc;
        public Long getId() { return id; }
        public Doc getDoc() { return doc; }
    }
    private static final Jackson3Codec J3_CODEC = new Jackson3Codec(JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build());
    private static final PgJson J3_JSON = new PgJson(J3_CODEC);
    public interface J3Mapper extends PgMapper<J3Row, Long> {
        @Override default PgJson columnDialect() { return J3_JSON; }
    }

    private static String pgUrl() {
        String url = System.getenv("LESS_JDBC_URL");
        assumeTrue(url != null && url.startsWith("jdbc:postgresql:"), "Requires PostgreSQL LESS_JDBC_URL");
        return url;
    }
    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(pgUrl(), System.getenv("LESS_USER"), System.getenv("LESS_PASSWORD"));
    }
    private static Configuration baseConfig() {
        return new Configuration(new Environment("pg-full", new JdbcTransactionFactory(), new UnpooledDataSource()));
    }

    @Test void reservedAndMixedCaseIdentifiersWorkAcrossCrudAndDialectPaths() throws Exception {
        Configuration cfg = baseConfig();
        PgArrays.register(cfg, String[].class);
        PgJson.DEFAULT.register(cfg, ReservedRow.class);
        cfg.addMapper(ReservedMapper.class);
        var factory = new SqlSessionFactoryBuilder().build(cfg);

        try (Connection conn = connect()) {
            String dbUser;
            try (Statement s = conn.createStatement()) {
                s.execute("DROP TABLE IF EXISTS \"user\"");
                s.execute("CREATE TEMP TABLE \"user\" (id bigint PRIMARY KEY, \"user\" text, \"values\" text,"
                        + " \"displayName\" text, \"array\" text[], \"order\" jsonb)");
                try (ResultSet rs = s.executeQuery("SELECT current_user")) {
                    rs.next();
                    dbUser = rs.getString(1);
                }
            }
            assertNotEquals(dbUser, "bob", "Test value must differ from the DB role name");
            conn.setAutoCommit(false);
            try (SqlSession session = factory.openSession(conn)) {
                ReservedMapper m = session.getMapper(ReservedMapper.class);
                ReservedRow r1 = new ReservedRow();
                r1.id = 1L; r1.owner = "bob"; r1.values = "first"; r1.displayName = "Display Bob";
                r1.tags = new String[]{"red"}; r1.doc = new Doc("d1", 5);
                ReservedRow r2 = new ReservedRow();
                r2.id = 2L; r2.owner = "alice"; r2.values = null; r2.displayName = "Display Alice";
                r2.tags = new String[]{"blue", "green"}; r2.doc = new Doc("d2", 9);
                assertEquals(2, m.insertBatch(List.of(r1, r2)));

                ReservedRow found = m.findById(1L).orElseThrow();
                assertEquals("bob", found.owner, "Reserved column user must return stored value, not current_user");
                assertEquals("first", found.values);
                assertEquals("Display Bob", found.displayName);
                assertArrayEquals(new String[]{"red"}, found.tags);
                assertEquals("d1", found.doc.name);

                assertEquals("bob", m.select().where(ReservedRow::getOwner).eq("bob").one().orElseThrow().owner);
                assertEquals(List.of(1L), m.select().where(ReservedRow::getDisplayName).eq("Display Bob").list()
                        .stream().map(r -> r.id).toList());

                // Large IN uses = ANY(?), quotes the reserved column, and reports identical null errors.
                List<String> big = new ArrayList<>();
                for (int i = 0; i < 99; i++) big.add("nobody-" + i);
                big.add("bob");
                var bigQuery = m.select().where(ReservedRow::getOwner).in(big);
                assertEquals(1, bigQuery.list().size());
                SqlPreview bigPreview = bigQuery.preview();
                assertTrue(bigPreview.sql().contains("\"user\" = ANY("), bigPreview.sql());
                assertInstanceOf(String[].class, bigPreview.parameters().get(0));
                assertEquals(100, ((List<?>) bigPreview.displayParameters().get(0)).size());
                assertTrue(bigPreview.debugSql().contains("'bob'"), bigPreview.debugSql());
                assertFalse(bigPreview.debugSql().contains("[L"));

                var nullSmall = assertThrows(NullPointerException.class,
                        () -> m.select().where(ReservedRow::getOwner).in(Arrays.asList("bob", null, "x")).list());
                assertEquals("Null IN value", nullSmall.getMessage());
                List<String> nullBig = new ArrayList<>(big);
                nullBig.add(null);
                var nullLarge = assertThrows(NullPointerException.class,
                        () -> m.select().where(ReservedRow::getOwner).in(nullBig).list());
                assertEquals("Null IN value", nullLarge.getMessage());
                List<Long> nullIds = new ArrayList<>(LongStream.range(0, 100).boxed().toList());
                nullIds.add(null);
                var nullFind = assertThrows(NullPointerException.class, () -> m.findByIds(nullIds));
                assertEquals("Null IN value", nullFind.getMessage());

                // Ordinary UPDATE on reserved columns and local JSONB/array patches.
                assertEquals(1, m.update().set(ReservedRow::getValues, "v2").where(ReservedRow::getOwner).eq("bob").execute());
                assertEquals("v2", m.findById(1L).orElseThrow().values);
                assertEquals(1, m.update().jsonb(ReservedRow::getDoc, e -> e.set(Doc::getName, "renamed"))
                        .where(ReservedRow::getId).eq(1L).execute());
                assertEquals("renamed", m.findById(1L).orElseThrow().doc.name);
                assertEquals(1, m.update().array(ReservedRow::getTags).append("blue")
                        .where(ReservedRow::getId).eq(1L).execute());
                assertArrayEquals(new String[]{"red", "blue"}, m.findById(1L).orElseThrow().tags);

                // Batch VALUES typedNull references (NULL::"user")."values".
                ReservedRow nullVal = new ReservedRow(); nullVal.id = 1L; nullVal.values = null;
                assertEquals(1, m.updateBatchById(List.of(nullVal)).columns(ReservedRow::getValues).execute());
                assertNull(m.findById(1L).orElseThrow().values);

                // Upsert WHERE on the reserved column "user" must compare the column, not current_user.
                ReservedRow incoming = new ReservedRow();
                incoming.id = 1L; incoming.owner = "bob"; incoming.values = "upserted";
                incoming.displayName = "Display Bob"; incoming.doc = new Doc("d3", 11);
                assertEquals(1, m.insertInto().values(incoming).onConflict(ReservedRow::getId)
                        .doUpdate(ReservedRow::getValues).where(ReservedRow::getOwner).eq("bob").execute());
                assertEquals("upserted", m.findById(1L).orElseThrow().values);

                assertEquals(1, m.deleteById(2L));
                session.rollback();
            }
        }
    }

    @Test void schemaQualifiedReservedTablePreview() {
        Configuration cfg = baseConfig();
        cfg.addMapper(QualifiedMapper.class);
        try (SqlSession session = new SqlSessionFactoryBuilder().build(cfg).openSession()) {
            QualifiedMapper m = session.getMapper(QualifiedMapper.class);
            var p = m.select().where(QualifiedRow::getOwner).eq("bob").preview();
            assertTrue(p.sql().contains("FROM shop.\"order\""), p.sql());
            assertTrue(p.sql().contains("\"user\" AS owner"), p.sql());
            assertTrue(p.sql().contains("WHERE \"user\" = ?"), p.sql());

            cfg.addMapper(BadIdentifierMapper.class);
            BadIdentifierMapper bad = session.getMapper(BadIdentifierMapper.class);
            RuntimeException error = assertThrows(RuntimeException.class, () -> bad.select().preview());
            assertInstanceOf(IllegalArgumentException.class, error);
            assertTrue(error.getMessage().contains("Expected simple SQL identifier"), error.getMessage());
        }
    }

    @Test void generatedKeyInsertBackfillsEntityOnPostgres() throws Exception {
        Configuration cfg = baseConfig();
        cfg.addMapper(GenMapper.class);
        cfg.addMapper(PlainMapper.class);
        var factory = new SqlSessionFactoryBuilder().build(cfg);
        try (Connection conn = connect()) {
            try (Statement s = conn.createStatement()) {
                s.execute("CREATE TEMP TABLE less_gen_row (gen_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,"
                        + " label text, \"user\" text)");
                s.execute("CREATE TEMP TABLE less_plain_gen (id bigint PRIMARY KEY, label text)");
            }
            conn.setAutoCommit(false);
            try (SqlSession session = factory.openSession(conn)) {
                GenMapper m = session.getMapper(GenMapper.class);
                GenRow a = new GenRow(); a.label = "alpha"; a.owner = "bob";
                GenRow b = new GenRow(); b.label = "beta"; b.owner = "alice";
                assertEquals(1, m.insertWithGeneratedKey(a));
                assertEquals(1, m.insertWithGeneratedKey(b));
                assertNotNull(a.genId);
                assertNotNull(b.genId);
                assertTrue(b.genId > a.genId);
                assertEquals("alpha", m.findById(a.genId).orElseThrow().label);
                assertEquals("bob", m.findById(a.genId).orElseThrow().owner);
                assertEquals("alpha", a.label, "Generated-key insert only mutates the key field");

                GenRow preset = new GenRow(); preset.genId = 99L;
                assertThrows(IllegalArgumentException.class, () -> m.insertWithGeneratedKey(preset));

                PlainMapper plain = session.getMapper(PlainMapper.class);
                PlainRow p = new PlainRow(); p.label = "no-gen";
                assertThrows(IllegalArgumentException.class, () -> plain.insertWithGeneratedKey(p));
            }
        }
    }

    @Test void forNoKeyUpdateAllowsKeyShareButBlocksForUpdate() throws Exception {
        try (Connection setup = connect(); Statement ddl = setup.createStatement()) {
            ddl.execute("DROP TABLE IF EXISTS less_nokey_lock");
            ddl.execute("CREATE TABLE less_nokey_lock (id bigint PRIMARY KEY, qty int)");
            ddl.execute("INSERT INTO less_nokey_lock VALUES (1, 10)");
        }
        try {
            Configuration cfg = baseConfig();
            cfg.addMapper(LockMapper.class);
            var factory = new SqlSessionFactoryBuilder().build(cfg);
            try (Connection ca = connect(); Connection cb = connect()) {
                ca.setAutoCommit(false);
                cb.setAutoCommit(false);
                try (SqlSession sa = factory.openSession(ca); SqlSession sb = factory.openSession(cb)) {
                    LockMapper a = sa.getMapper(LockMapper.class), b = sb.getMapper(LockMapper.class);
                    var q = a.select().where(LockRow::getId).eq(1L).forNoKeyUpdate();
                    assertTrue(q.preview().sql().endsWith("FOR NO KEY UPDATE"), q.preview().sql());
                    assertEquals(10, q.one().orElseThrow().qty);

                    try (Connection cc = connect(); Statement st = cc.createStatement()) {
                        cc.setAutoCommit(false);
                        try (ResultSet rs = st.executeQuery(
                                "SELECT id FROM less_nokey_lock WHERE id = 1 FOR KEY SHARE NOWAIT")) {
                            assertTrue(rs.next(), "FOR NO KEY UPDATE must not block FOR KEY SHARE");
                        }
                        cc.rollback();
                    }

                    assertThrows(PersistenceException.class,
                            () -> b.select().where(LockRow::getId).eq(1L).forUpdate().nowait().list());
                    sb.rollback();
                    assertTrue(b.select().orderBy(LockRow::getId).asc().forNoKeyUpdate().skipLocked().list().isEmpty(),
                            "skipLocked must skip rows locked FOR NO KEY UPDATE");

                    sa.rollback();
                    assertEquals(10, b.select().where(LockRow::getId).eq(1L).forNoKeyUpdate().nowait().one()
                            .orElseThrow().qty);
                    sb.rollback();

                    assertThrows(IllegalStateException.class, () -> a.select().forNoKeyUpdate().forUpdate());
                    assertThrows(IllegalStateException.class, () -> a.select().forUpdate().forNoKeyUpdate());
                }
            }
        } finally {
            try (Connection c = connect(); Statement s = c.createStatement()) {
                s.execute("DROP TABLE IF EXISTS less_nokey_lock");
            }
        }
    }

    @Test void ginFriendlyJsonbPredicatesWorkAndHitGinIndex() throws Exception {
        Configuration cfg = baseConfig();
        PgJson.DEFAULT.register(cfg, GinRow.class);
        cfg.addMapper(GinMapper.class);
        var factory = new SqlSessionFactoryBuilder().build(cfg);
        try (Connection conn = connect()) {
            try (Statement s = conn.createStatement()) {
                s.execute("CREATE TEMP TABLE less_gin_doc (id bigint PRIMARY KEY, doc jsonb)");
                s.execute("INSERT INTO less_gin_doc SELECT n, jsonb_build_object('name','n'||n,'age',n)"
                        + " FROM generate_series(1, 2000) n");
                s.execute("UPDATE less_gin_doc SET doc = doc || '{\"vip\":true}'::jsonb WHERE id % 100 = 0");
                s.execute("CREATE INDEX less_gin_doc_gin ON less_gin_doc USING GIN (doc)");
                s.execute("ANALYZE less_gin_doc");
                s.execute("SET enable_seqscan = off");
            }
            conn.setAutoCommit(false);
            try (SqlSession session = factory.openSession(conn)) {
                GinMapper m = session.getMapper(GinMapper.class);
                var root = PgJson.json(GinRow::getDoc);
                assertEquals(20, m.select().where(root.hasKey("vip")).list().size());
                assertEquals(20, m.select().jsonb(GinRow::getDoc, f -> f.hasKey("vip")).count());
                assertEquals(2000, m.select().where(root.hasKey(Doc::getName)).count());
                String keySql = m.select().where(root.hasKey("vip")).preview().sql();
                assertTrue(keySql.contains("??"), keySql);

                // Root @> containment through predicate API and Filter API.
                List<GinRow> matched = m.select().where(root.containsDocument(new Doc(null, 42))).list();
                assertEquals(1, matched.size());
                assertEquals(42, matched.get(0).id);
                assertEquals(1, m.select().jsonb(GinRow::getDoc, f -> f.containsDocument(new Doc(null, 42))).count());

                String debug = m.select().where(root.hasKey("vip")).preview().debugSql();
                assertTrue(debug.contains("'vip'"), debug);
                assertTrue(debug.contains("??"), "debugSql must preserve the ?? JSONB operator: " + debug);
                session.rollback();
                try (Statement s = conn.createStatement()) {
                    s.execute("SET enable_seqscan = off");
                    for (String sql : List.of("SELECT id FROM less_gin_doc WHERE doc ? 'vip'",
                            "SELECT id FROM less_gin_doc WHERE doc @> '{\"age\":42}'::jsonb")) {
                        try (ResultSet rs = s.executeQuery("EXPLAIN " + sql)) {
                            StringBuilder plan = new StringBuilder();
                            while (rs.next()) plan.append(rs.getString(1)).append('\n');
                            assertTrue(plan.toString().contains("less_gin_doc_gin"),
                                    "GIN index should serve: " + sql + "\n" + plan);
                        }
                    }
                }
            }
        }
    }

    @Test void integerJsonbIncrementSkipsFractionalValuesWithoutRounding() throws Exception {
        Configuration cfg = baseConfig();
        PgJson.DEFAULT.register(cfg, GinRow.class);
        cfg.addMapper(GinMapper.class);
        var factory = new SqlSessionFactoryBuilder().build(cfg);
        try (Connection conn = connect()) {
            try (Statement s = conn.createStatement()) {
                s.execute("CREATE TEMP TABLE less_gin_doc (id bigint PRIMARY KEY, doc jsonb)");
                s.execute("INSERT INTO less_gin_doc VALUES (1, '{\"age\":3.5}'::jsonb), (2, '{\"age\":10}'::jsonb)");
            }
            conn.setAutoCommit(false);
            try (SqlSession session = factory.openSession(conn)) {
                GinMapper m = session.getMapper(GinMapper.class);
                assertEquals(0, m.update().jsonb(GinRow::getDoc, e -> e.increment(Doc::getAge, 2))
                        .ifChanged().where(GinRow::getId).eq(1L).execute());
                assertEquals(1, m.update().jsonb(GinRow::getDoc, e -> e.increment(Doc::getAge, 2))
                        .where(GinRow::getId).eq(2L).execute());
                try (Statement s = conn.createStatement(); ResultSet rs = s.executeQuery(
                        "SELECT id, doc ->> 'age' FROM less_gin_doc ORDER BY id")) {
                    assertTrue(rs.next());
                    assertEquals(1, rs.getInt(1));
                    assertEquals("3.5", rs.getString(2), "3.5 must stay untouched instead of rounding");
                    assertTrue(rs.next());
                    assertEquals(2, rs.getInt(1));
                    assertEquals("12", rs.getString(2));
                }
            }
        }
    }

    @Test void jackson3CodecSupportsJsonbCrudPathsAndPatches() throws Exception {
        assertEquals("user_label", J3_CODEC.property(Doc.class, Doc.class.getMethod("getLabel")));
        Doc sample = new Doc("j3", 1);
        sample.label = "raw";
        String encoded = J3_CODEC.encode(sample);
        assertTrue(encoded.contains("\"user_label\":\"raw\""), encoded);
        assertEquals("raw", J3_CODEC.decode(encoded, Doc.class).label);
        assertThrows(IllegalArgumentException.class, () -> J3_CODEC.decode("{not-json", Doc.class));

        Configuration cfg = baseConfig();
        J3_JSON.register(cfg, J3Row.class);
        cfg.addMapper(J3Mapper.class);
        var factory = new SqlSessionFactoryBuilder().build(cfg);

        try (Connection conn = connect()) {
            try (Statement s = conn.createStatement()) {
                s.execute("CREATE TEMP TABLE less_j3_doc (id bigint PRIMARY KEY, doc jsonb)");
            }
            conn.setAutoCommit(false);
            try (SqlSession session = factory.openSession(conn)) {
                J3Mapper m = session.getMapper(J3Mapper.class);
                Doc doc = new Doc("jackson3", 7);
                doc.label = "annotated";
                J3Row row = new J3Row(); row.id = 1L; row.doc = doc;
                assertEquals(1, m.insert(row));

                assertEquals(List.of("jackson3"), m.select(PgJson.json(J3Row::getDoc).get(Doc::getName)).values());
                assertEquals(1, m.select().jsonb(J3Row::getDoc, f -> f.get(Doc::getLabel).eq("annotated")).count());
                assertEquals(1, m.update().jsonb(J3Row::getDoc, e -> e.set(Doc::getLabel, "updated"))
                        .where(J3Row::getId).eq(1L).execute());
                assertEquals("updated", m.findById(1L).orElseThrow().doc.label);
                assertEquals(1, m.update().jsonb(J3Row::getDoc, e -> e.increment(Doc::getAge, 3))
                        .where(J3Row::getId).eq(1L).execute());
                assertEquals(10, m.findById(1L).orElseThrow().doc.age);
            }
        }
    }
}
